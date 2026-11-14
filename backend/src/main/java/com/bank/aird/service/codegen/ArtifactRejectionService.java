package com.bank.aird.service.codegen;

import com.bank.aird.common.BusinessException;
import com.bank.aird.common.JsonUtil;
import com.bank.aird.dto.codegen.CodeGenArtifactsRejectedVO;
import com.bank.aird.entity.CodeGenTask;
import com.bank.aird.infra.ModelFilePathGate;
import com.bank.aird.repository.CodeGenTaskRepository;
import com.fasterxml.jackson.core.type.TypeReference;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

import java.util.List;

/**
 * 被闸门打回的文件明细：<b>只读回查</b>。
 *
 * <p>这个服务只做两件事：闸门阻断时把明细落库（写），以及事后把它读出来（读）。
 * 读写分成两个方法，读的那个是 {@code SUPPORTS}——它不该参与别人的事务边界，
 * 更不该因为有人在事务里顺手调了一下就被拖进回滚。</p>
 *
 * <p><b>为什么写在这里而不是复用异常对象</b>：异常对象随栈帧消失，而用户来看这条失败
 * 往往是几分钟以后、甚至第二天。明细只有落进 {@code code_gen_task} 才留得住。</p>
 */
@Service
public class ArtifactRejectionService {

    private final CodeGenTaskRepository codeGenTaskRepository;

    public ArtifactRejectionService(CodeGenTaskRepository codeGenTaskRepository) {
        this.codeGenTaskRepository = codeGenTaskRepository;
    }

    /**
     * 把被拒明细写到任务行上。
     *
     * <p>调用方负责 {@code save}（协调器在失败路径里已经有事务与保存点），这里只负责
     * 「字段怎么填」，不自己开事务——否则失败路径会出现「明细在、状态不在」的半截行。</p>
     *
     * <p><b>为什么 {@code totalFiles} 也存</b>：理由列表可能因为版本演进而变化，
     * 但「一共几个文件」是当时的客观事实。单独存一列，将来复盘时不用靠列表长度反推。</p>
     */
    public void record(CodeGenTask task, ArtifactGateBlockedException gate) {
        if (task == null || gate == null) {
            return;
        }
        List<ModelFilePathGate.Rejection> rejected = gate.rejected();
        task.setArtifactTotalFiles(gate.totalFiles());
        task.setArtifactRejectionsJson(JsonUtil.toJson(
                rejected == null ? List.of() : rejected.stream()
                        .map(r -> new CodeGenArtifactsRejectedVO.RejectedFileVO(r.rawPath(), r.reason()))
                        .toList()));
    }

    /**
     * 只读回查。
     *
     * <p><b>不改状态、不写审计、不动 {@code updatedAt}</b>——与 outbox 那个端点同一条规矩。
     * 查一次就是查一次；如果查询会留下痕迹，那「谁在什么时候查过」就会被查询本身污染。</p>
     *
     * <p>{@code SUPPORTS}：有事务就跟着走，没事务就不开。一个纯读不需要事务保证。</p>
     */
    @Transactional(propagation = Propagation.SUPPORTS, readOnly = true)
    public CodeGenArtifactsRejectedVO inspect(Long taskId) {
        CodeGenTask task = codeGenTaskRepository.findById(taskId)
                .orElseThrow(() -> BusinessException.notFound("代码生成任务不存在: " + taskId));

        String json = task.getArtifactRejectionsJson();
        if (json == null || json.isBlank()) {
            // 这一列是后加的：之前失败的任务确实没有明细。如实说「未记录」，
            // 而不是返回空列表让人以为「确认没有文件被拒」。
            return CodeGenArtifactsRejectedVO.notRecorded(task.getId(), task.getSkillRunId());
        }

        List<CodeGenArtifactsRejectedVO.RejectedFileVO> rejected = readOrNull(json);
        if (rejected == null) {
            // JSON 坏了也是「读不出明细」，不是「没有明细」。两者对用户的含义一样：
            // 这张表说不出当时被拒了什么，得回查留痕。
            return CodeGenArtifactsRejectedVO.notRecorded(task.getId(), task.getSkillRunId());
        }
        return new CodeGenArtifactsRejectedVO(task.getId(), true,
                task.getArtifactTotalFiles(), task.getSkillRunId(), rejected);
    }

    private List<CodeGenArtifactsRejectedVO.RejectedFileVO> readOrNull(String json) {
        return JsonUtil.fromJson(json, new TypeReference<>() {
        });
    }
}
