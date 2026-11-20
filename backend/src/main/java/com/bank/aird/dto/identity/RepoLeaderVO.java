package com.bank.aird.dto.identity;

import com.bank.aird.entity.RepoLeader;
import com.bank.aird.enums.LeaderGitState;

import java.math.BigDecimal;
import java.time.Instant;

/**
 * 仓库级牵头人视图（对齐 07 §21.2 接口 49）。
 *
 * <p><b>v1.2 追加 {@link LeaderGitIdentity}（末位字段 {@code git}）</b>：界面要回答
 * 「这个牵头人的 Git 身份维护了没有」，就必须由后端把结论算好一起返回。
 * 之前 {@code RepoDetail} 用 {@code ok={true}} 硬编码了一个绿色 ✓，而本 VO 当时
 * 根本没有 gitName/gitEmail/gitEmailVerified 任何字段——那个 ✓ 是凭空结论。
 * 现在补上事实与结论：<b>状态判定在 {@code LeaderGitIdentityResolver}，前端只展示</b>。</p>
 *
 * <p>{@code stateLabel}/{@code hint} 一并返回，是为了不让前端再抄一份中文文案
 * （本仓已多次因「同一件事两份文案」返工）。</p>
 */
public record RepoLeaderVO(
        Long id,
        Long repoId,
        Long requirementId,
        Long userStoryId,
        Long leaderId,
        String leaderName,
        String source,
        String sourceLabel,
        boolean manualOverride,
        BigDecimal matchScore,
        Long createdBy,
        Instant createdAt,
        Instant updatedAt,
        // 牵头人 Git 身份维护状态（后端判定结论；永不为 null）。见下方嵌套 record。
        LeaderGitIdentity git) {

    /**
     * 组装 VO。
     *
     * @param l          牵头人记录
     * @param leaderName 牵头人姓名（用户不存在时为 null）
     * @param git        Git 身份维护状态（由 {@code LeaderGitIdentityResolver} 判定，不可为 null）
     * @return 视图对象
     */
    public static RepoLeaderVO of(RepoLeader l, String leaderName, LeaderGitIdentity git) {
        return new RepoLeaderVO(l.getId(), l.getRepoId(), l.getRequirementId(), l.getUserStoryId(),
                l.getLeaderId(), leaderName, l.getSource() == null ? null : l.getSource().name(),
                l.getSource() == null ? null : l.getSource().getLabel(),
                Boolean.TRUE.equals(l.getManualOverride()), l.getMatchScore(), l.getCreatedBy(),
                l.getCreatedAt(), l.getUpdatedAt(),
                git == null ? LeaderGitIdentity.unknown() : git);
    }

    /**
     * 牵头人 Git 身份维护状态（事实 + 结论）。
     *
     * <p>字段分三层，别混着读：</p>
     * <ul>
     *   <li><b>事实</b>：{@code gitName}/{@code gitEmail}/{@code emailVerified}/{@code domainAllowed}；</li>
     *   <li><b>结论</b>：{@code maintained}（字段齐备）与 {@code state}（能否用于代码生成）；</li>
     *   <li><b>文案</b>：{@code stateLabel}/{@code hint}（唯一来源，前端不另写）。</li>
     * </ul>
     *
     * <p><b>{@code maintained=true} 不等于 {@code state=OK}</b>：填了邮箱但域不在白名单或
     * 未标记已验证时，字段是齐的（maintained）却仍不能用于代码生成（state≠OK）。</p>
     *
     * @param maintained    gitName 与 gitEmail 是否都已填写
     * @param gitName       Git 提交人姓名（原始值，可空）
     * @param gitEmail      Git 提交人邮箱（原始值，可空）
     * @param emailVerified 是否标记为已验证（{@code gitEmailVerified}）
     * @param domainAllowed 邮箱域是否在行内白名单
     * @param state         判定状态（非 null）
     * @param stateLabel    状态中文标签（非空，来自 {@link LeaderGitState#getLabel()}）
     * @param hint          下一步该做什么（非空，来自 {@link LeaderGitState#hint(String)}）
     */
    public record LeaderGitIdentity(
            boolean maintained,
            String gitName,
            String gitEmail,
            boolean emailVerified,
            boolean domainAllowed,
            LeaderGitState state,
            String stateLabel,
            String hint) {

        /**
         * 「后端没给出结论」时的兜底（不编造任何结论）。
         *
         * <p>用 {@link LeaderGitState#NOT_MAINTAINED} 而不是 {@link LeaderGitState#OK}：
         * 兜底必须偏保守——不知道就说不能用，绝不能默认「能用」。</p>
         *
         * @return 保守兜底视图
         */
        public static LeaderGitIdentity unknown() {
            LeaderGitState state = LeaderGitState.NOT_MAINTAINED;
            return new LeaderGitIdentity(false, null, null, false, false, state, state.getLabel(),
                    "未能判定该牵头人的 Git 身份状态，代码生成前请到「用户管理」核对 Git 身份。");
        }
    }
}
