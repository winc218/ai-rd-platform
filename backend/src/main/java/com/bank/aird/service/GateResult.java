package com.bank.aird.service;

/**
 * 阶段门禁的判定结果。
 *
 * <p><b>为什么要独立成类型</b>（AC-37）：原先「阶段能不能过」是一个裸布尔
 * （{@code Boolean.TRUE.equals(fr.get("passed"))}），它既说不清为什么没过，
 * 也无法与报告里的三态对上。把结论升级成「三态 + 原因 + 说明」之后：</p>
 * <ul>
 *   <li>前端/审计可以按 {@link Cause} 决定下一步该做什么，而不是只能给人看一句话；</li>
 *   <li>{@code NOT_VERIFIED} 与 {@code FAIL} 必须分开——前者是「没数据」，后者是「不合格」，
 *       混成一个 false 会让人把「去接执行器」误当成「去改代码」。</li>
 * </ul>
 *
 * @param verdict 三态结论
 * @param cause   原因分类；{@link Verdict#PASS} 时为 {@link Cause#NONE}
 * @param detail  人读的说明（进阻断记录，也会出现在阶段原因里）
 */
public record GateResult(Verdict verdict, Cause cause, String detail) {

    /** 门禁三态。{@code NOT_VERIFIED} 不构成通过。 */
    public enum Verdict { PASS, FAIL, NOT_VERIFIED }

    /** 未通过的原因分类。 */
    public enum Cause {
        /** 通过。 */
        NONE,
        /** 调用方没给文件级结果（数据缺失）。下一步：查编排链路，不是改业务代码。 */
        NO_FILE_RESULTS,
        /** 有文件级结果 {@code passed != true}。下一步：改代码或改单测。 */
        FILES_NOT_PASSED,
        /** 覆盖率采到了但未达阈值。下一步：补测试。 */
        COVERAGE_FAILED,
        /**
         * 外部报告（surefire/junit）里有用例失败。
         *
         * <p>与 {@link #COVERAGE_FAILED} 分开：覆盖率不达标是「测得不够」，用例失败是
         * 「测了没过」。前者补用例，后者改代码——下一步动作不同，压成一个值会让人做错事。</p>
         */
        TESTS_FAILED,
        /** 覆盖率没采到，无法判定。下一步：接执行器 / 回填报告——<b>不是改代码</b>。 */
        COVERAGE_NOT_COLLECTED,
        /**
         * ⑦ 没收到<b>归属成立</b>的接口用例执行报告，无法判定。
         *
         * <p>与 {@link #COVERAGE_NOT_COLLECTED} 分开：⑦ 降级后不看覆盖率，它缺的是「有没有报告」，
         * 而不是「覆盖率采到没」。下一步动作也不同——去传/补一份归属能对上的 ⑦ 报告，
         * 而不是去接什么覆盖率执行器。</p>
         */
        API_REPORT_MISSING
    }

    public static GateResult pass() {
        return new GateResult(Verdict.PASS, Cause.NONE, null);
    }

    public static GateResult fail(Cause cause, String detail) {
        return new GateResult(Verdict.FAIL, cause, detail);
    }

    public static GateResult notVerified(Cause cause, String detail) {
        return new GateResult(Verdict.NOT_VERIFIED, cause, detail);
    }

    /** 是否可放行——只有 {@link Verdict#PASS} 算通过。 */
    public boolean passed() {
        return verdict == Verdict.PASS;
    }
}
