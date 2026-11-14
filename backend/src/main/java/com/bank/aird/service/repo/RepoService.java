package com.bank.aird.service.repo;

import com.bank.aird.common.BusinessException;
import com.bank.aird.common.IdGenerator;
import com.bank.aird.dto.repo.RepoCreateRequest;
import com.bank.aird.dto.repo.RepoOptionVO;
import com.bank.aird.dto.repo.RepoUpdateRequest;
import com.bank.aird.dto.repo.RepoVO;
import com.bank.aird.entity.Repo;
import com.bank.aird.enums.RepoProvider;
import com.bank.aird.enums.RepoStatus;
import com.bank.aird.enums.RepoType;
import com.bank.aird.repository.CodeGenTaskRepository;
import com.bank.aird.repository.RepoChangeDependencyRepository;
import com.bank.aird.repository.RepoLeaderRepository;
import com.bank.aird.repository.RepoModuleRepository;
import com.bank.aird.repository.RepoProfileDraftRepository;
import com.bank.aird.repository.RepoProfileRepository;
import com.bank.aird.repository.RepoRepository;
import com.bank.aird.repository.ReqRepoLinkRepository;
import com.bank.aird.repository.StoryRepoLinkRepository;
import com.bank.aird.service.UserService;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.Instant;
import java.util.List;

/**
 * 仓库注册中心服务（对齐 07 §2.2.1 / PRD §4G）。
 *
 * <p>注册字段：名称/业务键/GitLab 地址/职责/技术栈/负责人；Git 凭据仅存引用 credentialRef。
 * 删除保护：被需求/故事/任务引用不可删（409），优先停用（#48），删除需二次确认。</p>
 */
@Service
public class RepoService {

    private final RepoRepository repoRepository;
    private final RepoModuleRepository repoModuleRepository;
    private final RepoProfileRepository repoProfileRepository;
    private final RepoProfileDraftRepository repoProfileDraftRepository;
    private final ReqRepoLinkRepository reqRepoLinkRepository;
    private final StoryRepoLinkRepository storyRepoLinkRepository;
    private final CodeGenTaskRepository codeGenTaskRepository;
    private final RepoChangeDependencyRepository repoChangeDependencyRepository;
    private final RepoLeaderRepository repoLeaderRepository;
    private final UserService userService;
    private final IdGenerator idGenerator;

    public RepoService(RepoRepository repoRepository,
                       RepoModuleRepository repoModuleRepository,
                       RepoProfileRepository repoProfileRepository,
                       RepoProfileDraftRepository repoProfileDraftRepository,
                       ReqRepoLinkRepository reqRepoLinkRepository,
                       StoryRepoLinkRepository storyRepoLinkRepository,
                       CodeGenTaskRepository codeGenTaskRepository,
                       RepoChangeDependencyRepository repoChangeDependencyRepository,
                       RepoLeaderRepository repoLeaderRepository,
                       UserService userService,
                       IdGenerator idGenerator) {
        this.repoRepository = repoRepository;
        this.repoModuleRepository = repoModuleRepository;
        this.repoProfileRepository = repoProfileRepository;
        this.repoProfileDraftRepository = repoProfileDraftRepository;
        this.reqRepoLinkRepository = reqRepoLinkRepository;
        this.storyRepoLinkRepository = storyRepoLinkRepository;
        this.codeGenTaskRepository = codeGenTaskRepository;
        this.repoChangeDependencyRepository = repoChangeDependencyRepository;
        this.repoLeaderRepository = repoLeaderRepository;
        this.userService = userService;
        this.idGenerator = idGenerator;
    }

    /** 新建仓库（repoKey 唯一校验）。 */
    @Transactional
    public Repo create(RepoCreateRequest req) {
        if (req.name() == null || req.name().isBlank()) {
            throw new BusinessException(400, "仓库名称不能为空");
        }
        if (req.repoKey() == null || req.repoKey().isBlank()) {
            throw new BusinessException(400, "仓库业务键 repoKey 不能为空");
        }
        if (req.gitlabUrl() == null || req.gitlabUrl().isBlank()) {
            throw new BusinessException(400, "GitLab 地址不能为空");
        }
        if (repoRepository.existsByRepoKey(req.repoKey())) {
            throw BusinessException.conflict("仓库业务键已存在：" + req.repoKey());
        }
        Repo r = new Repo();
        r.setId(idGenerator.nextId());
        r.setName(req.name());
        r.setRepoKey(req.repoKey());
        r.setGitlabUrl(req.gitlabUrl());
        r.setProjectId(req.projectId());
        r.setProvider(normalizeProvider(req.provider(), "GITLAB"));
        r.setDefaultBranch((req.defaultBranch() == null || req.defaultBranch().isBlank())
                ? "main" : req.defaultBranch());
        r.setResponsibility(req.responsibility());
        r.setTechStack(req.techStack());
        r.setType(req.type() == null ? RepoType.BACKEND : req.type());
        r.setStatus(RepoStatus.ACTIVE);
        r.setAuthMode((req.authMode() == null || req.authMode().isBlank()) ? "TOKEN" : req.authMode());
        r.setCredentialRef(req.credentialRef());
        r.setOwnerId(req.ownerId());
        r.setCreatedAt(Instant.now());
        r.setUpdatedAt(Instant.now());
        return repoRepository.save(r);
    }

    /** 更新仓库（可空字段不覆盖；repoKey 不可改）。 */
    @Transactional
    public Repo update(Long id, RepoUpdateRequest req) {
        Repo r = getOrThrow(id);
        if (req.name() != null && !req.name().isBlank()) r.setName(req.name());
        if (req.gitlabUrl() != null && !req.gitlabUrl().isBlank()) r.setGitlabUrl(req.gitlabUrl());
        if (req.projectId() != null) r.setProjectId(req.projectId());
        // provider 为 null = 不修改（切换平台会换掉整套 API 协议，不能被「没带这个字段」悄悄重置）
        if (req.provider() != null) r.setProvider(normalizeProvider(req.provider(), null));
        if (req.defaultBranch() != null && !req.defaultBranch().isBlank()) r.setDefaultBranch(req.defaultBranch());
        if (req.responsibility() != null) r.setResponsibility(req.responsibility());
        if (req.techStack() != null) r.setTechStack(req.techStack());
        if (req.type() != null) r.setType(req.type());
        if (req.authMode() != null && !req.authMode().isBlank()) r.setAuthMode(req.authMode());
        if (req.credentialRef() != null) r.setCredentialRef(req.credentialRef());
        if (req.ownerId() != null) r.setOwnerId(req.ownerId());
        r.setUpdatedAt(Instant.now());
        return repoRepository.save(r);
    }

    /** 变更状态（启停/索引态）。 */    @Transactional
    public Repo updateStatus(Long id, RepoStatus status) {
        if (status == null) {
            throw new BusinessException(400, "仓库状态不能为空");
        }
        Repo r = getOrThrow(id);
        r.setStatus(status);
        r.setUpdatedAt(Instant.now());
        return repoRepository.save(r);
    }

    /**
     * 删除仓库（#48：被引用不可删，优先停用；删除需二次确认）。
     *
     * @param confirm 二次确认标记
     */
    @Transactional
    public void delete(Long id, boolean confirm) {
        Repo r = getOrThrow(id);
        if (isReferenced(id)) {
            throw BusinessException.conflict("该仓库已被需求/故事/代码生成任务引用，无法删除；如需下线请改为停用");
        }
        if (!confirm) {
            throw BusinessException.conflict("删除仓库需二次确认（confirm=true）；建议优先停用");
        }
        repoModuleRepository.deleteByRepoId(id);
        repoProfileDraftRepository.deleteByRepoId(id);
        repoProfileRepository.deleteByRepoId(id);
        repoLeaderRepository.deleteByRepoId(id);
        repoRepository.delete(r);
    }

    /** 是否被需求/故事/任务/跨仓库依赖引用。 */
    public boolean isReferenced(Long repoId) {
        return reqRepoLinkRepository.existsByRepoId(repoId)
                || storyRepoLinkRepository.existsByRepoId(repoId)
                || codeGenTaskRepository.existsByRepoId(repoId)
                || repoChangeDependencyRepository.existsByFromRepoIdOrToRepoId(repoId, repoId);
    }

    public Repo getOrThrow(Long id) {
        return repoRepository.findById(id)
                .orElseThrow(() -> BusinessException.notFound("仓库不存在: " + id));
    }

    /**
     * 仓库下拉选项（<b>低权限</b>：仅需登录即可访问，供无 {@code repo:manage} 权限的角色在
     * 关联/交付设定等场景选择仓库；参照 {@code GET /users/options} 模式）。
     *
     * <p>仅返回<b>启用</b>（{@link RepoStatus#ACTIVE}）仓库，且仅暴露非敏感最小字段集
     * （{@link RepoOptionVO}），<b>不返回</b> gitlabUrl / credentialRef 等敏感字段。</p>
     */
    public List<RepoOptionVO> options() {
        return repoRepository.findByStatus(RepoStatus.ACTIVE).stream()
                .map(RepoOptionVO::of)
                .toList();
    }

    /** 仓库列表（关键词/类型/状态）。 */
    public List<RepoVO> list(String keyword, String type, String status) {
        String kw = (keyword == null || keyword.isBlank()) ? null : keyword.trim();
        RepoType typeEnum = (type == null || type.isBlank()) ? null : RepoType.valueOf(type);
        RepoStatus statusEnum = (status == null || status.isBlank()) ? null : RepoStatus.valueOf(status);
        return repoRepository.search(kw, typeEnum, statusEnum).stream().map(this::toVO).toList();
    }

    /** 组装仓库视图（含模块数/是否有已确认档案/负责人名）。 */
    public RepoVO toVO(Repo r) {
        long moduleCount = repoModuleRepository.countByRepoId(r.getId());
        boolean hasProfile = repoProfileRepository
                .findFirstByRepoIdAndHumanConfirmedTrueOrderByVersionDesc(r.getId()).isPresent();
        return RepoVO.base(r, userService.nameOf(r.getOwnerId()), moduleCount, hasProfile);
    }

    /**
     * 归一化托管平台。
     *
     * @param raw        原始入参；{@code null}/空白返回 {@code fallback}
     * @param fallback   未指定时的取值（新建用 "GITLAB"；更新传 {@code null} 表示「不修改」，
     *                   但那种情况调用方已先行判空，不会走到这里）
     * @throws BusinessException 取值不在 GITLAB / GITHUB 之内——<b>明确 400，而不是静默回退</b>：
     *                   静默回退会让用户以为建的是 GitHub 仓库，实际路由仍走 GitLab
     */
    private String normalizeProvider(String raw, String fallback) {
        try {
            RepoProvider p = RepoProvider.parseOrNull(raw);
            return p == null ? fallback : p.name();
        } catch (IllegalArgumentException e) {
            throw new BusinessException(400, e.getMessage());
        }
    }
}
