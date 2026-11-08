package com.bank.aird.service;

import com.bank.aird.common.IdGenerator;
import com.bank.aird.dto.repo.RepoScopeVO;
import com.bank.aird.entity.ReqRepoLink;
import com.bank.aird.entity.Requirement;
import com.bank.aird.entity.User;
import com.bank.aird.enums.LinkSource;
import com.bank.aird.enums.RequirementStatus;
import com.bank.aird.repository.ReqRepoLinkRepository;
import com.bank.aird.repository.RepoRepository;
import com.bank.aird.repository.RequirementRepository;
import com.bank.aird.repository.UserRepository;
import com.bank.aird.service.repo.RepoScopeResolver;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.transaction.annotation.Transactional;

import java.time.Instant;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * v1.1 B1 ④ 门禁语义：人工指定即视为确认，且必须留下真实留痕。
 *
 * <p>前端「已自动确认（人工指定即视为确认）」的第二行（关联人 / 时间）只能来自
 * `REPO_LINK_CONFIRM` 审计，所以这里钉住三件事：</p>
 * <ol>
 *   <li>初始无关联：`confirmed=false`，`confirmedAt/confirmedByName` 均为 null（前端整段不显示）；</li>
 *   <li>`addManualReqLink` 之后：`confirmed=true`、`linkCount=1`、`confirmedAt` 有值、
 *       `confirmedByName` 等于操作人姓名，且确实写了 `REPO_LINK_CONFIRM` 审计；</li>
 *   <li>只有 AI 推测关联（未人工确认）：`confirmed=false`、无时间/人、无审计留痕——
 *       不许把「AI 猜的」说成已确认。</li>
 * </ol>
 */
@SpringBootTest
@Transactional
class RepoScopeConfirmTraceTest {

    private static final String CONFIRM_ACTION = "REPO_LINK_CONFIRM";

    @Autowired
    private RepoScopeResolver scopeResolver;
    @Autowired
    private RequirementRepository requirementRepository;
    @Autowired
    private RepoRepository repoRepository;
    @Autowired
    private ReqRepoLinkRepository reqRepoLinkRepository;
    @Autowired
    private UserRepository userRepository;
    @Autowired
    private AuditLogService auditLogService;
    @Autowired
    private IdGenerator idGenerator;

    private Requirement newRequirement(String suffix) {
        Requirement r = new Requirement();
        r.setId(idGenerator.nextId());
        r.setCode("REQ-SCOPE-" + suffix);
        r.setTitle("④ 门禁留痕契约：" + suffix);
        r.setStatus(RequirementStatus.FEATURE_STORY_PENDING_CONFIRM);
        r.setP0Unclosed(0);
        r.setP1Unclosed(0);
        r.setArchived(false);
        r.setCreatedAt(Instant.now());
        r.setUpdatedAt(Instant.now());
        return requirementRepository.save(r);
    }

    private Long firstRepoId() {
        return repoRepository.findAll().get(0).getId();
    }

    private User admin() {
        return userRepository.findByUsername("admin").orElseThrow();
    }

    @Test
    void manualLinkWritesConfirmTraceAndScopeExposesOperatorAndTime() {
        Requirement req = newRequirement("MANUAL");
        RepoScopeVO before = scopeResolver.scopeOf(req.getId());
        assertFalse(before.confirmed(), "初始无关联不得判定为已确认");
        assertEquals(0, before.linkCount());
        assertNull(before.confirmedAt(), "无留痕时 confirmedAt 必须为 null（前端整段不显示）");
        assertNull(before.confirmedByName(), "无留痕时 confirmedByName 必须为 null");
        assertFalse(auditLogService.existsAction(req.getId(), CONFIRM_ACTION));

        User operator = admin();
        scopeResolver.addManualReqLink(req.getId(), firstRepoId(), "契约测试：人工指定", operator.getId());

        RepoScopeVO after = scopeResolver.scopeOf(req.getId());
        assertTrue(after.confirmed(), "人工指定即视为确认（v1.1 B1 口径）");
        assertEquals(1, after.linkCount());
        assertNotNull(after.confirmedAt(), "人工指定必须产生可展示的确认时间");
        assertEquals(operator.getName(), after.confirmedByName(), "关联人必须与实际操作人一致");
        assertTrue(auditLogService.existsAction(req.getId(), CONFIRM_ACTION),
                "人工指定必须写 REPO_LINK_CONFIRM 审计，否则前端不许声称「已自动确认」");
    }

    @Test
    void aiOnlyLinkIsNotConfirmedAndHasNoTrace() {
        Requirement req = newRequirement("AI-ONLY");
        ReqRepoLink link = new ReqRepoLink();
        link.setId(idGenerator.nextId());
        link.setRequirementId(req.getId());
        link.setRepoId(firstRepoId());
        link.setSource(LinkSource.AI);
        link.setReason("AI 推测：命中关键词");
        link.setHumanOverridden(false);
        link.setCreatedAt(Instant.now());
        link.setUpdatedAt(Instant.now());
        reqRepoLinkRepository.save(link);

        RepoScopeVO scope = scopeResolver.scopeOf(req.getId());
        assertFalse(scope.confirmed(), "仅 AI 推测不得视为已确认");
        assertEquals(1, scope.linkCount());
        assertNull(scope.confirmedAt(), "未人工确认时不得有确认时间");
        assertNull(scope.confirmedByName());
        assertFalse(auditLogService.existsAction(req.getId(), CONFIRM_ACTION),
                "仅 AI 关联不得产生 REPO_LINK_CONFIRM 留痕");
    }
}
