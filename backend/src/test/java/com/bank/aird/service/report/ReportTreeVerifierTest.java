package com.bank.aird.service.report;

import com.bank.aird.common.IdGenerator;
import com.bank.aird.entity.Repo;
import com.bank.aird.enums.MergedStageEnum;
import com.bank.aird.infra.GitLabApiClient;
import com.bank.aird.repository.RepoRepository;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.transaction.annotation.Transactional;

import java.nio.charset.StandardCharsets;
import java.util.LinkedHashMap;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * 报告 ↔ 代码树对账（V40 / T03）：<b>五态必须分得开</b>。
 *
 * <p>这条判据的关键不在「通过时返回通过」，而在<b>失败时说不说得清为什么</b>：
 * 没找到 / 没按约定路径提交 / 内容不一致 / 没读到，四者对用户的下一步动作完全不同——
 * 换流水线 / 改 CI 输出目录 / 查构建缓存 / 重试。压成一句「未通过」等于什么都没说，
 * 而把「没读到」写成「没有」更是把平台的无能说成客户的问题。</p>
 */
@SpringBootTest
@Transactional
class ReportTreeVerifierTest {

    private static final String SHA = "abc1234def567890abc1234def567890abc12345";
    private static final String DIR = ".aird/reports/unit-test";

    @Autowired
    private ReportTreeVerifier verifier;
    @Autowired
    private GitLabApiClient gitLabApiClient;
    @Autowired
    private RepoRepository repoRepository;
    @Autowired
    private IdGenerator idGenerator;

    private Repo repo;
    private Map<String, byte[]> uploaded;

    @BeforeEach
    void setUp() {
        repo = new Repo();
        repo.setId(idGenerator.nextId());
        repo.setName("对账仓库" + repo.getId());
        repo.setRepoKey("tree-" + repo.getId());
        repo.setGitlabUrl("http://gitlab.intra/x/tree.git");
        repo.setResponsibility("证据等级树对账");
        repo = repoRepository.save(repo);

        uploaded = new LinkedHashMap<>();
        uploaded.put("build-info.json", utf8("{\"commitSha\":\"" + SHA + "\"}"));
        uploaded.put("jacoco.xml", utf8("<report name=\"demo\"><counter type=\"LINE\"/></report>"));
        uploaded.put("TEST-Demo.xml", utf8("<testsuite name=\"DemoTest\" tests=\"3\"/>"));
    }

    private static byte[] utf8(String s) {
        return s.getBytes(StandardCharsets.UTF_8);
    }

    /** 把上传件原样放进约定目录（= 客户 CI 把报告提交进仓库的那种情形）。 */
    private Map<String, byte[]> sameFilesUnderConventionDir() {
        Map<String, byte[]> files = new LinkedHashMap<>();
        for (Map.Entry<String, byte[]> e : uploaded.entrySet()) {
            files.put(DIR + "/" + e.getKey(), e.getValue());
        }
        return files;
    }

    private ReportTreeVerifier.Result verify() {
        return verifier.verify(repo.getId(), MergedStageEnum.UNIT_TEST_VERIFY, SHA, uploaded, null);
    }

    @Test
    @DisplayName("① 约定路径下同名且 sha256 一致 → VERIFIED，reportCommit 落被验 commit")
    void verifiedWhenBytesMatch() {
        gitLabApiClient.simulateMockArchive(repo.getRepoKey(), SHA,
                ArchiveFixtures.zip("proj-" + SHA, sameFilesUnderConventionDir()));

        ReportTreeVerifier.Result result = verify();

        assertEquals(ReportTreeVerifier.TreeState.VERIFIED, result.state(), result.note());
        assertTrue(result.verified());
        assertEquals(SHA, result.reportCommit(), "报告所在提交 = 取树用的那个 commit");
        assertNotNull(result.paths());
        assertTrue(result.paths().contains(DIR + "/jacoco.xml"), result.paths());
        assertTrue(result.note().startsWith("VERIFIED："), "说明列必须以状态码开头（判定器按它分流）：" + result.note());
        assertEquals(Boolean.TRUE, result.flag());
    }

    @Test
    @DisplayName("② 同名但内容不一致 → MISMATCH（并写清两边 sha 前缀）")
    void mismatchWhenBytesDiffer() {
        Map<String, byte[]> files = sameFilesUnderConventionDir();
        files.put(DIR + "/jacoco.xml", utf8("<report name=\"demo\"><counter type=\"LINE\" missed=\"9\"/></report>"));
        gitLabApiClient.simulateMockArchive(repo.getRepoKey(), SHA,
                ArchiveFixtures.zip("proj-" + SHA, files));

        ReportTreeVerifier.Result result = verify();

        assertEquals(ReportTreeVerifier.TreeState.MISMATCH, result.state(), result.note());
        assertFalse(result.verified());
        assertNull(result.reportCommit(), "没通过时「报告在哪个提交里」仍然未知，不许写一个值");
        assertTrue(result.note().startsWith("MISMATCH："), result.note());
        assertTrue(result.note().contains("jacoco.xml"), "要说清是哪一份不一致：" + result.note());
        assertEquals(Boolean.FALSE, result.flag());
    }

    @Test
    @DisplayName("③ 约定路径下没有 → NOT_FOUND（树确实读到了）")
    void notFoundWhenAbsentFromConventionDir() {
        Map<String, byte[]> files = new LinkedHashMap<>();
        files.put("src/main/java/A.java", utf8("class A {}"));
        gitLabApiClient.simulateMockArchive(repo.getRepoKey(), SHA,
                ArchiveFixtures.zip("proj-" + SHA, files));

        ReportTreeVerifier.Result result = verify();

        assertEquals(ReportTreeVerifier.TreeState.NOT_FOUND, result.state(), result.note());
        assertTrue(result.note().startsWith("NOT_FOUND："), result.note());
        assertTrue(result.note().contains("共 "), "要说明树是读到了的（否则读者分不清有没有取到树）：" + result.note());
    }

    @Test
    @DisplayName("④ 取归档失败 → READ_FAILED，说明里不许出现「不存在」")
    void readFailureIsNotAbsence() {
        gitLabApiClient.simulateMockArchiveFailure(repo.getRepoKey(), SHA, "上游 500");

        ReportTreeVerifier.Result result = verify();

        assertEquals(ReportTreeVerifier.TreeState.READ_FAILED, result.state(), result.note());
        assertTrue(result.note().startsWith("READ_FAILED："), result.note());
        assertFalse(result.note().contains("不存在"),
                "「没读到」不许写成「不存在」——那是把平台的无能说成客户的问题：" + result.note());
        assertTrue(result.note().contains("未取得"), result.note());
        assertFalse(result.verified());
        assertNull(result.reportCommit());
    }

    @Test
    @DisplayName("同名文件在约定路径之外 → PATH_NOT_CONVENTIONAL（不是「树里没有」）")
    void notConventionalPathIsItsOwnState() {
        Map<String, byte[]> files = new LinkedHashMap<>();
        files.put("target/surefire-reports/jacoco.xml", uploaded.get("jacoco.xml"));
        files.put("target/surefire-reports/build-info.json", uploaded.get("build-info.json"));
        files.put("target/surefire-reports/TEST-Demo.xml", uploaded.get("TEST-Demo.xml"));
        gitLabApiClient.simulateMockArchive(repo.getRepoKey(), SHA,
                ArchiveFixtures.zip("proj-" + SHA, files));

        ReportTreeVerifier.Result result = verify();

        assertEquals(ReportTreeVerifier.TreeState.PATH_NOT_CONVENTIONAL, result.state(), result.note());
        assertTrue(result.note().startsWith("PATH_NOT_CONVENTIONAL："), result.note());
        assertTrue(result.note().contains("target/surefire-reports"), "要告诉客户它被提交到哪了：" + result.note());
    }

    @Test
    @DisplayName("没有可定位的提交 / 仓库 → READ_FAILED（不是 NOT_FOUND）")
    void missingCommitOrRepoIsReadFailed() {
        ReportTreeVerifier.Result noCommit = verifier.verify(repo.getId(), MergedStageEnum.UNIT_TEST_VERIFY,
                null, uploaded, null);
        assertEquals(ReportTreeVerifier.TreeState.READ_FAILED, noCommit.state());
        assertTrue(noCommit.note().startsWith("READ_FAILED："), noCommit.note());

        ReportTreeVerifier.Result noRepo = verifier.verify(null, MergedStageEnum.UNIT_TEST_VERIFY,
                SHA, uploaded, null);
        assertEquals(ReportTreeVerifier.TreeState.READ_FAILED, noRepo.state());
        assertFalse(noRepo.note().contains("不存在"));
    }

    @Test
    @DisplayName("阶段与约定子目录：⑥→unit-test、⑦→api-test；别的阶段没有报告通道")
    void stageMapsToConventionSubDir() {
        assertEquals("unit-test", ReportTreeVerifier.stageDir(MergedStageEnum.UNIT_TEST_VERIFY));
        assertEquals("api-test", ReportTreeVerifier.stageDir(MergedStageEnum.API_CASE_TEST));
        assertNull(ReportTreeVerifier.stageDir(MergedStageEnum.CODE_GEN_REVIEW));
    }

    @Test
    @DisplayName("API 用例测试走 api-test 子目录（路径是约定的一部分，别让 ⑥⑦ 共用目录）")
    void apiTestStageUsesApiTestDir() {
        Map<String, byte[]> files = new LinkedHashMap<>();
        for (Map.Entry<String, byte[]> e : uploaded.entrySet()) {
            files.put(".aird/reports/api-test/" + e.getKey(), e.getValue());
        }
        gitLabApiClient.simulateMockArchive(repo.getRepoKey(), SHA,
                ArchiveFixtures.zip("proj-" + SHA, files));

        ReportTreeVerifier.Result result = verifier.verify(repo.getId(), MergedStageEnum.API_CASE_TEST,
                SHA, uploaded, null);

        assertEquals(ReportTreeVerifier.TreeState.VERIFIED, result.state(), result.note());
        assertTrue(result.paths().contains(".aird/reports/api-test/jacoco.xml"), result.paths());
    }
}
