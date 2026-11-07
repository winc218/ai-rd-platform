package com.bank.aird.repository;

import com.bank.aird.entity.ReleaseItem;
import com.bank.aird.enums.ItemTypeEnum;
import org.springframework.data.jpa.repository.JpaRepository;

import java.util.List;

public interface ReleaseItemRepository extends JpaRepository<ReleaseItem, Long> {
    List<ReleaseItem> findByReleasePlanIdOrderByIdAsc(Long releasePlanId);
    List<ReleaseItem> findByReleasePlanIdAndItemType(Long releasePlanId, ItemTypeEnum type);

    /** 全部计划的指定类型投产项（处方 2：一次查回后按 planId 分组，替代逐计划查询）。 */
    List<ReleaseItem> findByItemType(ItemTypeEnum type);

    boolean existsByReleasePlanIdAndItemTypeAndItemId(Long releasePlanId, ItemTypeEnum type, Long itemId);
    void deleteByReleasePlanId(Long releasePlanId);
    List<ReleaseItem> findByItemTypeAndItemId(ItemTypeEnum type, Long itemId);
}
