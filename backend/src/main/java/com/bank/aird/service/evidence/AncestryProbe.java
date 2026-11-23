package com.bank.aird.service.evidence;

import com.bank.aird.entity.TestReportIngest;
import com.bank.aird.enums.AncestryState;
import com.bank.aird.enums.MergedStageEnum;
import com.bank.aird.service.GitLabSyncService;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;

import java.util.Locale;

/**
 * 祖先关系探测（E4 的唯一事实来源，V41）。
 *
 * <h3>它回答的问题</h3>
 * <p>「报告所在的那个提交，是不是在被验代码提交<b>之后</b>？」</p>
 * <p>E3 只证明了「这份字节存在于某个提交的树里」。要说「报告产生于代码之后」，
 * 还需要一次<b>方向</b>判断——而方向只有平台的 commit compare 能回答。</p>
 *
 * <h3>三条不许走捷径的地方</h3>
 * <ol>
 *   <li><b>不许用 compare 的差异文件数判方向</b>：compare 算的是「两点之间有哪些不同」，
 *       与方向无关——报告提交比代码提交<b>早</b>时，照样返回一堆 diff。用差异非空判「报告在后」，
 *       会在方向完全相反的情况下给出 E4，而且界面上还带着一堆"证据"（文件列表），比没有证据更糟。</li>
 *   <li><b>「平台没有这项能力」≠「这次没查到」</b>：GitLab 的 compare 响应里根本没有
 *       status/ancestry，那是 {@link AncestryState#UNSUPPORTED}；上游 5xx 才是
 *       {@link AncestryState#UNKNOWN}。混成一句「未判定」，用户会反复重试一个永远不会成功的动作。</li>
 *   <li><b>未知就不许说方向</b>：{@link AncestryState#UNKNOWN} 的说明里不得出现「在先/在后」
 *       这类方向词——不知道方向还说方向，就是把猜测写成了结论。</li>
 * </ol>
 *
 * <h3>为什么在接收报告时算、而不是查等级时现算</h3>
 * <p>设计 §5.3 定死了「只读端点零外部调用」：查询接口刷新一次就打一次 GitHub，限流之后
 * 整个需求详情页会挂，而报错看起来像「等级算不出来」。所以探测与 E3 的树对账共用
 * <b>接收报告那一次</b>外部调用预算，结果落库（{@code ancestry_state} / {@code ancestry_note}）。</p>
 *
 * <p><b>失败不影响接收结论</b>：探测拿不到就写「未知」，{@code receiptState} / {@code ownership}
 * / {@code note} 一个都不动——与 E3 同一条纪律。</p>
 */
@Component
public class AncestryProbe {

    private static final Logger log = LoggerFactory.getLogger(AncestryProbe.class);

    /** 说明列宽（与 V41 的 {@code ancestry_note varchar(500)} 对齐）。 */
    static final int NOTE_MAX = 500;

    /**
     * 探测结论。
     *
     * @param state 祖先关系（永不为 null）
     * @param note  人话说明（{@code ancestry_note}）
     */
    public record Result(AncestryState state, String note) {
    }

    private final GitLabSyncService gitLabSyncService;

    public AncestryProbe(GitLabSyncService gitLabSyncService) {
        this.gitLabSyncService = gitLabSyncService;
    }

    /**
     * 探测一次（纯读取，不写库）。
     *
     * @param repoId       仓库（可空 → 未知）
     * @param codeCommit   被验代码提交
     * @param reportCommit 报告所在提交（来自 E3 的树对账；为空说明 E3 没成立）
     * @param actorUserId  操作人（解析其个人读凭据）
     * @return 结论（永不为 null）
     */
    public Result probe(Long repoId, String codeCommit, String reportCommit, Long actorUserId) {
        if (reportCommit == null || reportCommit.isBlank()) {
            return new Result(AncestryState.UNKNOWN,
                    "未取得报告所在提交（E3 树对账未通过），本次不做先后判断");
        }
        if (codeCommit != null && sameCommit(codeCommit, reportCommit)) {
            // 同一提交没有「先后」可言。先判这一步再调上游：省一次调用，也避免把
            // identical 当成"报告在后"的模糊地带。
            return new Result(AncestryState.SAME_COMMIT,
                    "报告所在提交与代码提交是同一个（" + shortSha(codeCommit) + "），同一提交谈不上先后");
        }
        AncestryState state = gitLabSyncService.ancestry(repoId, codeCommit, reportCommit, actorUserId);
        AncestryState safe = state == null ? AncestryState.UNKNOWN : state;
        return new Result(safe, noteOf(safe, codeCommit, reportCommit));
    }

    /**
     * 探测并写入报告行（调用方随后统一保存）。
     *
     * <p>「写哪两列、写成什么」由本类独占，避免调用方各自拼说明——那会让同一句解释出现两个版本。</p>
     *
     * @param row          待落库的报告行
     * @param repoId       仓库
     * @param codeCommit   被验代码提交
     * @param reportCommit 报告所在提交
     * @param actorUserId  操作人
     */
    public void applyTo(TestReportIngest row, Long repoId, String codeCommit, String reportCommit,
                        Long actorUserId) {
        if (row == null) {
            return;
        }
        Result result;
        try {
            result = probe(repoId, codeCommit, reportCommit, actorUserId);
        } catch (RuntimeException e) {
            // probe 内部已兜底；这里再兜一层，保证「一次异常」不会把接收流程带下水
            log.warn("祖先关系探测异常（requirementId={}, stage={}）：{}",
                    row.getRequirementId(), row.getStage(), e.getMessage());
            result = new Result(AncestryState.UNKNOWN, "未能判定提交先后关系（原因：" + e.getMessage()
                    + "），方向未知");
        }
        row.setAncestryState(result.state());
        row.setAncestryNote(limit(result.note(), NOTE_MAX));
    }

    /** 阶段是否有报告通道（只有 ⑥⑦ 会做 E3/E4；其它阶段连报告都没有）。 */
    static boolean stageHasReportChannel(MergedStageEnum stage) {
        return stage == MergedStageEnum.UNIT_TEST_VERIFY || stage == MergedStageEnum.API_CASE_TEST;
    }

    // ---------- 内部 ----------

    /** 每种状态的说明。<b>UNKNOWN 一栏不得出现方向词</b>。 */
    private static String noteOf(AncestryState state, String codeCommit, String reportCommit) {
        String c = shortSha(codeCommit);
        String r = shortSha(reportCommit);
        return switch (state) {
            case DESCENDANT -> "报告所在提交 " + r + " 是代码提交 " + c
                    + " 的后代（上游 compare status=ahead）";
            case NOT_DESCENDANT -> "报告所在提交 " + r + " 不是代码提交 " + c
                    + " 的后代（上游 compare status=behind/diverged），先后关系不成立";
            case SAME_COMMIT -> "报告所在提交与代码提交是同一个（" + c + "），同一提交谈不上先后";
            case UNSUPPORTED -> "该托管平台未提供提交祖先关系查询（compare 只返回差异与提交列表），"
                    + "平台无法证明 " + r + " 与 " + c + " 的先后";
            // 方向未知就只说「未知」：这里多写一个字，都会被读成平台对先后表过态
            case UNKNOWN -> "未能判定提交先后关系（未取得可判定的状态），方向未知";
        };
    }

    /** 短 sha 比对：允许前缀（≥7 位）与大小写差异。 */
    private static boolean sameCommit(String a, String b) {
        if (a == null || b == null) {
            return false;
        }
        String x = a.trim().toLowerCase(Locale.ROOT);
        String y = b.trim().toLowerCase(Locale.ROOT);
        if (x.isEmpty() || y.isEmpty()) {
            return false;
        }
        int n = Math.min(Math.min(x.length(), y.length()), 40);
        if (n < 7) {
            return x.equals(y);
        }
        return x.regionMatches(0, y, 0, n);
    }

    private static String shortSha(String sha) {
        if (sha == null || sha.isBlank()) {
            return "空";
        }
        String s = sha.trim().toLowerCase(Locale.ROOT);
        return s.length() <= 7 ? s : s.substring(0, 7);
    }

    private static String limit(String s, int max) {
        if (s == null) {
            return null;
        }
        return s.length() <= max ? s : s.substring(0, max);
    }
}
