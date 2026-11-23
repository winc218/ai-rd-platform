package com.bank.aird.service.report;

import com.bank.aird.common.BusinessException;
import com.bank.aird.common.IdGenerator;
import com.bank.aird.dto.repo.RepoCreateRequest;
import com.bank.aird.entity.AuditLog;
import com.bank.aird.entity.CodeGenTask;
import com.bank.aird.entity.Repo;
import com.bank.aird.entity.RepoLeader;
import com.bank.aird.entity.Requirement;
import com.bank.aird.entity.User;
import com.bank.aird.enums.CodeGenMode;
import com.bank.aird.enums.CodeGenStatus;
import com.bank.aird.enums.LeaderSource;
import com.bank.aird.enums.MergedStageEnum;
import com.bank.aird.enums.RepoType;
import com.bank.aird.enums.RequirementStatus;
import com.bank.aird.enums.RoleEnum;
import com.bank.aird.repository.AuditLogRepository;
import com.bank.aird.repository.CodeGenTaskRepository;
import com.bank.aird.repository.RepoLeaderRepository;
import com.bank.aird.repository.RequirementRepository;
import com.bank.aird.repository.UserRepository;
import com.bank.aird.service.RbacService;
import com.bank.aird.service.repo.RepoService;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.transaction.annotation.Transactional;

import java.time.Instant;
import java.util.List;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * 报告上传的<b>横向归属闸</b>（谁能往哪个需求塞证据）。
 *
 * <p><b>病</b>：{@code POST /requirements/{id}/reports/ingest} 原来只校验权限点
 * {@code report:ingest}（纵向：你干不干这类活），不校验归属（横向：这件事归不归你）。
 * 开发人员就有该权限，于是可以往<b>任意</b> requirementId 上传报告——报告是 ⑥⑦ 的放行依据，
 * 等于可以往别人的需求里塞证据，而且接口返回 200、报告真的入库，出事复盘才看得出来。</p>
 *
 * <p><b>写法</b>：直接调 {@link RequirementIngestAccessGuard}（唯一入口），逐条覆盖放行规则
 * 1~5 与拒绝留痕；HTTP 层的「权限点仍在」由既有的
 * {@code ReportIngestPermissionTest} 守着（那类用例断言 401/403 发生的方法之前的拦截）。</p>
 */
@SpringBootTest
@Transactional
class RequirementIngestAccessGuardTest {

    private static final MergedStageEnum STAGE = MergedStageEnum.UNIT_TEST_VERIFY;

    @Autowired
    private RequirementIngestAccessGuard guard;
    @Autowired
    private RequirementRepository requirementRepository;
    @Autowired
    private CodeGenTaskRepository codeGenTaskRepository;
    @Autowired
    private RepoLeaderRepository repoLeaderRepository;
    @Autowired
    private RepoService repoService;
    @Autowired
    private UserRepository userRepository;
    @Autowired
    private RbacService rbacService;
    @Autowired
    private AuditLogRepository auditLogRepository;
    @Autowired
    private IdGenerator idGenerator;

    private User dev;
    private User qa;
    private User biz;
    private User reqm;
    private User admin;

    @BeforeEach
    void loadUsers() {
        dev = user("dev");
        qa = user("qa");
        biz = user("biz");
        reqm = user("reqm");
        admin = user("admin");
    }

    private User user(String username) {
        return userRepository.findByUsername(username)
                .orElseThrow(() -> new IllegalStateException("演示账号缺少 " + username));
    }

    private Requirement requirement(String tag) {
        Requirement r = new Requirement();
        r.setId(idGenerator.nextId());
        r.setCode(tag + "-" + r.getId());
        r.setTitle("报告上传归属闸 " + tag);
        r.setStatus(RequirementStatus.CODE_GEN_REVIEWING);
        r.setCreatedAt(Instant.now());
        r.setUpdatedAt(Instant.now());
        return requirementRepository.save(r);
    }

    private Repo repo(String key, Long ownerId) {
        return repoService.create(new RepoCreateRequest("仓库" + key, key,
                "http://gitlab.intra/x/" + key + ".git", null, "main", "职责" + key,
                "Java17", RepoType.BACKEND, "TOKEN", null, ownerId));
    }

    private void task(Requirement req, Repo repo) {
        CodeGenTask t = new CodeGenTask();
        t.setId(idGenerator.nextId());
        t.setRequirementId(req.getId());
        t.setMode(CodeGenMode.LOCAL);
        t.setStatus(CodeGenStatus.WAIT_REGISTER);
        t.setRepoId(repo.getId());
        t.setCreatedAt(Instant.now());
        t.setUpdatedAt(Instant.now());
        codeGenTaskRepository.save(t);
    }

    private RepoLeader leaderRow(Long repoId, Long requirementId, Long leaderId, LeaderSource source) {
        RepoLeader l = new RepoLeader();
        l.setId(idGenerator.nextId());
        l.setRepoId(repoId);
        l.setRequirementId(requirementId);
        l.setLeaderId(leaderId);
        l.setSource(source);
        l.setManualOverride(true);
        l.setCreatedAt(Instant.now());
        l.setUpdatedAt(Instant.now());
        return repoLeaderRepository.save(l);
    }

    private void assertAllowed(Requirement req, User user) {
        // 不抛即通过（抛了就是用例失败，信息里会带 403 文案）
        guard.assertCanIngest(req.getId(), user, STAGE);
    }

    private BusinessException assertDenied(Requirement req, User user) {
        return assertThrows(BusinessException.class,
                () -> guard.assertCanIngest(req.getId(), user, STAGE));
    }

    // ---------- 判据 1：提交人本人 ----------

    @Test
    void submitterCanIngest() {
        Requirement req = requirement("submitter");
        req.setSubmitterId(dev.getId());
        requirementRepository.save(req);

        assertAllowed(req, dev);
    }

    // ---------- 判据 2：当前负责人 ----------

    @Test
    void currentOwnerCanIngest() {
        Requirement req = requirement("owner");
        req.setSubmitterId(qa.getId());
        req.setCurrentOwnerId(dev.getId());
        requirementRepository.save(req);

        assertAllowed(req, dev);
    }

    // ---------- 判据 3：关联仓库的仓库级牵头人 ----------

    @Test
    void repoLevelLeaderCanIngest() {
        Requirement req = requirement("repo-leader");
        Repo repo = repo("ingest-leader", biz.getId()); // 负责人是 biz，避免 dev 靠 rule 5 过关
        task(req, repo);
        // 仓库级牵头人：requirementId 为空 + source=REPO
        leaderRow(repo.getId(), null, dev.getId(), LeaderSource.REPO);

        assertAllowed(req, dev);
    }

    /** 挂在需求上的牵头人行（source=REQ），且该需求还没有仓库——这时也要能传（规则 4 前半）。 */
    @Test
    void requirementLevelLeaderWithoutAnyRepoCanIngest() {
        Requirement req = requirement("req-leader");
        Repo repo = repo("ingest-reqleader", biz.getId());
        leaderRow(repo.getId(), req.getId(), dev.getId(), LeaderSource.REQ);

        assertAllowed(req, dev);
    }

    /** 关联仓库的 ownerId == 本人也放行（规则 5）。 */
    @Test
    void repoOwnerCanIngest() {
        Requirement req = requirement("repo-owner");
        Repo repo = repo("ingest-owner", dev.getId());
        task(req, repo);

        assertAllowed(req, dev);
    }

    // ---------- 判据 4：无关的人必须 403 ----------

    @Test
    void unrelatedDeveloperIsDeniedWithActionableMessage() {
        Requirement req = requirement("outsider");
        req.setSubmitterId(qa.getId());
        req.setCurrentOwnerId(biz.getId());
        requirementRepository.save(req);

        // 前置校验：确保 dev 不是靠角色过关的那种账号（否则这条用例测的就不是归属了）
        Set<String> devRoles = rbacService.roleCodesOf(dev.getId());
        assertFalse(devRoles.contains(RoleEnum.PLATFORM_ADMIN.name())
                        || devRoles.contains(RoleEnum.REQ_MANAGER.name()),
                "dev 不该是平台管理员/需求管理员，否则本用例失去意义；实际角色=" + devRoles);

        BusinessException e = assertDenied(req, dev);

        assertEquals(403, e.getCode(), "跨需求上传必须 403");
        assertTrue(e.getMessage().contains("不能为它提交测试证据"),
                "消息要说清「不能为它提交证据」，而不是只说「无权限」：" + e.getMessage());
        assertTrue(e.getMessage().contains("提交人") && e.getMessage().contains("负责人"),
                "要指出他缺的是哪种关系，便于自查：" + e.getMessage());
    }

    // ---------- 判据 5：平台管理员 / 需求管理员 ----------

    @Test
    void platformAdminCanIngestEvenWithoutAnyRelation() {
        Requirement req = requirement("admin");
        req.setSubmitterId(dev.getId());
        req.setCurrentOwnerId(qa.getId());
        requirementRepository.save(req);

        assertAllowed(req, admin);
    }

    @Test
    void requirementManagerCanIngestEvenWithoutAnyRelation() {
        Requirement req = requirement("reqm");
        req.setSubmitterId(dev.getId());
        req.setCurrentOwnerId(qa.getId());
        requirementRepository.save(req);

        assertAllowed(req, reqm);
    }

    // ---------- 判据 6：拒绝必须留痕 ----------

    @Test
    void denialWritesAuditWithRequirementIdAndReason() throws Exception {
        Requirement req = requirement("audit");
        req.setSubmitterId(qa.getId());
        req.setCurrentOwnerId(biz.getId());
        requirementRepository.save(req);

        int before = deniedAudits().size();
        assertDenied(req, dev);

        List<AuditLog> rows = deniedAudits();
        assertEquals(before + 1, rows.size(), "拒绝必须写一条 REPORT_INGEST_DENIED（往证据链塞东西是可查事件）");
        AuditLog row = rows.get(rows.size() - 1);
        assertEquals(dev.getId(), row.getActorId(), "要记下是谁尝试的");
        assertNull(row.getStageFrom(), "没有阶段流转发生：stage_from 必须为空（这两列是 VARCHAR(32) 阶段名语义）");
        assertNull(row.getStageTo(), "同上");

        JsonNode detail = new ObjectMapper().readTree(row.getDetailJson());
        assertEquals(req.getId(), detail.path("requirementId").asLong(), "detail 里要能查到需求");
        assertEquals("UNIT_TEST_VERIFY", detail.path("stage").asText(), "detail 里要记下他声称的阶段");
        assertFalse(detail.path("reason").asText().isBlank(), "detail 里要写清拒绝原因");
        assertTrue(detail.path("reason").asText().contains("提交人"),
                "原因要说明缺哪种关系：" + detail.path("reason").asText());
    }

    // ---------- 附带：404 不许被 403 掩盖 ----------

    @Test
    void missingRequirementIs404NotForbidden() {
        // 用「前后计数」而不是「库里为空」：本类虽是 @Transactional，但其它类（真实 HTTP 那批）
        // 会在共享内存库里留下 DENIED 行，绝对断言会红在别人的数据上。
        int before = deniedAudits().size();

        BusinessException e = assertThrows(BusinessException.class,
                () -> guard.assertCanIngest(999_999_999L, dev, STAGE));

        assertEquals(404, e.getCode(),
                "需求不存在必须是 404：说成 403 会让人去申请权限，而真正原因是 id 写错了");
        assertTrue(e.getMessage().contains("需求不存在"), "沿用既有文案：" + e.getMessage());
        assertEquals(before, deniedAudits().size(), "404 不是「被拒绝的越权尝试」，不该记 DENIED 账");
    }

    private List<AuditLog> deniedAudits() {
        return auditLogRepository.findAll().stream()
                .filter(a -> RequirementIngestAccessGuard.DENIED_ACTION.equals(a.getAction()))
                .toList();
    }
}
