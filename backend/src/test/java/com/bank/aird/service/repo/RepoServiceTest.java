package com.bank.aird.service.repo;

import com.bank.aird.common.BusinessException;
import com.bank.aird.common.IdGenerator;
import com.bank.aird.dto.repo.RepoCreateRequest;
import com.bank.aird.dto.repo.RepoOptionVO;
import com.bank.aird.dto.repo.RepoUpdateRequest;
import com.bank.aird.entity.Requirement;
import com.bank.aird.entity.Repo;
import com.bank.aird.entity.ReqRepoLink;
import com.bank.aird.enums.LinkSource;
import com.bank.aird.enums.RepoStatus;
import com.bank.aird.enums.RepoType;
import com.bank.aird.enums.RequirementStatus;
import com.bank.aird.repository.RepoRepository;
import com.bank.aird.repository.ReqRepoLinkRepository;
import com.bank.aird.repository.RequirementRepository;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.transaction.annotation.Transactional;

import java.time.Instant;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * 仓库注册中心：CRUD / 唯一键 / 删除保护（被引用 409）/ 删除二次确认 / 停用优先。
 */
@SpringBootTest
@Transactional
class RepoServiceTest {

    @Autowired
    private RepoService repoService;
    @Autowired
    private RepoRepository repoRepository;
    @Autowired
    private ReqRepoLinkRepository reqRepoLinkRepository;
    @Autowired
    private RequirementRepository requirementRepository;
    @Autowired
    private IdGenerator idGenerator;

    private RepoCreateRequest createReq(String key) {
        return new RepoCreateRequest("订单服务后端", key, "http://gitlab.intra/order/" + key + ".git",
                "order/" + key, "main", "订单支付服务", "Java17/SpringBoot3", RepoType.BACKEND,
                "TOKEN", "cred/k8s/order", 1L);
    }

    @Test
    void createAndGetRepo() {
        Repo repo = repoService.create(createReq("order-backend"));
        assertNotNull(repo.getId());
        assertEquals("order-backend", repo.getRepoKey());
        assertEquals(RepoStatus.ACTIVE, repo.getStatus());
        assertEquals("main", repo.getDefaultBranch());
        Repo loaded = repoService.getOrThrow(repo.getId());
        assertEquals("订单支付服务", loaded.getResponsibility());
    }

    @Test
    void createRejectsDuplicateRepoKey() {
        repoService.create(createReq("dup-key"));
        assertThrows(BusinessException.class, () -> repoService.create(createReq("dup-key")));
    }

    @Test
    void updateAndStatus() {
        Repo repo = repoService.create(createReq("upd-key"));
        Repo updated = repoService.update(repo.getId(),
                new RepoUpdateRequest("订单服务后端V2", null, null, null, "订单支付服务+结算", "Java21", null, null, null, 2L));
        assertEquals("订单服务后端V2", updated.getName());
        assertEquals("Java21", updated.getTechStack());
        assertEquals(2L, updated.getOwnerId());

        Repo disabled = repoService.updateStatus(repo.getId(), RepoStatus.DISABLED);
        assertEquals(RepoStatus.DISABLED, disabled.getStatus());
    }

    @Test
    void deleteBlockedWhenReferenced() {
        Repo repo = repoService.create(createReq("ref-key"));
        // 构造一条需求关联，模拟被引用
        Requirement req = new Requirement();
        req.setId(idGenerator.nextId());
        req.setCode("REQ-UT-" + req.getId());
        req.setTitle("订单支付服务优化");
        req.setStatus(RequirementStatus.PENDING_REVIEW);
        req.setCreatedAt(Instant.now());
        req.setUpdatedAt(Instant.now());
        requirementRepository.save(req);

        ReqRepoLink link = new ReqRepoLink();
        link.setId(idGenerator.nextId());
        link.setRequirementId(req.getId());
        link.setRepoId(repo.getId());
        link.setSource(LinkSource.MANUAL);
        link.setCreatedAt(Instant.now());
        link.setUpdatedAt(Instant.now());
        reqRepoLinkRepository.save(link);

        assertTrue(repoService.isReferenced(repo.getId()));
        assertThrows(BusinessException.class, () -> repoService.delete(repo.getId(), true));
    }

    @Test
    void deleteRequiresSecondConfirmationAndSucceeds() {
        Repo repo = repoService.create(createReq("del-key"));
        assertThrows(BusinessException.class, () -> repoService.delete(repo.getId(), false));
        repoService.delete(repo.getId(), true);
        assertTrue(repoRepository.findById(repo.getId()).isEmpty());
    }

    @Test
    void listWithFilters() {
        repoService.create(createReq("list-key-alpha"));
        repoService.create(createReq("list-key-beta"));
        assertTrue(repoService.list("list-key-alpha", null, null).stream()
                .anyMatch(v -> "list-key-alpha".equals(v.repoKey())));
        assertTrue(repoService.list(null, RepoType.BACKEND.name(), null).size() >= 2);
        assertTrue(repoService.list(null, null, RepoStatus.ACTIVE.name()).size() >= 2);
    }

    /**
     * 仓库下拉选项（低权限接口）：仅返回启用仓库，且仅暴露最小非敏感字段集。
     */
    @Test
    void optionsReturnActiveReposWithMinimalFields() {
        Repo active = repoService.create(createReq("opt-active-key"));
        Repo toDisable = repoService.create(createReq("opt-disabled-key"));
        repoService.updateStatus(toDisable.getId(), RepoStatus.DISABLED);

        List<RepoOptionVO> options = repoService.options();

        // 仅启用（ACTIVE）仓库出现在选项中
        assertTrue(options.stream().anyMatch(o -> "opt-active-key".equals(o.repoKey())));
        assertTrue(options.stream().noneMatch(o -> "opt-disabled-key".equals(o.repoKey())));

        RepoOptionVO hit = options.stream()
                .filter(o -> "opt-active-key".equals(o.repoKey()))
                .findFirst().orElseThrow();
        assertEquals(active.getId(), hit.id());
        assertEquals("订单服务后端", hit.name());
        assertEquals(RepoType.BACKEND.name(), hit.type());
        assertEquals(RepoStatus.ACTIVE.name(), hit.status());
    }
}
