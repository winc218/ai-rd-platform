package com.bank.aird.service.codegen;

import com.bank.aird.common.BusinessException;
import com.bank.aird.infra.CommitFileActions;
import com.bank.aird.infra.CommitPublisher;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * 把产物接成待提交文件时的判定：<b>推不出变化类型就整批阻断，不猜</b>。
 *
 * <p>本类测的是「接线」这一层，不是 {@link CommitFileActions#actionOfOrInfer} 本身
 * （那层由 {@code ChangeTypeInferenceTest} 覆盖）。接线层只有三件事要保证：</p>
 * <ol>
 *   <li>每个文件都过闸门，一个推不出来就<b>整批</b>不提交（不做「能提交的先提交」）；</li>
 *   <li>阻断时抛的是 {@code 409}，且文案说清<b>是哪种推不出来</b>——用户据此才知道该改什么；</li>
 *   <li>推得出来时，action 与路径都如实透传。</li>
 * </ol>
 *
 * <p><b>为什么文案要分情况</b>：三种「推不出来」对用户的含义完全不同——
 * 「模型没说是新建还是修改，且仓库没索引」是<b>缺信息</b>，让用户先建索引；
 * 「模型说是修改，但仓库里没有这个文件」是<b>模型说错了</b>，要用户核对产物；
 * 「模型说是新建，但仓库里已经有」同样是模型说错，但改法相反（应改成修改）。
 * 一句话概括成「变化类型无法确定」会把三条路都堵死。</p>
 */
class PublishBlobsGateTest {

    private static final Set<String> INDEX = Set.of("src/main/java/com/bank/x/A.java");

    // ---------- 推得出来：正常接线 ----------

    @Test
    void 模型声明新建且索引无该路径_按create提交() {
        List<CommitPublisher.FileBlob> blobs = build(
                List.of(artifact("src/main/java/com/bank/x/New.java", "CREATE")), INDEX);

        assertEquals(1, blobs.size());
        assertEquals(CommitFileActions.CREATE, blobs.get(0).action());
        assertEquals("src/main/java/com/bank/x/New.java", blobs.get(0).filePath());
    }

    @Test
    void 模型未声明但索引有该路径_按update提交() {
        List<CommitPublisher.FileBlob> blobs = build(
                List.of(artifact("src/main/java/com/bank/x/A.java", null)), INDEX);

        assertEquals(CommitFileActions.UPDATE, blobs.get(0).action(),
                "仓库里已有这个文件，模型没声明时按修改处理");
    }

    @Test
    void 模型未声明且索引无该路径_按create提交() {
        List<CommitPublisher.FileBlob> blobs = build(
                List.of(artifact("src/main/java/com/bank/x/Brand-new.java", null)), INDEX);

        assertEquals(CommitFileActions.CREATE, blobs.get(0).action());
    }

    @Test
    void 内容如实透传() {
        List<CommitPublisher.FileBlob> blobs = build(
                List.of(artifact("src/main/java/com/bank/x/New.java", "CREATE")), INDEX);

        assertEquals("class X {}", blobs.get(0).content(), "内容不能在这一层被改写");
    }

    // ---------- 推不出来：整批阻断 ----------

    @Test
    void 模型未声明且索引为空_阻断() {
        BusinessException e = assertThrows(BusinessException.class,
                () -> build(List.of(artifact("src/main/java/com/bank/x/A.java", null)), Set.of()));

        assertEquals(409, e.getCode(), "变化类型推不出来是「状态冲突」，让用户核对后重试，不是 500");
        assertTrue(e.getMessage().contains("变化类型无法确定"), e.getMessage());
        assertTrue(e.getMessage().contains("索引"), "要说明是索引查不到：" + e.getMessage());
    }

    @Test
    void 索引不可用时阻断且文案说清是索引不可用() {
        BusinessException e = assertThrows(BusinessException.class,
                () -> build(List.of(artifact("src/main/java/com/bank/x/A.java", null)), null));

        assertEquals(409, e.getCode());
        assertTrue(e.getMessage().contains("索引不可用"),
                "「索引不可用」与「索引里没有」不是一回事，文案必须区分：" + e.getMessage());
    }

    @Test
    void 模型声明修改但索引无该路径_阻断且文案指明模型说错了() {
        BusinessException e = assertThrows(BusinessException.class,
                () -> build(List.of(artifact("src/main/java/com/bank/x/Missing.java", "MODIFY")), INDEX));

        assertEquals(409, e.getCode());
        assertTrue(e.getMessage().contains("修改"), e.getMessage());
        assertTrue(e.getMessage().contains("不存在") || e.getMessage().contains("没有"),
                "要说明仓库里没有这个文件：" + e.getMessage());
    }

    @Test
    void 模型声明新建但索引已有该路径_阻断且文案指明应改方向() {
        BusinessException e = assertThrows(BusinessException.class,
                () -> build(List.of(artifact("src/main/java/com/bank/x/A.java", "CREATE")), INDEX));

        assertEquals(409, e.getCode());
        assertTrue(e.getMessage().contains("已存在"), e.getMessage());
    }

    @Test
    void 文案里带出具体路径() {
        BusinessException e = assertThrows(BusinessException.class,
                () -> build(List.of(artifact("src/main/java/com/bank/x/A.java", null)), Set.of()));

        assertTrue(e.getMessage().contains("src/main/java/com/bank/x/A.java"),
                "必须点名是哪个文件，否则用户要翻日志才知道：" + e.getMessage());
    }

    // ---------- 混批 ----------

    @Test
    void 五个文件里有一个推不出来时整批阻断() {
        List<PlatformGenCoordinator.GenArtifact> artifacts = List.of(
                artifact("src/main/java/com/bank/x/A.java", null),
                artifact("src/main/java/com/bank/x/B.java", "CREATE"),
                artifact("src/main/java/com/bank/x/C.java", "CREATE"),
                artifact("src/main/java/com/bank/x/D.java", "CREATE"),
                artifact("src/main/java/com/bank/x/E.java", "CREATE"));

        // A 在索引里（→update），B~E 不在索引里但声明了 CREATE（→create），所以这批应当全部推得出
        assertDoesNotThrowBatch(artifacts, INDEX);

        // 把 A 的声明改成 MODIFY 并让它不在索引里，才制造出一个推不出来的
        List<PlatformGenCoordinator.GenArtifact> bad = List.of(
                artifact("src/main/java/com/bank/x/A.java", "CREATE"),
                artifact("src/main/java/com/bank/x/B.java", "CREATE"),
                artifact("src/main/java/com/bank/x/C.java", "CREATE"),
                artifact("src/main/java/com/bank/x/D.java", "CREATE"),
                artifact("src/main/java/com/bank/x/E.java", "CREATE"));

        BusinessException e = assertThrows(BusinessException.class, () -> build(bad, INDEX),
                "A 已存在却声明新建 —— 整批阻断，不做「另外四个先提交」");
        assertEquals(409, e.getCode());
    }

    // ---------- helper ----------

    /**
     * 直接调生产方法（不是测试专用后门）：{@code toFileBlobs} 是协调器真实使用的接线点，
     * 这样测的就是线上跑的那条路径，不是一份平行实现。
     */
    private List<CommitPublisher.FileBlob> build(List<PlatformGenCoordinator.GenArtifact> artifacts,
                                                 Set<String> indexedPaths) {
        return PlatformGenCoordinator.toFileBlobs(artifacts, indexedPaths);
    }

    private void assertDoesNotThrowBatch(List<PlatformGenCoordinator.GenArtifact> artifacts, Set<String> index) {
        List<CommitPublisher.FileBlob> blobs = build(artifacts, index);
        assertEquals(artifacts.size(), blobs.size(), "全部推得出来时应当每个文件一条");
    }

    private PlatformGenCoordinator.GenArtifact artifact(String path, String changeType) {
        return new PlatformGenCoordinator.GenArtifact(path, "Cls", "class X {}", false, changeType);
    }
}
