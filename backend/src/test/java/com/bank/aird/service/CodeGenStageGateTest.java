package com.bank.aird.service;

import com.bank.aird.common.BusinessException;
import com.bank.aird.common.IdGenerator;
import com.bank.aird.entity.Requirement;
import com.bank.aird.enums.RequirementStatus;
import com.bank.aird.repository.RequirementRepository;
import com.bank.aird.service.claim.ClaimGate;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

import java.time.Instant;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;

/**
 * ⑤ 代码生成前置状态门禁。
 *
 * <p><b>为什么需要门禁</b>：改造前 {@code ensureCodeGenReviewing} 只在需求处于「特性故事已确认」时
 * 推进，<b>其他状态直接 {@code return requirement}，不报错也不留痕</b>。于是
 * {@code POST /api/v1/code-gen/tasks} 可以在需求仍停在「特性故事待确认」（④ 卡点没确认）时
 * 直接跑完真实代码生成并推进状态——人工确认被绕过，实测一次就烧掉 429,602 token。
 * 那是「什么都没做也算成功」的返回，是本组用例要钉死的对象。</p>
 *
 * <p><b>判据必须来自 {@code canTransition}</b>：{@code COMPLETED → CODE_GEN_REVIEWING} 是 ⑫⑬ 打回
 * 的唯一出边，手写「允许的四个状态」清单一旦漏一条就把功能挡死。这里刻意不读源码里的常量，
 * 只用四个真实来源状态跑一遍——将来状态机加边，用例会跟着要求门禁一起放开。</p>
 */
@ExtendWith(MockitoExtension.class)
class CodeGenStageGateTest {

    @Mock
    private RequirementRepository requirementRepository;
    @Mock
    private AuditLogService auditLogService;
    @Mock
    private ClaimGate claimGate;

    private StateMachineService stateMachine() {
        return new StateMachineService(requirementRepository, auditLogService, claimGate);
    }

    private Requirement requirement(RequirementStatus status) {
        Requirement r = new Requirement();
        r.setId(new IdGenerator().nextId());
        r.setCode("REQ-GATE-" + r.getId());
        r.setTitle("门禁用例需求");
        r.setStatus(status);
        r.setCreatedAt(Instant.now());
        r.setUpdatedAt(Instant.now());
        return r;
    }

    /**
     * 正常来源：④ 确认后自动进入 ⑤。这条与改造前行为一致，改造不许把它弄坏。
     */
    @Test
    @DisplayName("特性故事已确认：正常推进到代码生成评审中")
    void 特性故事已确认时正常推进() {
        Requirement r = requirement(RequirementStatus.FEATURE_STORY_CONFIRMED);

        StateMachineService.StageEntry entry =
                stateMachine().ensureCodeGenReviewing(r, 1L, "张三", false);

        assertEquals(RequirementStatus.CODE_GEN_REVIEWING, entry.requirement().getStatus());
        assertFalse(entry.bypassed(), "正常推进不是强制跳过");
        assertEquals(RequirementStatus.FEATURE_STORY_CONFIRMED, entry.from());
        verify(requirementRepository).save(r);
        verify(auditLogService).log(eq(r.getId()), eq(1L), eq("张三"), eq("AUTO_ADVANCE"),
                eq("FEATURE_STORY_CONFIRMED"), eq("CODE_GEN_REVIEWING"), any());
    }

    /**
     * 三个打回来源都必须能进 ⑤。
     *
     * <p>{@code BLOCKED}（⑤⑥⑦ 重试超限后人工放行）、{@code REPORT_PENDING_CONFIRM}（⑧ 打回
     * RETEST_ALL）、{@code COMPLETED}（⑫⑬ 打回）三者都是 {@code canTransition} 里真实存在的边。
     * 少支持一条，对应的打回功能就整条断掉。</p>
     */
    @Test
    @DisplayName("打回来源 BLOCKED / REPORT_PENDING_CONFIRM / COMPLETED：都能进 ⑤")
    void 三个打回来源都能进入代码生成() {
        List<RequirementStatus> sources = List.of(
                RequirementStatus.BLOCKED,
                RequirementStatus.REPORT_PENDING_CONFIRM,
                RequirementStatus.COMPLETED);

        for (RequirementStatus from : sources) {
            Requirement r = requirement(from);
            StateMachineService.StageEntry entry =
                    stateMachine().ensureCodeGenReviewing(r, 1L, "张三", false);

            assertEquals(RequirementStatus.CODE_GEN_REVIEWING, entry.requirement().getStatus(),
                    from + " 是 canTransition 认可的来源，必须能进 ⑤");
            assertFalse(entry.bypassed(), from + " 是合法来源，不该走强制通道");
            assertEquals(from, entry.from());
        }
    }

    /**
     * ④ 没确认就想跑 ⑤：必须 409，且错误消息要能自解释。
     *
     * <p>只说「非法状态」不够——用户看到那句话还是不知道该怎么办。消息必须一次说清
     * 当前卡在哪、允许从哪几个来源进来、以及确需跳过时走哪个显式开关。</p>
     */
    @Test
    @DisplayName("需规待评审：409，消息含当前状态、允许来源与显式通道")
    void 不可进来源抛409且消息自解释() {
        Requirement r = requirement(RequirementStatus.SPEC_PENDING_REVIEW);

        BusinessException ex = assertThrows(BusinessException.class,
                () -> stateMachine().ensureCodeGenReviewing(r, 1L, "张三", false));

        assertEquals(409, ex.getCode());
        String msg = ex.getMessage();
        assertTrue(msg.contains("需规待评审"), "要说清当前状态，实际：" + msg);
        assertTrue(msg.contains("SPEC_PENDING_REVIEW"), "带枚举名便于查代码，实际：" + msg);
        assertTrue(msg.contains("特性故事已确认"), "要列出合法来源，实际：" + msg);
        assertTrue(msg.contains("已阻断"), "要列出合法来源，实际：" + msg);
        assertTrue(msg.contains("测试报告待确认"), "要列出合法来源，实际：" + msg);
        assertTrue(msg.contains("已完成"), "要列出合法来源，实际：" + msg);
        assertTrue(msg.contains("forceStageGate"), "要指出显式通道，实际：" + msg);
        // 强制通道只跳过「状态」这一道卡点，不代替 ④ 的故事确认——消息必须当场说清，
        // 否则用户按提示传了 forceStageGate=true，又在第二道闸门撞上 409，只会以为开关坏了。
        assertTrue(msg.contains("不代替") && msg.contains("故事确认"),
                "要说明强制通道跳不过 ④ 的故事确认，实际：" + msg);

        // 抛之前不许改状态、不许落库
        assertEquals(RequirementStatus.SPEC_PENDING_REVIEW, r.getStatus());
        verify(requirementRepository, never()).save(any());
        verifyNoInteractions(auditLogService);
    }

    /**
     * 幂等重入：已经处于 ⑤ 时重复发起（例如用户连点两次）不该被门禁挡掉。
     *
     * <p><b>为什么这条容易写错</b>：{@code STATE_TRANSITIONS} 里 {@code CODE_GEN_REVIEWING}
     * 的出边集合不含它自己，所以 {@code canTransition(CODE_GEN_REVIEWING, CODE_GEN_REVIEWING)}
     * 是 {@code false}。判断若写成 {@code if (!canTransition(current, target)) throw}，
     * 合法的重入会被当成非法穿越挡死。必须先单独放行同态。</p>
     */
    @Test
    @DisplayName("已在代码生成评审中：幂等重入不受影响")
    void 幂等重入不受影响() {
        Requirement r = requirement(RequirementStatus.CODE_GEN_REVIEWING);

        StateMachineService.StageEntry entry =
                stateMachine().ensureCodeGenReviewing(r, 1L, "张三", false);

        assertEquals(RequirementStatus.CODE_GEN_REVIEWING, entry.requirement().getStatus());
        assertFalse(entry.advanced(), "同态重入不算推进");
        assertFalse(entry.bypassed());
        verify(requirementRepository, never()).save(any());
        verifyNoInteractions(auditLogService);
    }

    /**
     * 显式强制通道：传 {@code forceStageGate=true} 才放行，且必须留下可查痕迹。
     *
     * <p><b>为什么强制通道也要有痕迹</b>：跳过 ④ 人工确认是有代价的（模型真跑一次就是钱，
     * 而且产物直接进仓库）。事后必须能回答「这次是谁、从哪个状态跳过的」。
     * 只记一行日志不够——日志会被轮转，任务行才是页面能查到的。</p>
     */
    @Test
    @DisplayName("显式强制：跳过门禁并留痕，from 如实记录")
    void 显式强制可跳过门禁并留痕() {
        Requirement r = requirement(RequirementStatus.SPEC_PENDING_REVIEW);

        StateMachineService.StageEntry entry =
                stateMachine().ensureCodeGenReviewing(r, 7L, "李四", true);

        assertEquals(RequirementStatus.CODE_GEN_REVIEWING, entry.requirement().getStatus());
        assertTrue(entry.bypassed(), "强制通道必须如实标记 bypassed");
        assertEquals(RequirementStatus.SPEC_PENDING_REVIEW, entry.from(),
                "必须记下从哪个状态跳过来的，否则事后无法复盘");

        ArgumentCaptor<Object> detail = ArgumentCaptor.forClass(Object.class);
        verify(auditLogService).log(eq(r.getId()), eq(7L), eq("李四"),
                eq("CODEGEN_STAGE_GATE_BYPASSED"), eq("SPEC_PENDING_REVIEW"),
                eq("CODE_GEN_REVIEWING"), detail.capture());
        verify(requirementRepository).save(r);
    }

    /**
     * 强制通道不能把「本来合法」的推进也标成跳过。
     *
     * <p>否则页面上会大面积出现「本次跳过了 ④ 确认」的假提示，真跳过的那次反而淹没在里面。</p>
     */
    @Test
    @DisplayName("强制开关对合法来源不产生假痕迹")
    void 强制开关对合法来源不产生假痕迹() {
        Requirement r = requirement(RequirementStatus.FEATURE_STORY_CONFIRMED);

        StateMachineService.StageEntry entry =
                stateMachine().ensureCodeGenReviewing(r, 1L, "张三", true);

        assertFalse(entry.bypassed(), "合法来源即使开了开关也不算跳过");
        verify(auditLogService).log(anyLong(), anyLong(), anyString(), eq("AUTO_ADVANCE"),
                anyString(), anyString(), any());
        verify(auditLogService, never()).log(anyLong(), anyLong(), anyString(),
                eq("CODEGEN_STAGE_GATE_BYPASSED"), anyString(), anyString(), any());
    }
}
