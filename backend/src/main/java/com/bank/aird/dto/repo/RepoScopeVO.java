package com.bank.aird.dto.repo;

import java.time.Instant;

/**
 * ④ 门禁状态只读视图（前端「仓库与交付设定 / ④ 面板 / ⑤ 模式 / 页头摘要」的统一真源）。
 *
 * <p><b>字段口径</b>：</p>
 * <ul>
 *   <li>{@code linkCount}：本需求 {@code req_repo_link} 行数（决定前端是否阻断：0 = 未关联仓库）；</li>
 *   <li>{@code manuallyConfirmed}：是否已人工确认（MANUAL/humanOverridden，或已执行「确认交付设定」留痕）；</li>
 *   <li>{@code confirmed}：后端门禁判据 {@code linkCount > 0 && manuallyConfirmed}，与
 *       {@code RepoScopeResolver.assertRepoScopeConfirmed} 完全同源。</li>
 *   <li>{@code confirmedAt}/{@code confirmedByName}：该需求最近一条 {@code REPO_LINK_CONFIRM}
 *       审计的 {@code created_at}/{@code actor_name}（v1.1 B1「已自动确认」展示用）。
 *       <b>必须来自真实审计</b>，无记录 → 两字段 null（前端整段不显示，不用前端时间兜底）。</li>
 * </ul>
 *
 * <p>本 VO 只读，不新增判定逻辑；前端不再用 localStorage 的 {@code confirmed} 当阻断条件。</p>
 */
public record RepoScopeVO(Long requirementId, long linkCount, boolean manuallyConfirmed, boolean confirmed,
                          Instant confirmedAt, String confirmedByName) {
}
