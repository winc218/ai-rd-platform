package com.bank.aird.service.report;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.nio.charset.StandardCharsets;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * {@link RepoArchiveReader}：<b>只物化命中的 entry</b>。
 *
 * <p><b>为什么这条性质要用测试钉住</b>：它同时是性能与内存安全的下限。复用
 * {@code RepoIndexService#unzip}（每个 entry 都 {@code readAllBytes}）不会报错，只会
 * 在「客户仓库大了」的那天才炸——而那天正好是投产日。</p>
 *
 * <p>判据不看「跑得快不快」（机器差异太大），只看<b>结构</b>：
 * {@code entriesMaterialized} 是我们自己读成字节的 entry 数。5 万个条目的归档里它是 1，
 * 就说明没有对每个 entry 都 readAllBytes。</p>
 */
class RepoArchiveReaderTest {

    private static final String DIR = ".aird/reports/unit-test";
    private static final Set<String> WANTED = Set.of("jacoco.xml", "build-info.json", "TEST-Demo.xml");

    private final RepoArchiveReader reader = new RepoArchiveReader();

    private static byte[] utf8(String s) {
        return s.getBytes(StandardCharsets.UTF_8);
    }

    @Test
    @DisplayName("只有约定目录下、文件名命中的 entry 被读成字节（其余一律不读）")
    void onlyConventionDirHitsAreMaterialized() {
        Map<String, byte[]> files = new LinkedHashMap<>();
        files.put("src/main/java/A.java", utf8("class A {}"));
        files.put("src/test/java/ATest.java", utf8("class ATest {}"));
        files.put("README.md", utf8("# demo"));
        files.put(DIR + "/jacoco.xml", utf8("<report/>"));
        files.put(DIR + "/notes.txt", utf8("不是受理的类型"));
        byte[] zip = ArchiveFixtures.zip("proj-abc123", files);

        RepoArchiveReader.Scan scan = reader.read(zip, DIR, WANTED::contains);

        assertEquals(1, scan.matched().size(), "只该拿到 jacoco.xml：" + scan.matched().keySet());
        assertEquals(1, scan.entriesMaterialized(), "只许读出 1 个 entry 的字节");
        assertEquals(utf8("<report/>").length, scan.bytesMaterialized(), "读出的字节数必须正好是那一份");
        assertTrue(scan.entriesSeen() > scan.entriesMaterialized(), "遍历到 ≠ 读取到");
        assertFalse(scan.hasElsewhere());
    }

    @Test
    @DisplayName("5 万个条目的归档：只物化 1 个 entry（证明没有对每个 entry 都 readAllBytes）")
    void hugeArchiveStillMaterializesOnlyTheHit() {
        byte[] report = utf8("<report name=\"demo\"/>");
        Map<String, byte[]> files = new LinkedHashMap<>();
        byte[] filler = utf8("package x; // filler filler");
        for (int i = 0; i < 50_000; i++) {
            files.put("src/main/java/pkg" + (i % 200) + "/F" + i + ".java", filler);
        }
        files.put(DIR + "/jacoco.xml", report);
        byte[] zip = ArchiveFixtures.zip("proj-big", files);

        RepoArchiveReader.Scan scan = reader.read(zip, DIR, WANTED::contains);

        assertEquals(1, scan.entriesMaterialized(),
                "5 万 entry 里只该读 1 个：entriesMaterialized=" + scan.entriesMaterialized());
        assertEquals(report.length, scan.bytesMaterialized());
        assertEquals(50_001 + 1, scan.entriesSeen(), "顶层目录 entry + 5 万文件 + 1 份报告");
        assertNotNull(scan.matched().get(DIR + "/jacoco.xml"));
    }

    @Test
    @DisplayName("超过单文件上限的 entry 被跳过并记账（不返回半截内容）")
    void oversizedEntryIsSkippedNotTruncated() {
        byte[] tooBig = new byte[4096];
        Map<String, byte[]> files = new LinkedHashMap<>();
        files.put(DIR + "/jacoco.xml", tooBig);
        byte[] zip = ArchiveFixtures.zip("proj-abc123", files);

        RepoArchiveReader.Scan scan = reader.read(zip, DIR, WANTED::contains, 1024);

        assertTrue(scan.matched().isEmpty(), "超限文件不许物化（半截内容算出的 sha256 没有意义）");
        assertEquals(0, scan.entriesMaterialized());
        assertEquals(1, scan.oversized().size(), "要记账，否则上层会把它读成「树里没有这个文件」");
        assertTrue(scan.oversized().get(0).endsWith("jacoco.xml"));
    }

    @Test
    @DisplayName("同名文件在约定目录之外 → 记进 elsewhere，但仍然不物化")
    void sameNameOutsideConventionDirGoesToElsewhere() {
        Map<String, byte[]> files = new LinkedHashMap<>();
        files.put("target/surefire-reports/TEST-Demo.xml", utf8("<testsuite/>"));
        byte[] zip = ArchiveFixtures.zip("proj-abc123", files);

        RepoArchiveReader.Scan scan = reader.read(zip, DIR, WANTED::contains);

        assertTrue(scan.matched().isEmpty());
        assertTrue(scan.hasElsewhere(), "同名文件出现在别处必须被记下来——这是「没按约定路径」的唯一证据");
        assertTrue(scan.elsewhere().get(0).contains("target/surefire-reports/TEST-Demo.xml"), scan.elsewhere().toString());
        assertEquals(0, scan.entriesMaterialized(), "elsewhere 只记路径，不读字节");
    }

    @Test
    @DisplayName("不带顶层目录的归档也能命中（自建 CI 打的包不一定有前缀）")
    void archiveWithoutTopDirIsSupported() {
        byte[] report = utf8("<report name=\"demo\"/>");
        byte[] zip = ArchiveFixtures.zip(null, ArchiveFixtures.files(DIR + "/jacoco.xml", report));

        RepoArchiveReader.Scan scan = reader.read(zip, DIR, WANTED::contains);

        assertEquals(1, scan.matched().size());
        assertEquals(report.length, scan.bytesMaterialized());
    }

    @Test
    @DisplayName("空归档 / 不是 zip：一律抛 ArchiveReadException（好让上层落「未取得」）")
    void brokenArchiveIsAnExplicitFailure() {
        assertThrows(RepoArchiveReader.ArchiveReadException.class,
                () -> reader.read(new byte[0], DIR, WANTED::contains),
                "空归档不能当成「树里没有这个文件」");
        assertThrows(RepoArchiveReader.ArchiveReadException.class,
                () -> reader.read(utf8("这不是 zip"), DIR, WANTED::contains));
    }
}
