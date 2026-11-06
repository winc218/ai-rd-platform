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
     * <p>经 {@link StateMachineService#ensureCodeGenReviewing} 推进；幂等。</p>
     */
    public Requirement enterCodeGenStage(Requirement requirement, Long actorId, String actorName) {
        return stateMachine.ensureCodeGenReviewing(requirement, actorId, actorName);
    }
}
