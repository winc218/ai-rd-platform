package com.bank.aird.service.repo;

import com.bank.aird.common.BusinessException;
import com.bank.aird.common.IdGenerator;
import com.bank.aird.common.JsonUtil;
import com.bank.aird.dto.repo.RepoProfileDraftVO;
import com.bank.aird.dto.repo.RepoProfileVO;
import com.bank.aird.entity.Repo;
import com.bank.aird.entity.RepoModule;
import com.bank.aird.entity.RepoProfile;
import com.bank.aird.entity.RepoProfileDraft;
import com.bank.aird.enums.DraftStatus;
import com.bank.aird.enums.ProfileSource;
import com.bank.aird.repository.RepoModuleRepository;
import com.bank.aird.repository.RepoProfileDraftRepository;
import com.bank.aird.repository.RepoProfileRepository;
import com.bank.aird.service.UserService;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.time.Instant;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * 仓库档案生成器（AI 草拟 + 人工确认，决策8，对齐 07 §2.2.3 / §6.2 / PRD §4I.2）。
 *
 * <p>AI 只产出 {@link RepoProfileDraft}（#39 人工触发）；必须人工确认后才生成/更新
 * {@link RepoProfile}（humanConfirmed=true，version+1）。未确认的档案不参与推理。</p>
 */
@Service
public class RepoProfileGenerator {

    private final RepoService repoService;
    private final RepoModuleRepository repoModuleRepository;
    private final RepoProfileRepository repoProfileRepository;
    private final RepoProfileDraftRepository repoProfileDraftRepository;
    private final UserService userService;
    private final IdGenerator idGenerator;

    public RepoProfileGenerator(RepoService repoService,
                               RepoModuleRepository repoModuleRepository,
                               RepoProfileRepository repoProfileRepository,
                               RepoProfileDraftRepository repoProfileDraftRepository,
                               UserService userService,
                               IdGenerator idGenerator) {
        this.repoService = repoService;
        this.repoModuleRepository = repoModuleRepository;
        this.repoProfileRepository = repoProfileRepository;
        this.repoProfileDraftRepository = repoProfileDraftRepository;
        this.userService = userService;
        this.idGenerator = idGenerator;
    }

    /**
     * AI 草拟档案（人工触发，状态 PENDING）。
     *
     * <p>草拟内容取自仓库字段 + 模块清单（模块职责为推测命中的关键依据）。
     * 生成结构化 draftJson；AI 语义增强由 T03/T04 的 AI 网关接入（当前为规则化草拟）。</p>
     */
    @Transactional
    public RepoProfileDraft generateDraft(Long repoId) {
        Repo repo = repoService.getOrThrow(repoId);
        List<RepoModule> modules = repoModuleRepository.findByRepoIdOrderBySortAsc(repoId);

        List<Map<String, Object>> moduleViews = new ArrayList<>();
        for (RepoModule m : modules) {
            Map<String, Object> mv = new LinkedHashMap<>();
            mv.put("modulePath", m.getModulePath());
            mv.put("moduleName", m.getModuleName());
            mv.put("responsibility", m.getResponsibility());
            moduleViews.add(mv);
        }
        Map<String, Object> draft = new LinkedHashMap<>();
        draft.put("responsibility", repo.getResponsibility());
        draft.put("techStack", repo.getTechStack());
        draft.put("modules", moduleViews);
        draft.put("architectureNotes", "（AI 草拟占位：请人工补充命名/分层/禁止项等架构约定）");

        RepoProfileDraft d = new RepoProfileDraft();
        d.setId(idGenerator.nextId());
        d.setRepoId(repoId);
        d.setDraftJson(JsonUtil.toJson(draft));
        d.setBasedOnProfileId(repoProfileRepository
                .findFirstByRepoIdAndHumanConfirmedTrueOrderByVersionDesc(repoId)
                .map(RepoProfile::getId).orElse(null));
        d.setStatus(DraftStatus.PENDING);
        d.setAiModelName("rule-based-draft");
        d.setCreatedAt(Instant.now());
        return repoProfileDraftRepository.save(d);
    }

    /** 当前待确认草稿（可空）。 */
    public RepoProfileDraft currentDraft(Long repoId) {
        repoService.getOrThrow(repoId);
        return repoProfileDraftRepository
                .findFirstByRepoIdAndStatusOrderByCreatedAtDesc(repoId, DraftStatus.PENDING)
                .orElse(null);
    }

    /**
     * 人工确认草稿 → 固化为权威档案（humanConfirmed=true，version+1）。
     *
     * @param editedContent 人工编辑后的档案内容（可空则取草稿）
     */
    @Transactional
    public RepoProfile confirm(Long repoId, Long draftId, Map<String, Object> editedContent, Long operatorId) {
        Repo repo = repoService.getOrThrow(repoId);
        RepoProfileDraft draft = resolveDraft(repoId, draftId);
        Map<String, Object> content = mergeContent(draft, editedContent);

        String responsibility = str(content.get("responsibility"));
        String techStack = str(content.get("techStack"));
        String architectureNotes = str(content.get("architectureNotes"));
        String moduleSummaryJson = moduleSummary(content);

        int nextVersion = repoProfileRepository
                .findFirstByRepoIdAndHumanConfirmedTrueOrderByVersionDesc(repoId)
                .map(p -> p.getVersion() + 1).orElse(1);

        RepoProfile profile = new RepoProfile();
        profile.setId(idGenerator.nextId());
        profile.setRepoId(repoId);
        profile.setResponsibility(responsibility == null ? repo.getResponsibility() : responsibility);
        profile.setTechStack(techStack == null ? repo.getTechStack() : techStack);
        profile.setModuleSummaryJson(moduleSummaryJson);
        profile.setArchitectureNotes(architectureNotes);
        profile.setSource(editedContent == null || editedContent.isEmpty()
                ? ProfileSource.AI_DRAFTED : ProfileSource.MANUAL);
        profile.setHumanConfirmed(true);
        profile.setConfirmedBy(operatorId);
        profile.setConfirmedAt(Instant.now());
        profile.setVersion(nextVersion);
        profile.setContentSha256(sha256((responsibility == null ? "" : responsibility) + "|"
                + (techStack == null ? "" : techStack) + "|"
                + (moduleSummaryJson == null ? "" : moduleSummaryJson) + "|"
                + (architectureNotes == null ? "" : architectureNotes)));
        profile.setCreatedAt(Instant.now());
        profile.setUpdatedAt(Instant.now());
        RepoProfile saved = repoProfileRepository.save(profile);

        draft.setStatus(DraftStatus.CONFIRMED);
        draft.setReviewedBy(operatorId);
        draft.setReviewedAt(Instant.now());
        repoProfileDraftRepository.save(draft);
        return saved;
    }

    /** 当前已确认档案（推理基线，可空）。 */
    public RepoProfile activeProfile(Long repoId) {
        return repoProfileRepository.findFirstByRepoIdAndHumanConfirmedTrueOrderByVersionDesc(repoId)
                .orElse(null);
    }

    /** 档案版本历史（倒序）。 */
    public List<RepoProfile> history(Long repoId) {
        repoService.getOrThrow(repoId);
        return repoProfileRepository.findByRepoIdOrderByVersionDesc(repoId);
    }

    public RepoProfileVO toProfileVO(RepoProfile p) {
        if (p == null) {
            return null;
        }
        return RepoProfileVO.of(p, userService.nameOf(p.getConfirmedBy()));
    }

    public RepoProfileDraftVO toDraftVO(RepoProfileDraft d) {
        return d == null ? null : RepoProfileDraftVO.of(d);
    }

    // ---------- 内部辅助 ----------

    private RepoProfileDraft resolveDraft(Long repoId, Long draftId) {
        RepoProfileDraft draft = (draftId != null)
                ? repoProfileDraftRepository.findById(draftId)
                .orElseThrow(() -> BusinessException.notFound("档案草稿不存在: " + draftId))
                : repoProfileDraftRepository
                .findFirstByRepoIdAndStatusOrderByCreatedAtDesc(repoId, DraftStatus.PENDING)
                .orElseThrow(() -> BusinessException.notFound("仓库无待确认的档案草稿，请先生成草稿: " + repoId));
        if (!repoId.equals(draft.getRepoId())) {
            throw BusinessException.notFound("草稿不属于该仓库: " + draftId);
        }
        if (draft.getStatus() != DraftStatus.PENDING) {
            throw BusinessException.conflict("该草稿状态为「" + draft.getStatus().getLabel() + "」，不可确认");
        }
        return draft;
    }

    @SuppressWarnings("unchecked")
    private Map<String, Object> mergeContent(RepoProfileDraft draft, Map<String, Object> editedContent) {
        Map<String, Object> base = new LinkedHashMap<>();
        Map<String, Object> parsed = JsonUtil.fromJson(draft.getDraftJson(), Map.class);
        if (parsed != null) {
            base.putAll(parsed);
        }
        if (editedContent != null) {
            base.putAll(editedContent);
        }
        return base;
    }

    /** 模块清单快照 JSON（优先取人工编辑的 moduleSummaryJson，否则由 modules 列表序列化）。 */
    private String moduleSummary(Map<String, Object> content) {
        Object explicit = content.get("moduleSummaryJson");
        if (explicit instanceof String s && !s.isBlank()) {
            return s;
        }
        Object modules = content.get("modules");
        if (modules != null) {
            return JsonUtil.toJson(modules);
        }
        return null;
    }

    private String str(Object v) {
        return v == null ? null : String.valueOf(v);
    }

    private String sha256(String text) {
        try {
            MessageDigest md = MessageDigest.getInstance("SHA-256");
            byte[] bytes = md.digest(text.getBytes(StandardCharsets.UTF_8));
            StringBuilder sb = new StringBuilder(bytes.length * 2);
            for (byte b : bytes) {
                sb.append(Character.forDigit((b >> 4) & 0xF, 16));
                sb.append(Character.forDigit(b & 0xF, 16));
            }
            return sb.toString();
        } catch (Exception e) {
            throw new IllegalStateException("计算档案内容哈希失败: " + e.getMessage(), e);
        }
    }
}
