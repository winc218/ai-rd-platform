package com.bank.aird.service;

import com.bank.aird.common.BusinessException;
import com.bank.aird.entity.ReleaseItem;
import com.bank.aird.entity.ReleasePlan;
import com.bank.aird.enums.ItemTypeEnum;
import com.bank.aird.enums.ReleaseStatus;
import com.bank.aird.repository.ReleaseItemRepository;
import com.bank.aird.repository.ReleasePlanRepository;
import org.springframework.stereotype.Service;

import java.util.List;

/**
 * 投产守卫：需求一旦被「已投产（RELEASED）」的投产计划引用，就不允许再退回开发。
 *
 * <p>对应状态机唯一一条「终态出边」（{@code COMPLETED → CODE_GEN_REVIEWING}）的护栏：
 * ⑫⑬ 退回且 {@code rejectTo=BACK_TO_SPEC_GEN} 时先调用 {@link #assertNotReleased(Long)}，
 * 命中则 409。避免「已上线的东西又被回退重跑」造成生产口径错乱。</p>
 */
@Service
public class ReleaseGuardService {

    private final ReleaseItemRepository releaseItemRepository;
    private final ReleasePlanRepository releasePlanRepository;

    public ReleaseGuardService(ReleaseItemRepository releaseItemRepository,
                               ReleasePlanRepository releasePlanRepository) {
        this.releaseItemRepository = releaseItemRepository;
        this.releasePlanRepository = releasePlanRepository;
    }

    /**
     * 校验需求未被已投产计划引用。
     *
     * @throws BusinessException 409（携带计划的投产编号，便于前端提示）
     */
    public void assertNotReleased(Long requirementId) {
        List<ReleaseItem> items = releaseItemRepository
                .findByItemTypeAndItemId(ItemTypeEnum.REQUIREMENT, requirementId);
        for (ReleaseItem item : items) {
            ReleasePlan plan = releasePlanRepository.findById(item.getReleasePlanId()).orElse(null);
            if (plan != null && plan.getStatus() == ReleaseStatus.RELEASED) {
                throw BusinessException.conflict("需求已纳入已投产计划 " + plan.getReleaseCode()
                        + "，不可退回开发");
            }
        }
    }
}
