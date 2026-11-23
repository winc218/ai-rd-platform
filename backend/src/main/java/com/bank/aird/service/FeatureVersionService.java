package com.bank.aird.service;

import com.bank.aird.common.BusinessException;
import com.bank.aird.common.IdGenerator;
import com.bank.aird.common.JsonUtil;
import com.bank.aird.entity.AcceptanceCriteria;
import com.bank.aird.entity.Feature;
import com.bank.aird.entity.GenerationTask;
import com.bank.aird.entity.Requirement;
import com.bank.aird.entity.StageApproval;
import com.bank.aird.entity.StoryRepoLink;
import com.bank.aird.entity.User;
import com.bank.aird.entity.UserStory;
import com.bank.aird.enums.AcStatus;
import com.bank.aird.enums.MergedStageEnum;
import com.bank.aird.enums.RequirementStatus;
import com.bank.aird.enums.SourceEnum;
import com.bank.aird.enums.StageAction;
import com.bank.aird.repository.AcceptanceCriteriaRepository;
import com.bank.aird.repository.FeatureRepository;
import com.bank.aird.repository.GenerationTaskRepository;
import com.bank.aird.repository.RequirementRepository;
import com.bank.aird.repository.StageApprovalRepository;
import com.bank.aird.repository.StoryRepoLinkRepository;
import com.bank.aird.repository.UserStoryRepository;
import com.bank.aird.service.parse.AiStructuredOutputService;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.Instant;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.TreeMap;

/**
 * ④ 特性故事版本化服务（方案 A：{@code version + active} 标记，不建快照表）。
 *
 * <p><b>铁律：禁止物理删除</b>。重生成时旧版整行保留并置 {@code active=false + supersededAt}，
 * 新版以 {@code version+1} 新增，因此 {@code SELECT count(*)} 只增不减、旧版可回滚。</p>
 *
 * <p>{@code carry_key} 是跨版本匹配人工成果的锚点（标题归一化，读时惰性回算，历史数据无需迁移脚本）。
 * 迁移的三类人工成果：AC 澄清状态（按顺序号）、{@code MANUAL_ADJUSTED} 故事点、
 * 故事-仓库关联（改指到新故事 id，不复制以免 UNIQUE 冲突），外加牵头人。</p>
 */
@Service
public class FeatureVersionService {

    private static final Logger log = LoggerFactory.getLogger(FeatureVersionService.class);

    /** 人工手改故事点的来源标记。 */
    private static final String MANUAL_ADJUSTED = "MANUAL_ADJUSTED";

    private final FeatureRepository featureRepository;
    private final UserStoryRepository userStoryRepository;
    private final AcceptanceCriteriaRepository acRepository;
    private final StoryRepoLinkRepository repoLinkRepository;
    private final GenerationTaskRepository generationTaskRepository;
    private final StageApprovalRepository stageApprovalRepository;
    private final RequirementRepository requirementRepository;
    private final FeatureService featureService;
    private final UserStoryService userStoryService;
    private final AcService acService;
    private final MockAiService mockAiService;
    private final AiStructuredOutputService aiStructuredOutputService;
    private final AuditLogService auditLogService;
    /** v1.2：AI 门面（模式判定用；真实模式解析失败必须抛错，不得沿用旧对象）。 */
    private final com.bank.aird.ai.AiGateway aiGateway;
    private final IdGenerator idGenerator;

    public FeatureVersionService(FeatureRepository featureRepository,
                                 UserStoryRepository userStoryRepository,
                                 AcceptanceCriteriaRepository acRepository,
                                 StoryRepoLinkRepository repoLinkRepository,
                                 GenerationTaskRepository generationTaskRepository,
                                 StageApprovalRepository stageApprovalRepository,
                                 RequirementRepository requirementRepository,
                                 FeatureService featureService,
                                 UserStoryService userStoryService,
                                 AcService acService,
                                 MockAiService mockAiService,
                                 AiStructuredOutputService aiStructuredOutputService,
                                 AuditLogService auditLogService,
                                 com.bank.aird.ai.AiGateway aiGateway,
                                 IdGenerator idGenerator) {
        this.featureRepository = featureRepository;
        this.userStoryRepository = userStoryRepository;
        this.acRepository = acRepository;
        this.repoLinkRepository = repoLinkRepository;
        this.generationTaskRepository = generationTaskRepository;
        this.stageApprovalRepository = stageApprovalRepository;
        this.requirementRepository = requirementRepository;
        this.featureService = featureService;
        this.userStoryService = userStoryService;
        this.acService = acService;
        this.mockAiService = mockAiService;
        this.aiStructuredOutputService = aiStructuredOutputService;
        this.auditLogService = auditLogService;
        this.aiGateway = aiGateway;
        this.idGenerator = idGenerator;
    }

    /**
     * 版本化重生成特性与用户故事。
     *
     * @param requirement 需求
     * @param ctx         生成上下文（可为 null = 首次自动生成，或旧路径调用）
     * @return 新版本号
     */
    @Transactional
    public int regenerate(Requirement requirement, GenerationContext ctx) {
        Long requirementId = requirement.getId();
        Long taskId = ctx == null ? null : ctx.generationTaskId();
        int newVersion = nextVersion(requirementId);

        // 旧版（active=true）——先全部取到内存，再生成新版，最后统一置 inactive（不删除）
        List<Feature> oldFeatures = featureRepository.findByRequirementId(requirementId);
        List<UserStory> oldStories = userStoryRepository.findByRequirementId(requirementId);
        Map<String, Feature> oldFeatureByKey = indexFeatures(oldFeatures);
        Map<String, UserStory> oldStoryByKey = indexStories(oldStories);

        // v1.2：生成入口必须走 AiGateway 门面 —— 直接调 mockAiService 会导致
        // 「runtime-status 声称 applied=true，实际跑 Mock」的造假风险（真实事故）。
        com.bank.aird.ai.AiCallContext aiCtx = new com.bank.aird.ai.AiCallContext(
                com.bank.aird.enums.SkillStageEnum.FEATURE_STORY_GENERATE,
                com.bank.aird.enums.MergedStageEnum.FEATURE_STORY,
                requirementId,
                ctx == null ? null : ctx.reason(),
                ctx == null ? 0 : ctx.rejectSeq(),
                taskId);
        com.bank.aird.ai.AiResult<List<com.bank.aird.ai.model.FeatureDraft>> aiResult =
                aiGateway.featureStories(aiCtx, requirement);
        List<com.bank.aird.ai.model.FeatureDraft> drafts = aiResult.value();
        // 解析容错 + 真实模式 fail-closed（真实模式不沿用旧草稿）
        drafts = tolerantParse(requirementId, drafts, aiResult);

        int carriedStories = 0;
        int carriedAcs = 0;
        int carriedLinks = 0;
        for (com.bank.aird.ai.model.FeatureDraft fd : drafts) {
            Feature feature = featureService.create(requirementId, requirement.getCode(),
                    fd.name(), fd.description(), SourceEnum.AI_GENERATED);
            feature.setVersion(newVersion);
            feature.setActive(Boolean.TRUE);
            feature.setSupersededAt(null);
            feature.setGenerationTaskId(taskId);
            String featureKey = carryKey(fd.name());
            feature.setCarryKey(featureKey);
            Feature oldFeature = featureKey == null ? null : oldFeatureByKey.get(featureKey);
            if (oldFeature != null && oldFeature.getLeader() != null) {
                // 特性牵头人：人工指派成本最高，命中即继承
                feature.setLeader(oldFeature.getLeader());
            }
            featureRepository.save(feature);

            for (com.bank.aird.ai.model.StoryDraft sd : fd.stories()) {
                UserStory story = userStoryService.create(requirementId, requirement.getCode(),
                        feature.getId(), sd.title(), sd.description(), SourceEnum.AI_GENERATED);
                story.setVersion(newVersion);
                story.setActive(Boolean.TRUE);
                story.setSupersededAt(null);
                story.setGenerationTaskId(taskId);
                story.setStoryPoint(sd.storyPoint());
                story.setStoryPointSource("AI_ESTIMATED");
                story.setTaskTemplateId(sd.taskTemplateId());
                story.setPriority(sd.priority());
                String storyKey = carryKey(sd.title());
                story.setCarryKey(storyKey);
                UserStory oldStory = storyKey == null ? null : oldStoryByKey.get(storyKey);
                if (oldStory != null) {
                    inheritManualWork(oldStory, story);
                    carriedStories++;
                }
                userStoryRepository.save(story);
                acService.generateForStory(story, sd.acs());
                if (oldStory != null) {
                    carriedAcs += inheritClarifiedAcs(oldStory, story);
                    carriedLinks += rePointRepoLinks(oldStory.getId(), story.getId());
                }
            }
        }

        supersedeOldVersion(oldFeatures, oldStories, Instant.now());
        requirement.setUpdatedAt(Instant.now());
        requirementRepository.save(requirement);

        log.info("[feature-version] req={} version={} carriedStories={} carriedAcs={} carriedLinks={}",
                requirementId, newVersion, carriedStories, carriedAcs, carriedLinks);
        return newVersion;
    }

    /** 版本说明文案（Mock 诚实：④ 不伪造内容差异）。 */
    public String revisionNoteFor(GenerationContext ctx, int version) {
        if (ctx == null || !ctx.hasRejectReason()) {
            return "AI 首次生成（v" + version + "）";
        }
        return "第" + version + "版：响应第" + ctx.rejectSeq() + "次打回意见「" + ctx.reason() + "」；"
                + "旧版整体保留（active=false，可回滚），人工成果（AC 澄清 / 手改故事点 / 牵头人 / 仓库关联）"
                + "已按 carry_key 迁移。（Mock 诚实说明：故事清单内容与上一版一致，本次差异体现在版本号、"
                + "生成记录与成果迁移，非内容重写）";
    }

    /**
     * 指定版本的特性清单（含 active=false 行，历史版本只读展示）。
     */
    public List<Feature> listFeaturesOfVersion(Long requirementId, int version) {
        List<Feature> features = featureRepository.findByRequirementIdAndVersion(requirementId, version);
        if (features.isEmpty()) {
            requireRequirement(requirementId);
        }
        return features;
    }

    /**
     * 指定版本的用户故事清单（含 active=false 行）。
     */
    public List<UserStory> listStoriesOfVersion(Long requirementId, int version) {
        List<UserStory> stories = userStoryRepository.findByRequirementIdAndVersion(requirementId, version);
        if (stories.isEmpty()) {
            requireRequirement(requirementId);
        }
        return stories;
    }

    private Requirement requireRequirement(Long requirementId) {
        return requirementRepository.findById(requirementId)
                .orElseThrow(() -> BusinessException.notFound("需求不存在: " + requirementId));
    }

    /**
     * 版本清单（供前端版本切换器 + 对比）。
     */
    public List<Map<String, Object>> listVersions(Long requirementId) {
        List<Feature> allFeatures = featureRepository.findAllVersionsByRequirementId(requirementId);
        List<UserStory> allStories = userStoryRepository.findAllVersionsByRequirementId(requirementId);
        Map<Integer, List<Feature>> featuresByVersion = new TreeMap<>(Comparator.reverseOrder());
        Map<Integer, List<UserStory>> storiesByVersion = new TreeMap<>(Comparator.reverseOrder());
        for (Feature f : allFeatures) {
            featuresByVersion.computeIfAbsent(normalizeVersion(f.getVersion()), k -> new ArrayList<>()).add(f);
        }
        for (UserStory s : allStories) {
            storiesByVersion.computeIfAbsent(normalizeVersion(s.getVersion()), k -> new ArrayList<>()).add(s);
        }
        TreeMap<Integer, Boolean> versions = new TreeMap<>(Comparator.reverseOrder());
        featuresByVersion.keySet().forEach(v -> versions.put(v, Boolean.TRUE));
        storiesByVersion.keySet().forEach(v -> versions.put(v, Boolean.TRUE));

        List<Map<String, Object>> result = new ArrayList<>();
        for (Integer version : versions.keySet()) {
            List<Feature> features = featuresByVersion.getOrDefault(version, List.of());
            List<UserStory> stories = storiesByVersion.getOrDefault(version, List.of());
            long acTotal = 0;
            long acClarified = 0;
            for (UserStory story : stories) {
                acTotal += acRepository.countByUserStoryId(story.getId());
                acClarified += acRepository.countByUserStoryIdAndStatus(story.getId(), AcStatus.CLARIFIED);
            }
            boolean active = features.stream().anyMatch(Feature::isActiveVersion)
                    || stories.stream().anyMatch(UserStory::isActiveVersion);
            Long generationTaskId = features.stream().map(Feature::getGenerationTaskId).filter(java.util.Objects::nonNull)
                    .findFirst()
                    .orElseGet(() -> stories.stream().map(UserStory::getGenerationTaskId)
                            .filter(java.util.Objects::nonNull).findFirst().orElse(null));
            Instant createdAt = features.stream().map(Feature::getCreatedAt).filter(java.util.Objects::nonNull)
                    .min(Comparator.naturalOrder())
                    .orElseGet(() -> stories.stream().map(UserStory::getCreatedAt)
                            .filter(java.util.Objects::nonNull).min(Comparator.naturalOrder()).orElse(null));
            Instant supersededAt = features.stream().map(Feature::getSupersededAt).filter(java.util.Objects::nonNull)
                    .min(Comparator.naturalOrder())
                    .orElseGet(() -> stories.stream().map(UserStory::getSupersededAt)
                            .filter(java.util.Objects::nonNull).min(Comparator.naturalOrder()).orElse(null));
            Optional<GenerationTask> task = generationTaskRepository
                    .findFirstByRequirementIdAndVersionToOrderByCreatedAtDesc(requirementId, version);

            Map<String, Object> vo = new LinkedHashMap<>();
            vo.put("version", version);
            vo.put("active", active);
            vo.put("featureCount", features.size());
            vo.put("storyCount", stories.size());
            vo.put("acTotal", acTotal);
            vo.put("acClarified", acClarified);
            vo.put("generationTaskId", generationTaskId);
            vo.put("revisionNote", task.map(GenerationTask::getRevisionNote)
                    .orElse(version == 1 ? "AI 首次生成（v1）" : null));
            vo.put("createdAt", createdAt);
            vo.put("supersededAt", active ? null : supersededAt);
            result.add(vo);
        }
        return result;
    }

    /**
     * 版本回滚：目标版 active=true，其余 active=false + supersededAt；写
     * {@code stage_approval(action=ROLLBACK)} 留痕；<b>不删除任何数据</b>。
     *
     * @return 生效版本号
     */
    @Transactional
    public int rollback(Long requirementId, int version, User operator, String reason) {
        if (reason == null || reason.isBlank()) {
            throw new BusinessException(400, "回滚原因必填");
        }
        Requirement requirement = requirementRepository.findById(requirementId)
                .orElseThrow(() -> BusinessException.notFound("需求不存在: " + requirementId));
        List<Feature> allFeatures = featureRepository.findAllVersionsByRequirementId(requirementId);
        List<UserStory> allStories = userStoryRepository.findAllVersionsByRequirementId(requirementId);
        boolean exists = allFeatures.stream().anyMatch(f -> normalizeVersion(f.getVersion()) == version)
                || allStories.stream().anyMatch(s -> normalizeVersion(s.getVersion()) == version);
        if (!exists) {
            throw BusinessException.notFound("特性版本不存在: v" + version);
        }
        RequirementStatus status = requirement.getStatus();
        if (status != RequirementStatus.FEATURE_STORY_PENDING_CONFIRM
                && status != RequirementStatus.FEATURE_STORY_GENERATING) {
            throw BusinessException.conflict("需求当前状态为「" + status.getLabel()
                    + "」，已越过 ④ 特性故事确认，不可回滚版本");
        }
        Instant now = Instant.now();
        for (Feature f : allFeatures) {
            boolean target = normalizeVersion(f.getVersion()) == version;
            f.setActive(target);
            if (target) {
                f.setSupersededAt(null);
            } else if (f.getSupersededAt() == null) {
                f.setSupersededAt(now);
            }
            f.setUpdatedAt(now);
            featureRepository.save(f);
        }
        for (UserStory s : allStories) {
            boolean target = normalizeVersion(s.getVersion()) == version;
            s.setActive(target);
            if (target) {
                s.setSupersededAt(null);
            } else if (s.getSupersededAt() == null) {
                s.setSupersededAt(now);
            }
            s.setUpdatedAt(now);
            userStoryRepository.save(s);
        }
        requirement.setUpdatedAt(now);
        requirementRepository.save(requirement);

        StageApproval approval = new StageApproval();
        approval.setId(idGenerator.nextId());
        approval.setRequirementId(requirementId);
        approval.setStage(MergedStageEnum.FEATURE_STORY.name());
        approval.setAction(StageAction.ROLLBACK);
        approval.setOperatorId(operator == null ? null : operator.getId());
        approval.setOperatorName(operator == null ? null : operator.getName());
        approval.setOperatorRole(operator == null ? null : operator.getRole());
        approval.setOperateTime(now);
        approval.setComment(reason);
        approval.setTargetStage(MergedStageEnum.FEATURE_STORY.name());
        stageApprovalRepository.save(approval);

        // stageFrom/stageTo 只放阶段枚举名或 null。这里是「回滚到第几版」，不是阶段流转，
        // 版本号放 detail（否则审计表会出现 stage_from=3 这种读不懂的账）。
        auditLogService.log(requirementId, operator == null ? null : operator.getId(),
                operator == null ? "AI" : operator.getName(), "FEATURE_VERSION_ROLLBACK",
                null, null,
                Map.of("reason", reason, "activeVersion", String.valueOf(version)));
        log.info("[feature-version] req={} rollback to v{} by {}", requirementId, version,
                operator == null ? "-" : operator.getName());
        return version;
    }

    // ---------- carry_key / 人工成果迁移 ----------

    /**
     * 标题归一化：小写、去掉空白（含全角空格）与标点，仅保留字母/数字/中日韩字符。
     *
     * <p>{@link Character#isLetterOrDigit(char)} 对中日韩表意文字返回 true，对空白与标点返回 false，
     * 因此一个判断即可覆盖「保留中日韩与字母数字、去掉标点与空白」。</p>
     */
    public String carryKey(String title) {
        if (title == null) {
            return null;
        }
        StringBuilder sb = new StringBuilder(title.length());
        for (int i = 0; i < title.length(); i++) {
            char c = title.charAt(i);
            if (Character.isLetterOrDigit(c)) {
                sb.append(Character.toLowerCase(c));
            }
        }
        return sb.isEmpty() ? null : sb.toString();
    }

    /** 读时惰性锚点：carry_key 为空的历史数据现算（无需迁移脚本）。 */
    private String matchedKey(Feature feature) {
        return feature.getCarryKey() != null ? feature.getCarryKey() : carryKey(feature.getName());
    }

    private String matchedKey(UserStory story) {
        return story.getCarryKey() != null ? story.getCarryKey() : carryKey(story.getTitle());
    }

    /** 手改故事点 + 牵头人继承（AI 估点用新版估值）。 */
    private void inheritManualWork(UserStory oldStory, UserStory newStory) {
        if (oldStory.getLeader() != null) {
            newStory.setLeader(oldStory.getLeader());
        }
        if (MANUAL_ADJUSTED.equals(oldStory.getStoryPointSource()) && oldStory.getStoryPoint() != null) {
            newStory.setStoryPoint(oldStory.getStoryPoint());
            newStory.setStoryPointSource(MANUAL_ADJUSTED);
        }
    }

    /**
     * 按 AC 顺序号继承澄清状态；内容不一致时仍标记澄清，但记 WARN + 审计提示复核。
     *
     * @return 继承的澄清条数
     */
    private int inheritClarifiedAcs(UserStory oldStory, UserStory newStory) {
        List<AcceptanceCriteria> oldAcs = acRepository.findByUserStoryIdOrderByCodeAsc(oldStory.getId());
        List<AcceptanceCriteria> newAcs = acRepository.findByUserStoryIdOrderByCodeAsc(newStory.getId());
        int carried = 0;
        List<String> contentChanged = new ArrayList<>();
        int limit = Math.min(oldAcs.size(), newAcs.size());
        for (int i = 0; i < limit; i++) {
            AcceptanceCriteria oldAc = oldAcs.get(i);
            AcceptanceCriteria newAc = newAcs.get(i);
            if (oldAc.getStatus() != AcStatus.CLARIFIED) {
                continue;
            }
            newAc.setStatus(AcStatus.CLARIFIED);
            newAc.setClarifiedBy(oldAc.getClarifiedBy());
            newAc.setClarifiedAt(oldAc.getClarifiedAt());
            newAc.setUpdatedAt(Instant.now());
            acRepository.save(newAc);
            carried++;
            if (oldAc.getContent() != null && !oldAc.getContent().equals(newAc.getContent())) {
                contentChanged.add(newAc.getCode());
            }
        }
        if (!contentChanged.isEmpty()) {
            log.warn("[feature-version] story={} AC 内容已变化但仍按序号继承澄清，请复核：{}",
                    newStory.getCode(), contentChanged);
            // stageFrom/stageTo 只放阶段枚举名或 null：这里是「哪个故事」而不是阶段，
            // 故事编号放 detail（超 32 字符就撞列宽，且语义也不对）。
            auditLogService.log(newStory.getRequirementId(), null, "AI", "AC_CARRY_CONTENT_CHANGED",
                    null, null,
                    Map.of("oldStoryCode", String.valueOf(oldStory.getCode()),
                            "newStoryCode", String.valueOf(newStory.getCode()),
                            "acs", String.join(",", contentChanged),
                            "note", "AC 内容变化，澄清状态已继承，需人工复核"));
        }
        return carried;
    }

    /** 故事-仓库关联改指到新故事 id（不复制，避免 UNIQUE(userStoryId, repoId, modulePath) 冲突）。 */
    private int rePointRepoLinks(Long oldStoryId, Long newStoryId) {
        List<StoryRepoLink> links = repoLinkRepository.findByUserStoryId(oldStoryId);
        int moved = 0;
        for (StoryRepoLink link : links) {
            link.setUserStoryId(newStoryId);
            link.setUpdatedAt(Instant.now());
            repoLinkRepository.save(link);
            moved++;
        }
        return moved;
    }

    private Map<String, Feature> indexFeatures(List<Feature> features) {
        Map<String, Feature> map = new HashMap<>();
        for (Feature f : features) {
            String key = matchedKey(f);
            if (key != null) {
                map.putIfAbsent(key, f);
            }
        }
        return map;
    }

    private Map<String, UserStory> indexStories(List<UserStory> stories) {
        Map<String, UserStory> map = new HashMap<>();
        for (UserStory s : stories) {
            String key = matchedKey(s);
            if (key != null) {
                map.putIfAbsent(key, s);
            }
        }
        return map;
    }

    private void supersedeOldVersion(List<Feature> oldFeatures, List<UserStory> oldStories, Instant now) {
        for (Feature f : oldFeatures) {
            f.setActive(Boolean.FALSE);
            f.setSupersededAt(now);
            f.setUpdatedAt(now);
            featureRepository.save(f);
        }
        for (UserStory s : oldStories) {
            s.setActive(Boolean.FALSE);
            s.setSupersededAt(now);
            s.setUpdatedAt(now);
            userStoryRepository.save(s);
        }
    }

    /** 下一个版本号 = 现有最大版本 + 1（无历史 → 1）。 */
    private int nextVersion(Long requirementId) {
        int max = 0;
        for (Feature f : featureRepository.findAllVersionsByRequirementId(requirementId)) {
            max = Math.max(max, normalizeVersion(f.getVersion()));
        }
        for (UserStory s : userStoryRepository.findAllVersionsByRequirementId(requirementId)) {
            max = Math.max(max, normalizeVersion(s.getVersion()));
        }
        return max + 1;
    }

    private int normalizeVersion(Integer version) {
        return version == null || version < 1 ? 1 : version;
    }

    /**
     * 与 ④ 首版生成保持一致的 L1~L5 容错解析链。
     *
     * <p><b>v1.2 fail-closed（B2）</b>：Mock 模式下解析失败回退原草稿是无害的（草稿本身就是 Mock 产物）；
     * 但真实模式下"解析失败就沿用解析前的对象"等于<b>伪造成功</b>——用户会以为模型产出了这些故事，
     * 实际只是回显了输入。因此按<b>本次调用实际生效的模式</b>分流：Mock 回退，真实抛错。</p>
     *
     * <p>注意用 {@code aiResult.meta().mode()} 而不是再查一次 {@code aiGateway.mode()}：
     * 后者是"当前配置"，前者才是"这次产出到底谁生成的"。两者在管理员切换配置的瞬间可能不一致，
     * 用错会得出与产物来源相反的判断。</p>
     */
    private List<com.bank.aird.ai.model.FeatureDraft> tolerantParse(
            Long requirementId, List<com.bank.aird.ai.model.FeatureDraft> drafts,
            com.bank.aird.ai.AiResult<List<com.bank.aird.ai.model.FeatureDraft>> aiResult) {
        String raw = JsonUtil.toJson(drafts);
        AiStructuredOutputService.StageParseResult<List<com.bank.aird.ai.model.FeatureDraft>> parsed =
                aiStructuredOutputService.parseStageList(AiStructuredOutputService.STAGE_FEATURE_STORY,
                        requirementId, modelNameOf(aiResult), raw,
                        com.bank.aird.ai.model.FeatureDraft.class, false);
        if (parsed.value() != null) {
            return parsed.value();
        }
        boolean real = aiResult != null && aiResult.meta() != null
                && aiResult.meta().mode() == com.bank.aird.ai.AiMode.REAL;
        if (real) {
            throw new com.bank.aird.ai.AiOutputInvalidException(
                    "模型输出无法解析为特性与故事结构，已重试仍失败；请重试或改为人工编辑（真实模式不沿用旧对象）");
        }
        return drafts;
    }

    /** 留痕用的模型名：优先用本次调用真实返回的模型名。 */
    private static String modelNameOf(com.bank.aird.ai.AiResult<?> r) {
        return r == null || r.meta() == null || r.meta().modelName() == null
                ? "mock-model" : r.meta().modelName();
    }
}
