package com.bank.aird.infra;

import com.bank.aird.config.GitLabConfig;
import org.junit.jupiter.api.Test;

import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * GitLab REST 客户端（Mock 模式）：建分支/提交/建 MR/回查全链路可跑通并记录调用。
 */
class GitLabApiClientTest {

    @Test
    void mockModeRunsFullChainAndRecordsCalls() {
        GitLabApiClient client = new GitLabApiClient(new GitLabConfig());
        assertTrue(client.isMock(), "开发环境默认 Mock 模式");

        String project = "order/order-backend";
        String branch = "feature/REQ-PLAN2026001-001";

        // 建分支
        GitLabApiClient.BranchInfo branchInfo = client.createBranch(project, branch, "main", null);
        assertTrue(branchInfo.exists());
        assertEquals(branch, branchInfo.name());

        // 提交产物
        CommitPublisher.CommitResult commit = client.commitFiles(project, branch, "feat: 生成",
                List.of(new CommitPublisher.FileBlob("create", "a/A.java", "class A {}")),
                new CommitPublisher.GitAuthor("张三", "zhangsan@bank.com"), null);
        assertNotNull(commit.sha());
        assertEquals(1, commit.fileCount());

        // 分支 HEAD 应更新为提交 sha
        GitLabApiClient.BranchInfo head = client.getBranch(project, branch, null);
        assertTrue(head.exists());
        assertEquals(commit.sha(), head.commitSha());

        // 查 commit（含 author 信息）
        GitLabApiClient.CommitInfo ci = client.getCommit(project, commit.sha(), null);
        assertTrue(ci.exists());
        assertEquals("张三", ci.authorName());
        assertEquals("zhangsan@bank.com", ci.authorEmail());
        assertEquals(1, ci.changedFileCount());

        // 建 MR
        GitLabApiClient.MrInfo mr = client.createMergeRequest(project, branch, "main", "标题", "描述", null);
        assertTrue(mr.exists());
        assertNotNull(mr.iid());
        assertNotNull(mr.webUrl());

        // 调用记录
        assertFalse(client.callLog().isEmpty());
    }

    @Test
    void missingBranchAndCommitReportNotExists() {
        GitLabApiClient client = new GitLabApiClient(new GitLabConfig());
        assertFalse(client.getBranch("p/x", "feature/none", null).exists());
        assertFalse(client.getCommit("p/x", "deadbeef", null).exists());
        assertFalse(client.getMrApprovals("p/x", "1", null).approved());
    }

    @Test
    void mockArchiveReturnsZipAndSimulationHooks() {
        GitLabApiClient client = new GitLabApiClient(new GitLabConfig());
        byte[] zip = client.getProjectArchive("p/x", "main", "zip", null);
        assertTrue(zip.length > 0, "Mock 模式应返回样例归档");

        // 模拟用户本地 push 后回查可见（模式B）
        client.simulateMockCommit("p/x", "sha1", "feature/u",
                "李四", "lisi@bank.com", "李四", "lisi@bank.com", "msg", List.of("f1", "f2"));
        assertTrue(client.getBranch("p/x", "feature/u", null).exists());
        assertEquals("lisi@bank.com", client.getCommit("p/x", "sha1", null).authorEmail());
    }

    /**
     * 【P0 关键测试改进】Mock committer 不得恒等于 author —— 应<b>按实际鉴权凭据</b>决定：
     * 服务账号 Token 鉴权 → committer = 服务账号；个人凭据 Token → committer = author。
     * 如此才能如实暴露「服务账号 push 的 committer 实为服务账号」，杜绝假绿。
     */
    @Test
    void mockCommitterReflectsPushCredentialNotAlwaysAuthor() {
        GitLabConfig cfg = new GitLabConfig();
        cfg.setToken("glpat-service-account-xyz");
        cfg.setServiceAccountName("平台服务账号");
        cfg.setServiceAccountEmail("svc@platform.local");
        GitLabApiClient client = new GitLabApiClient(cfg);
        String project = "order/svc-backend";
        String branch = "feature/SVC";
        client.createBranch(project, branch, "main", cfg.getToken());

        // 服务账号 Token 鉴权 → committer = 服务账号（≠ author=张三）
        CommitPublisher.CommitResult svc = client.commitFiles(project, branch, "feat: svc",
                List.of(new CommitPublisher.FileBlob("create", "a/A.java", "class A {}")),
                new CommitPublisher.GitAuthor("张三", "zhangsan@bank.com"), cfg.getToken());
        GitLabApiClient.CommitInfo svcInfo = client.getCommit(project, svc.sha(), null);
        assertEquals("zhangsan@bank.com", svcInfo.authorEmail(), "author = 注入的牵头人");
        assertEquals("svc@platform.local", svcInfo.committerEmail(), "committer = 服务账号（如实反映）");
        assertNotEquals("zhangsan@bank.com", svcInfo.committerEmail(), "committer 不得等于 author（非假绿）");

        // 个人凭据 Token（≠ 服务账号 Token）→ committer = author（牵头人本人）
        CommitPublisher.CommitResult personal = client.commitFiles(project, branch, "feat: personal",
                List.of(new CommitPublisher.FileBlob("create", "b/B.java", "class B {}")),
                new CommitPublisher.GitAuthor("李四", "lisi@bank.com"), "glpat-personal-token");
        GitLabApiClient.CommitInfo personalInfo = client.getCommit(project, personal.sha(), null);
        assertEquals("lisi@bank.com", personalInfo.authorEmail());
        assertEquals("lisi@bank.com", personalInfo.committerEmail(), "个人凭据 push → committer = author");
    }
}
