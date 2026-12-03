package com.bank.aird.service.codegen;

import com.bank.aird.entity.CodeGenTask;
import com.bank.aird.entity.CodeGenVerifyRecord;
import com.bank.aird.enums.CodeGenMode;
import com.bank.aird.enums.CodeGenStatus;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * 交付依据选择器：<b>「这个需求在这个仓库，凭什么算交付了」只在这里定口径</b>。
 *
 * <h3>为什么需要它</h3>
 * <p>代码产物按人隔离（V52）之后，同一 (需求, 仓库) 可以有多份产物——A 和 B 各发起一次。
 * 而库里 8 处 {@code findByRequirementId} 都产生于「一个需求 + 一个仓库 = 一个任务」的年代，
 * 普遍写法是 {@code filter(repoId).max(id)} 取最新。单产物时它碰巧对；多产物时它会<b>静默取错人</b>：
 * 把别人正在跑的任务当成本次交付、把别人的提交 sha 挂进证据链、把别人的任务标成失败。
 * 这些错都不会报错、不会告警，只会让审计件和门禁结论变成假的。</p>
 *
 * <h3>为什么依据不是「任务状态」</h3>
 * <p>用户 2026-12-03 定的方向是<b>平台不推送代码</b>：只生成代码与补丁包，人下载到本地提交，
 * 再回平台核对。这条路径（路径C）的平台侧任务终态<b>是 {@code FAILED}</b>——失败的只是
 * 「平台代你 push」这一步，生成本身成功、产物已落库。所以拿任务状态判交付，
 * 路径C 的产物<b>永远判不就绪</b>；而「人已提交 + 平台核对通过」才是这条路上真正的交付证据。</p>
 *
 * <h3>判定顺序（从硬到软）</h3>
 * <ol>
 *   <li>{@link Basis#VERIFIED_COMMIT} — 人已提交，且平台核对通过了（放行依据）</li>
 *   <li>{@link Basis#MR_OPENED} — 平台已建 MR（路径A 保留时的依据，放行依据）</li>
 *   <li>{@link Basis#LOCAL_VERIFIED} — 模式B 回查通过（放行依据）</li>
 *   <li>{@link Basis#COMMIT_DECLARED} — 有提交 sha，但没有任何核对结论。<b>不作为放行依据</b>，
 *       只在证据取值时排在「完全没提交」之前</li>
 *   <li>{@link Basis#NONE} — 什么也没有</li>
 * </ol>
 *
 * <p><b>这个类是纯函数</b>：不注入仓储、不查库、不做事务。调用方一次取回候选任务与回查记录，
 * 交给它排序——这样门禁侧与证据侧用的是同一段代码，不会各写一份然后分叉。</p>
 */
public final class DeliveryBasisSelector {

    /** 交付依据。{@code rank} 越大越硬。 */
    public enum Basis {
        NONE(0, "未发起"),
        COMMIT_DECLARED(1, "已声明提交，未核对"),
        LOCAL_VERIFIED(2, "回查通过"),
        MR_OPENED(3, "已建 MR"),
        VERIFIED_COMMIT(4, "已核对提交");

        private final int rank;
        private final String label;

        Basis(int rank, String label) {
            this.rank = rank;
            this.label = label;
        }

        public int rank() {
            return rank;
        }

        /** 兜底文案（没有具体 sha/iid 时用）。带细节的文案见 {@link Pick#label()}。 */
        public String label() {
            return label;
        }

        /** 能否作为「已交付」的放行依据。 */
        public boolean releasable() {
            return rank >= LOCAL_VERIFIED.rank;
        }
    }

    /**
     * 一次选择的结果。
     *
     * @param task  被选中的任务（{@link Basis#NONE} 时为 {@code null}）
     * @param record 该任务最新一条回查记录（没有则 {@code null}）
     * @param basis 依据
     * @param alternativeCount 该仓库该需求的产物<b>总份数</b>（含被选中的这份）。
     *        &gt;1 表示有多人/多次产物并存——调用方应把它如实呈现，而不是假装只有一份
     */
    public record Pick(CodeGenTask task, CodeGenVerifyRecord record, Basis basis, int alternativeCount) {

        /** 给界面看的一句话依据（带 sha / MR 号），不编不省。 */
        public String label() {
            if (task == null) {
                return Basis.NONE.label();
            }
            return switch (basis) {
                case VERIFIED_COMMIT -> "已核对提交 " + shortSha(task.getCommitSha());
                case MR_OPENED -> "已建 MR !" + task.getMrIid();
                case LOCAL_VERIFIED -> "回查通过";
                case COMMIT_DECLARED -> "已声明提交 " + shortSha(task.getCommitSha()) + "，未核对";
                case NONE -> Basis.NONE.label();
            };
        }

        private static String shortSha(String sha) {
            if (sha == null || sha.isBlank()) {
                return "-";
            }
            String s = sha.trim();
            return s.length() <= 8 ? s : s.substring(0, 8);
        }
    }

    private DeliveryBasisSelector() {
    }

    /**
     * 把一批回查记录压成「每个任务最新一条」。
     *
     * <p>入参必须已按 {@code verifyTime} 倒序（仓储方法 {@code ...OrderByVerifyTimeDesc} 保证），
     * 这里只保留每任务第一次出现的那条——同一任务可能回查过很多次，只有最后一次算数。</p>
     */
    public static Map<Long, CodeGenVerifyRecord> latestByTask(List<CodeGenVerifyRecord> records) {
        Map<Long, CodeGenVerifyRecord> latest = new LinkedHashMap<>();
        if (records == null) {
            return latest;
        }
        for (CodeGenVerifyRecord r : records) {
            if (r != null && r.getCodeGenTaskId() != null) {
                latest.putIfAbsent(r.getCodeGenTaskId(), r);
            }
        }
        return latest;
    }

    /**
     * 在候选任务里选出「最强的那个交付依据」。
     *
     * <p>同档取 id 最大（近似最新）；不同档按 {@link Basis#rank()} 优先——
     * <b>这是与「一律取最新」的唯一区别，也是本类存在的全部理由</b>：
     * 一份昨天核对通过的提交，比一份今天刚发起、还什么都没提交的任务更能代表「这个仓库已交付」。</p>
     *
     * @param candidates       该需求该仓库的全部任务（不限归属人——门禁与证据都是需求级的）
     * @param latestRecordOf   任务 id → 该任务最新回查记录
     */
    public static Pick select(List<CodeGenTask> candidates,
                              Map<Long, CodeGenVerifyRecord> latestRecordOf) {
        if (candidates == null || candidates.isEmpty()) {
            return new Pick(null, null, Basis.NONE, 0);
        }
        CodeGenTask best = null;
        Basis bestBasis = null;
        CodeGenVerifyRecord bestRecord = null;
        for (CodeGenTask task : candidates) {
            if (task == null) {
                continue;
            }
            CodeGenVerifyRecord record = latestRecordOf == null || task.getId() == null
                    ? null : latestRecordOf.get(task.getId());
            Basis basis = basisOf(task, record);
            if (best == null
                    || basis.rank() > bestBasis.rank()
                    || (basis.rank() == bestBasis.rank() && idOf(task) > idOf(best))) {
                best = task;
                bestBasis = basis;
                bestRecord = record;
            }
        }
        return new Pick(best, bestRecord, bestBasis, candidates.size());
    }

    /**
     * 单条任务的交付依据。
     *
     * <p><b>「已核对提交」不要求 {@code record.headCommit == task.commitSha}</b>：
     * {@code commitSha} 就是交给回查的那个 sha，{@code passed} 是回查对它的结论；
     * 分支在核对之后继续前进是正常交付过程（开发接着往同一分支 push），
     * 要求两者相等会把「核对过、之后又提交了」误判成「没核对」。</p>
     */
    public static Basis basisOf(CodeGenTask task, CodeGenVerifyRecord latestRecord) {
        if (task == null) {
            return Basis.NONE;
        }
        // 1. 已核对提交：有 sha，且最近一次回查对它是「通过」的。
        //    passed 本身已含 branchExists + commitExists + 有差异 + 身份一致 + 内容对账通过
        //    （LocalAgentGenCoordinator#verifyInternal），是这条路上最硬的一档。
        boolean hasCommit = task.getCommitSha() != null && !task.getCommitSha().isBlank();
        if (hasCommit && latestRecord != null
                && Boolean.TRUE.equals(latestRecord.getPassed())
                && Boolean.TRUE.equals(latestRecord.getCommitExists())) {
            return Basis.VERIFIED_COMMIT;
        }
        // 2. 平台已建 MR（路径A）。排在这里的理由：路径A 保留时它仍是有效交付证据，
        //    但它比「已核对提交」软——MR 建了不代表里面有对得上的内容。
        if (task.getMrIid() != null && !task.getMrIid().isBlank()
                && task.getStatus() != null
                && MR_OPENED_STATUSES.contains(task.getStatus())) {
            return Basis.MR_OPENED;
        }
        // 3. 模式B 回查通过。历史行可能没有回查记录（记录表后加的），只能靠状态。
        if (task.getMode() == CodeGenMode.LOCAL && task.getStatus() == CodeGenStatus.VERIFIED) {
            return Basis.LOCAL_VERIFIED;
        }
        // 4. 有 sha 但没结论。不许当作放行依据——「人说提交了」和「平台查过」是两件事。
        if (hasCommit) {
            return Basis.COMMIT_DECLARED;
        }
        return Basis.NONE;
    }

    /**
     * 模式A 的「已建 MR」判定沿用原白名单。
     *
     * <p>{@code CLAIMED} 在里面是历史原因（原 {@code isReady} 就含它）；
     * {@code WAIT_APPROVE} 表示 MR 已在等人认领，同样算已建。改动这段要同步改门禁文案，
     * 否则界面上说「就绪」而说明里只写 MR_CREATED/REVIEWING，两句话互相矛盾。</p>
     */
    private static final java.util.Set<CodeGenStatus> MR_OPENED_STATUSES = java.util.Set.of(
            CodeGenStatus.MR_CREATED, CodeGenStatus.REVIEWING,
            CodeGenStatus.WAIT_APPROVE, CodeGenStatus.CLAIMED);

    private static long idOf(CodeGenTask task) {
        return task.getId() == null ? Long.MIN_VALUE : task.getId();
    }
}
