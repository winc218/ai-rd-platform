package com.bank.aird.service.codegen;

import com.bank.aird.infra.CommitFileActions;
import org.junit.jupiter.api.Test;

import java.util.Set;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;

/**
 * {@code changeType} 缺失或与仓库现状矛盾时的推断与阻断。
 *
 * <p><b>修的洞</b>：PR #5 把硬编码的 {@code "create"} 改成 {@code CommitFileActions.actionOf(changeType)}，
 * 但 {@code actionOf} 对缺失值是「一律落 create」。模板产物根本没有 {@code changeType}，
 * 于是当模型说「这是改一个已有文件」时仍按新建提交，上游回
 * {@code A file with this name already exists} —— 又是一次「模型说了什么，平台没照做」。</p>
 *
 * <p><b>本类的判据分三类，不能混</b>：</p>
 * <ol>
 *   <li><b>模型说了，就照做</b>（{@code CREATE} → create，{@code MODIFY} → update）；</li>
 *   <li><b>模型没说，按仓库索引推断</b>（索引里有 → update，没有 → create）；</li>
 *   <li><b>推不出来，返回 {@code null} 让调用方阻断</b>——包括「模型说的和仓库现状矛盾」
 *       （说新建但已存在、说修改但不存在），那种情况不是「模型没说话」，是「模型说错了」，
 *       猜一个方向只会把错误推给上游去报。</li>
 * </ol>
 *
 * <p><b>索引不可用（{@code null}）与索引为空不是一回事</b>：索引为空是「仓库里确实没有这个文件」
 * （可信事实），索引不可用是「我们不知道仓库里有什么」（未知）。把「未知」当成「空」，
 * 就会在一堆本该是 update 的文件上按 create 提交，全部被上游拒绝——或者更糟，
 * 在允许 upsert 的版本上静默产生一批重复文件。</p>
 */
class ChangeTypeInferenceTest {

    private static final Set<String> INDEXED = Set.of("src/main/java/A.java", "src/main/java/B.java");

    // ---------- 第一类：模型说了，就照做 ----------

    @Test
    void changeType为CREATE时_直接返回create() {
        assertEquals(CommitFileActions.CREATE,
                CommitFileActions.actionOfOrInfer("CREATE", "src/main/java/New.java", Set.of()));
    }

    @Test
    void changeType为MODIFY时_直接返回update() {
        assertEquals(CommitFileActions.UPDATE,
                CommitFileActions.actionOfOrInfer("MODIFY", "src/main/java/A.java", INDEXED));
    }

    @Test
    void changeType为MODIFIED别名也认() {
        assertEquals(CommitFileActions.UPDATE,
                CommitFileActions.actionOfOrInfer("modified", "src/main/java/A.java", INDEXED));
    }

    @Test
    void changeType为DELETE且索引有该路径时返回delete() {
        assertEquals(CommitFileActions.DELETE,
                CommitFileActions.actionOfOrInfer("DELETE", "src/main/java/A.java", INDEXED));
    }

    // ---------- 第二类：模型没说，按索引推断 ----------

    @Test
    void changeType缺失_且索引有该路径_返回update() {
        assertEquals(CommitFileActions.UPDATE,
                CommitFileActions.actionOfOrInfer(null, "src/main/java/A.java", INDEXED),
                "仓库里已经有这个文件，模型没说是新建还是修改 —— 按已存在处理才是改");
    }

    @Test
    void changeType缺失_且索引无该路径_返回create() {
        assertEquals(CommitFileActions.CREATE,
                CommitFileActions.actionOfOrInfer(null, "src/main/java/Brand-new.java", INDEXED),
                "仓库里没有这个文件，按新建处理");
    }

    @Test
    void changeType空白也按缺失处理() {
        assertEquals(CommitFileActions.UPDATE,
                CommitFileActions.actionOfOrInfer("   ", "src/main/java/A.java", INDEXED),
                "空白与 null 同义，不能一个按缺失推断、一个当未知值落 create");
    }

    @Test
    void 路径反斜杠归一后再查索引() {
        assertEquals(CommitFileActions.UPDATE,
                CommitFileActions.actionOfOrInfer(null, "src\\main\\java\\A.java", INDEXED),
                "模型偶尔给反斜杠路径；不归一就查不到索引，会误判成新建");
    }

    // ---------- 第三类：推不出来，阻断 ----------

    @Test
    void changeType缺失_且索引为空_返回null() {
        assertNull(CommitFileActions.actionOfOrInfer(null, "src/main/java/A.java", Set.of()),
                "索引为空意味着「这个仓库一个文件都没索引到」，那不是一个可以据此判新建的事实");
    }

    @Test
    void changeType缺失_且索引不可用_返回null() {
        assertNull(CommitFileActions.actionOfOrInfer(null, "src/main/java/A.java", null),
                "索引不可用是「不知道仓库里有什么」，不是「什么都没有」——必须阻断，不许猜成新建");
    }

    @Test
    void changeType为MODIFY_但索引无该路径_返回null() {
        assertNull(CommitFileActions.actionOfOrInfer("MODIFY", "src/main/java/Missing.java", INDEXED),
                "模型说要改一个仓库里不存在的文件，这是模型说错了，不是没说");
    }

    @Test
    void changeType为CREATE_但索引已有该路径_返回null() {
        assertNull(CommitFileActions.actionOfOrInfer("CREATE", "src/main/java/A.java", INDEXED),
                "模型说新建一个已存在的文件，上游必然拒绝；在提交前就说清楚比让上游报错好");
    }

    @Test
    void changeType为DELETE_但索引无该路径_返回null() {
        assertNull(CommitFileActions.actionOfOrInfer("DELETE", "src/main/java/Missing.java", INDEXED),
                "删一个不存在的文件同样是矛盾");
    }

    @Test
    void 索引不可用时模型明确给了changeType仍然照做() {
        // 索引不可用只影响「推断」，不影响「照做」：模型明确说了 CREATE，
        // 我们没有理由因为查不到索引就阻断它。
        assertEquals(CommitFileActions.CREATE,
                CommitFileActions.actionOfOrInfer("CREATE", "src/main/java/New.java", null));
        assertEquals(CommitFileActions.UPDATE,
                CommitFileActions.actionOfOrInfer("MODIFY", "src/main/java/A.java", null));
    }

    @Test
    void 路径为null时返回null() {
        assertNull(CommitFileActions.actionOfOrInfer(null, null, INDEXED),
                "没有路径就没法查索引，只能阻断");
    }

    // ---------- 与 actionOf 的关系：不能改坏原有语义 ----------

    @Test
    void actionOf原有的未知值落create语义不变() {
        // actionOf 是「没有索引可用时」的旧入口，别的调用方还在用；
        // 未知值仍落 create（可见的失败优于猜出来的成功），这条不在本任务里改。
        assertEquals(CommitFileActions.CREATE, CommitFileActions.actionOf("WHATEVER"));
        assertEquals(CommitFileActions.CREATE, CommitFileActions.actionOf(null));
    }
}
