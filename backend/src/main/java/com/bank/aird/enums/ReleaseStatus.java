package com.bank.aird.enums;

import java.util.EnumSet;
import java.util.Map;
import java.util.Set;

/**
 * 投产计划状态机：草稿 → 待确认 → 已确认 → 已投产 → 已归档（+取消）。
 */
public enum ReleaseStatus {
    DRAFT("草稿"),
    PENDING_CONFIRM("待确认"),
    CONFIRMED("已确认"),
    RELEASED("已投产"),
    ARCHIVED("已归档"),
    CANCELLED("已取消");

    private final String label;

    ReleaseStatus(String label) {
        this.label = label;
    }

    public String getLabel() {
        return label;
    }

    /** 允许的状态流转表（终态：ARCHIVED / CANCELLED）。 */
    private static final Map<ReleaseStatus, Set<ReleaseStatus>> TRANSITIONS = Map.of(
            DRAFT, EnumSet.of(PENDING_CONFIRM, CANCELLED),
            PENDING_CONFIRM, EnumSet.of(CONFIRMED, DRAFT, CANCELLED),
            CONFIRMED, EnumSet.of(RELEASED, CANCELLED),
            RELEASED, EnumSet.of(ARCHIVED),
            ARCHIVED, EnumSet.noneOf(ReleaseStatus.class),
            CANCELLED, EnumSet.noneOf(ReleaseStatus.class));

    public boolean canTransitionTo(ReleaseStatus target) {
        return TRANSITIONS.getOrDefault(this, Set.of()).contains(target);
    }

    /** 导出 HTML 版本自动判定：草稿/待确认 → dev；已确认及之后 → business。 */
    public String exportMode() {
        return (this == DRAFT || this == PENDING_CONFIRM) ? "dev" : "business";
    }
}
