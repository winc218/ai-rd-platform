package com.bank.aird.service;

import com.bank.aird.common.BusinessException;
import com.bank.aird.common.IdGenerator;
import com.bank.aird.entity.AcceptanceCriteria;
import com.bank.aird.entity.UserStory;
import com.bank.aird.enums.AcStatus;
import com.bank.aird.repository.AcceptanceCriteriaRepository;
import com.bank.aird.repository.UserStoryRepository;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.Instant;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * AC 服务：结构化生成 / 计划会澄清确认（两态）/ 演示会验收确认（独立记录，不改澄清态）。
 */
@Service
public class AcService {

    private final AcceptanceCriteriaRepository acRepository;
    private final UserStoryRepository userStoryRepository;
    private final UserService userService;
    private final IdGenerator idGenerator;

    public AcService(AcceptanceCriteriaRepository acRepository,
                     UserStoryRepository userStoryRepository,
                     UserService userService, IdGenerator idGenerator) {
        this.acRepository = acRepository;
        this.userStoryRepository = userStoryRepository;
        this.userService = userService;
        this.idGenerator = idGenerator;
    }

    /** AI 生成结构化 AC（随用户故事生成）。 */
    @Transactional
    public void generateForStory(UserStory story, List<String> contents) {
        int seq = 1;
        for (String content : contents) {
            AcceptanceCriteria ac = new AcceptanceCriteria();
            ac.setId(idGenerator.nextId());
            ac.setUserStoryId(story.getId());
            ac.setCode("AC-" + story.getCode() + "-" + String.format("%02d", seq++));
            ac.setContent(content);
            ac.setStatus(AcStatus.NOT_CLARIFIED);
            ac.setCreatedAt(Instant.now());
            ac.setUpdatedAt(Instant.now());
            acRepository.save(ac);
        }
        // 同步概览摘要
        story.setAcceptanceCriteria(String.join("；", contents));
        userStoryRepository.save(story);
    }

    public List<AcceptanceCriteria> listByStory(Long storyId) {
        return acRepository.findByUserStoryIdOrderByCodeAsc(storyId);
    }

    /** 澄清确认（计划会，需求详情内）：两态切换。 */
    @Transactional
    public AcceptanceCriteria clarify(Long acId, boolean clarified, Long operatorId) {
        AcceptanceCriteria ac = getOrThrow(acId);
        ac.setStatus(clarified ? AcStatus.CLARIFIED : AcStatus.NOT_CLARIFIED);
        ac.setClarifiedBy(clarified ? operatorId : null);
        ac.setClarifiedAt(clarified ? Instant.now() : null);
        ac.setUpdatedAt(Instant.now());
        return acRepository.save(ac);
    }

    /** 编辑 AC 内容（计划会澄清修改）。 */
    @Transactional
    public AcceptanceCriteria updateContent(Long acId, String content) {
        AcceptanceCriteria ac = getOrThrow(acId);
        ac.setContent(content);
        ac.setUpdatedAt(Instant.now());
        return acRepository.save(ac);
    }

    /**
     * 验收确认（演示会，迭代故事清单内）：独立记录 acceptedBy/acceptedAt，
     * 不改变澄清状态。前提：故事下所有 AC 均已澄清（未全澄清时前端置灰，后端校验）。
     */
    @Transactional
    public AcceptanceCriteria accept(Long acId, Long operatorId) {
        AcceptanceCriteria ac = getOrThrow(acId);
        long total = acRepository.countByUserStoryId(ac.getUserStoryId());
        long clarified = acRepository.countByUserStoryIdAndStatus(ac.getUserStoryId(), AcStatus.CLARIFIED);
        if (total == 0 || clarified < total) {
            throw BusinessException.conflict("该故事下尚有 AC 未完成澄清确认，不可验收");
        }
        ac.setAcceptedBy(operatorId);
        ac.setAcceptedAt(Instant.now());
        ac.setUpdatedAt(Instant.now());
        return acRepository.save(ac);
    }

    /** 取消验收确认（误操作回退，仍不改澄清态）。 */
    @Transactional
    public AcceptanceCriteria unaccept(Long acId) {
        AcceptanceCriteria ac = getOrThrow(acId);
        ac.setAcceptedBy(null);
        ac.setAcceptedAt(null);
        ac.setUpdatedAt(Instant.now());
        return acRepository.save(ac);
    }

    public AcceptanceCriteria getOrThrow(Long id) {
        return acRepository.findById(id)
                .orElseThrow(() -> BusinessException.notFound("AC 不存在: " + id));
    }

    public Map<String, Object> toVO(AcceptanceCriteria ac) {
        Map<String, Object> vo = new LinkedHashMap<>();
        vo.put("id", ac.getId());
        vo.put("userStoryId", ac.getUserStoryId());
        vo.put("code", ac.getCode());
        vo.put("content", ac.getContent());
        vo.put("status", ac.getStatus());
        vo.put("statusLabel", ac.getStatus().getLabel());
        vo.put("clarifiedBy", ac.getClarifiedBy());
        vo.put("clarifiedByName", userService.nameOf(ac.getClarifiedBy()));
        vo.put("clarifiedAt", ac.getClarifiedAt());
        vo.put("acceptedBy", ac.getAcceptedBy());
        vo.put("acceptedByName", userService.nameOf(ac.getAcceptedBy()));
        vo.put("acceptedAt", ac.getAcceptedAt());
        return vo;
    }
}
