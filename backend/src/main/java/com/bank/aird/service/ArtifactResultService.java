package com.bank.aird.service;

import com.bank.aird.common.BusinessException;
import com.bank.aird.common.IdGenerator;
import com.bank.aird.common.JsonUtil;
import com.bank.aird.entity.ArtifactResult;
import com.bank.aird.entity.UserStory;
import com.bank.aird.enums.MergedStageEnum;
import com.bank.aird.repository.ArtifactResultRepository;
import com.bank.aird.repository.UserStoryRepository;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.Instant;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;

/**
 * 文件级结果服务：幂等 upsert + 按阶段+故事分组查询 + 达标聚合 + 明细懒加载。
 */
@Service
public class ArtifactResultService {

    private static final Logger log = LoggerFactory.getLogger(ArtifactResultService.class);

    private final ArtifactResultRepository artifactResultRepository;
    private final UserStoryRepository userStoryRepository;
    private final IdGenerator idGenerator;

    public ArtifactResultService(ArtifactResultRepository artifactResultRepository,
                                 UserStoryRepository userStoryRepository, IdGenerator idGenerator) {
        this.artifactResultRepository = artifactResultRepository;
        this.userStoryRepository = userStoryRepository;
        this.idGenerator = idGenerator;
    }

    /** 幂等 upsert（唯一键 requirementId+stage+userStoryId+fileName，retryRound 递增）。 */
    @Transactional
    public void upsertAll(Long requirementId, MergedStageEnum stage, Long userStoryId,
                          List<Map<String, Object>> fileResults, int round) {
        if (fileResults == null || fileResults.isEmpty()) {
            return;
        }
        for (Map<String, Object> fr : fileResults) {
            // 防御：fileName 是唯一键的一部分，且 artifact_result.file_name 为 NOT NULL。
            // 模型输出可能缺文件名、给空白串，或列表里混入 null 元素；这些行不能落库，
            // 但也不能让一条坏数据把整批结果（其余有效文件）一起炸掉整条流水线——
            // 正常路径已由 SkillOutputAdapter.normalizeFileNames 补齐，走到这里说明有异常输入，记 WARN 留痕。
            String fileName = normalizeFileName(fr);
            if (fileName == null) {
                log.warn("跳过缺少文件名的结果行（requirementId={}, stage={}, userStoryId={}）：{}",
                        requirementId, stage, userStoryId, fr);
                continue;
            }
            ArtifactResult ar = artifactResultRepository
                    .findByRequirementIdAndStageAndUserStoryIdAndFileName(requirementId, stage, userStoryId, fileName)
                    .orElseGet(() -> {
                        ArtifactResult created = new ArtifactResult();
                        created.setId(idGenerator.nextId());
                        created.setRequirementId(requirementId);
                        created.setStage(stage);
                        created.setUserStoryId(userStoryId);
                        created.setFileName(fileName);
                        created.setCreatedAt(Instant.now());
                        return created;
                    });
            ar.setFileName(fileName);
            ar.setMetricsJson(JsonUtil.toJson(fr.get("metrics")));
            ar.setDetailText((String) fr.get("detailText"));
            ar.setPassed(Boolean.TRUE.equals(fr.get("passed")));
            ar.setRetryRound(round);
            ar.setUpdatedAt(Instant.now());
            artifactResultRepository.save(ar);
        }
    }

    /** 取 fileName 并 trim；null 元素 / 非字符串 / 空白一律返回 null（交调用方跳过）。 */
    private String normalizeFileName(Map<String, Object> fr) {
        if (fr == null) {
            return null;
        }
        Object raw = fr.get("fileName");
        if (!(raw instanceof String s)) {
            return null;
        }
        String trimmed = s.trim();
        return trimmed.isEmpty() ? null : trimmed;
    }

    /**
     * 按阶段 + 用户故事分组返回（storyPassed = 该故事所有文件 passed）。
     *
     * <p><b>版本化纪律（系统设计 §2.4，最易漏的一处）</b>：必须过滤掉 active=false 的历史故事，
     * 否则 ④ 重生成后 ⑤⑥⑦ 面板会显示已废弃故事的旧文件级结果。</p>
     */
    public List<Map<String, Object>> groupByStory(Long requirementId, MergedStageEnum stage) {
        Map<Long, UserStory> stories = new LinkedHashMap<>();
        Map<Long, List<ArtifactResult>> byStory = activeByStory(requirementId, stage, stories);
        List<Map<String, Object>> groups = new ArrayList<>();
        for (Map.Entry<Long, List<ArtifactResult>> entry : byStory.entrySet()) {
            UserStory story = stories.get(entry.getKey());
            boolean storyPassed = entry.getValue().stream().allMatch(ArtifactResult::getPassed);
            Map<String, Object> group = new LinkedHashMap<>();
            group.put("userStoryId", entry.getKey());
            group.put("storyCode", story == null ? "-" : story.getCode());
            group.put("storyTitle", story == null ? "-" : story.getTitle());
            group.put("storyPassed", storyPassed);
            group.put("storyStatusText", storyPassed ? "达标" : "未达标");
            List<Map<String, Object>> files = entry.getValue().stream().map(ar -> {
                Map<String, Object> f = new LinkedHashMap<String, Object>();
                f.put("id", ar.getId());
                f.put("fileName", ar.getFileName());
                f.put("metrics", JsonUtil.fromJson(ar.getMetricsJson(), Map.class));
                f.put("passed", ar.getPassed());
                f.put("retryRound", ar.getRetryRound());
                return f;
            }).toList();
            group.put("files", files);
            groups.add(group);
        }
        return groups;
    }

    /**
     * 当前版本故事下的产物行（active=false 的历史版本不参与展示，也不参与汇总）。
     *
     * <p>抽出来是为了让 {@link #groupByStory} 与 {@link #summary} 共用同一份过滤：
     * 版本化纪律（系统设计 §2.4）只改一处，另一个调用方就会把已废弃故事算进去。</p>
     *
     * @param storiesOut 顺带带出故事实体，避免上层为拿标题再查一次库
     */
    private Map<Long, List<ArtifactResult>> activeByStory(Long requirementId, MergedStageEnum stage,
                                                          Map<Long, UserStory> storiesOut) {
        List<ArtifactResult> all = artifactResultRepository
                .findByRequirementIdAndStageOrderByUserStoryIdAscFileNameAsc(requirementId, stage);
        Map<Long, List<ArtifactResult>> byStory = new LinkedHashMap<>();
        for (ArtifactResult ar : all) {
            UserStory story = userStoryRepository.findById(ar.getUserStoryId()).orElse(null);
            if (story != null && !story.isActiveVersion()) {
                continue;
            }
            storiesOut.putIfAbsent(ar.getUserStoryId(), story);
            byStory.computeIfAbsent(ar.getUserStoryId(), k -> new ArrayList<>()).add(ar);
        }
        return byStory;
    }

    /** 阶段级汇总（达标故事数/总故事数 + 最近一次记录时间）。 */
    public Map<String, Object> summary(Long requirementId, MergedStageEnum stage) {
        List<Map<String, Object>> groups = groupByStory(requirementId, stage);
        long passed = groups.stream().filter(g -> Boolean.TRUE.equals(g.get("storyPassed"))).count();
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("totalStories", groups.size());
        m.put("passedStories", passed);
        m.put("allPassed", groups.size() > 0 && passed == groups.size());
        // 面板把这行结论顶在标题下面，读的人默认它是"这次的结果"。不给时间，就无法分辨旧的：
        // 2026-11-29 真机上一条计划待确认、产物零行、分支都没建的任务，面板仍写着 7/7 全部达标。
        Instant last = activeByStory(requirementId, stage, new LinkedHashMap<>()).values().stream()
                .flatMap(List::stream)
                .map(ArtifactResult::getUpdatedAt)
                .filter(Objects::nonNull)
                .max(Comparator.naturalOrder())
                .orElse(null);
        m.put("lastUpdatedAt", last == null ? null : last.toString());
        return m;
    }

    /** 明细懒加载（⑤ 点击文件名展开）。 */
    public Map<String, Object> detail(Long artifactResultId) {
        ArtifactResult ar = artifactResultRepository.findById(artifactResultId)
                .orElseThrow(() -> BusinessException.notFound("结果记录不存在: " + artifactResultId));
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("id", ar.getId());
        m.put("fileName", ar.getFileName());
        m.put("detailText", ar.getDetailText());
        m.put("passed", ar.getPassed());
        return m;
    }

    /** 阶段是否全部文件达标（含无文件=false）。 */
    public boolean isStageAllPassed(Long requirementId, MergedStageEnum stage) {
        List<ArtifactResult> all = artifactResultRepository.findByRequirementIdAndStage(requirementId, stage);
        return !all.isEmpty() && all.stream().allMatch(ArtifactResult::getPassed);
    }
}
