package com.bank.aird.service.codegen;

import com.bank.aird.entity.Requirement;
import com.bank.aird.enums.CodeGenMode;
import com.bank.aird.service.StateMachineService;
import org.springframework.stereotype.Component;

/**
 * 代码生成双模式路由器（对齐 07 §3 / §3.3）。
 *
 * <p>{@link #resolve} 判定用户选择的模式并路由至模式A（{@link PlatformGenCoordinator}）或
 * 模式B（{@link LocalAgentGenCoordinator}）；{@link #enterCodeGenStage} 负责与
 * {@link StateMachineService} 的衔接（不新增 RequirementStatus 枚举值，子态由 {@code CodeGenTask.status} 承载）。</p>
 */
@Component
public class CodeGenModeResolver {

    /** 路由目标。 */
    public enum Route {
        /** 模式A：平台自动生成（进入自闭环）。 */
        PLATFORM_A,
        /** 模式B：本地 Agent 生成（不进自闭环）。 */
        LOCAL_B
    }

    private final StateMachineService stateMachine;

    public CodeGenModeResolver(StateMachineService stateMachine) {
        this.stateMachine = stateMachine;
    }

    /** 解析用户选择的模式（未选择时默认模式A）。 */
    public CodeGenMode resolve(CodeGenMode requested) {
        return requested == null ? CodeGenMode.PLATFORM : requested;
    }

    /** 模式 → 路由目标。 */
    public Route route(CodeGenMode mode) {
        return mode == CodeGenMode.LOCAL ? Route.LOCAL_B : Route.PLATFORM_A;
    }

    /** 是否进入自闭环（仅模式A）。 */
    public boolean entersAutoLoop(CodeGenMode mode) {
        return mode != CodeGenMode.LOCAL;
    }

    /**
     * 进入 ⑤ 代码生成+评审阶段（模式A/B 共用衔接入口）。
     *
     * <p>经 {@link StateMachineService#ensureCodeGenReviewing} 推进；同态重入幂等，
     * 非法来源抛 409（除非显式走 {@code forceStageGate} 强制通道）。</p>
     *
     * <p><b>为什么把 {@code forceStageGate} 一路透传到这里而不是在控制器里判断</b>：
     * 门禁与留痕必须挨着写。分开两处，将来任一处改动都会出现「放行了但没留痕」
     * 或「留了痕但没放行」的半截事实，而这种不一致事后查不出来。</p>
     *
     * @param forceStageGate 是否走显式强制通道（跳过前置状态门禁，留痕可查）
     */
    public StateMachineService.StageEntry enterCodeGenStage(Requirement requirement, Long actorId,
                                                            String actorName, boolean forceStageGate) {
        return stateMachine.ensureCodeGenReviewing(requirement, actorId, actorName, forceStageGate);
    }

    /**
     * 进入 ⑤，不强制（默认路径）。
     *
     * <p>保留这个重载是因为大多数调用方（以及模式B 的登记入口）并不需要强制通道，
     * 让它们每次多写一个 {@code false} 只会让代码在真正的强制点上看不出区别。</p>
     */
    public StateMachineService.StageEntry enterCodeGenStage(Requirement requirement, Long actorId,
                                                            String actorName) {
        return enterCodeGenStage(requirement, actorId, actorName, false);
    }
}
