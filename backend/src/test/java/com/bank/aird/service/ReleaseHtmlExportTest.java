package com.bank.aird.service;

import com.bank.aird.entity.ReleasePlan;
import com.bank.aird.entity.User;
import com.bank.aird.enums.ReleaseStatus;
import com.bank.aird.repository.ReleasePlanRepository;
import com.bank.aird.repository.UserRepository;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.transaction.annotation.Transactional;

import java.util.Map;

import static org.junit.jupiter.api.Assertions.*;

/**
 * 投产 HTML 双版本导出（验收点 9）：草稿/待确认→开发确认版（含指派人、完整统计）；
 * 已确认→业务确认版（精简摘要、「实施单元」术语）。
 */
@SpringBootTest
@Transactional
class ReleaseHtmlExportTest {

    @Autowired
    private ReleaseService releaseService;
    @Autowired
    private ReleasePlanRepository releasePlanRepository;
    @Autowired
    private UserRepository userRepository;

    private User reqm() {
        return userRepository.findByUsername("reqm").orElseThrow();
    }

    private ReleasePlan planOf(ReleaseStatus status) {
        return releasePlanRepository.findAll().stream()
                .filter(p -> p.getStatus() == status)
                .findFirst()
                .orElseThrow(() -> new IllegalStateException("演示数据缺少状态 " + status + " 的投产计划"));
    }

    @Test
    void draftPlanExportsDevVersion() {
        ReleasePlan draft = planOf(ReleaseStatus.DRAFT);
        Map<String, Object> result = releaseService.exportHtml(draft.getId(), null, reqm());
        assertEquals("dev", result.get("mode"));
        assertEquals("开发确认版", result.get("modeLabel"));
        String html = (String) result.get("html");
        assertTrue(html.contains("开发确认版"), "应含版本徽标");
        assertTrue(html.contains("指派人"), "开发确认版应含指派人列");
        // 完整统计：需求数/特性数/用户故事数/故事点合计
        assertTrue(html.contains("需求数"));
        assertTrue(html.contains("特性数"));
        assertTrue(html.contains("用户故事数"));
        assertTrue(html.contains("故事点合计"));
        assertNotNull(result.get("version"));
    }

    @Test
    void confirmedPlanExportsBusinessVersion() {
        ReleasePlan confirmed = planOf(ReleaseStatus.CONFIRMED);
        Map<String, Object> result = releaseService.exportHtml(confirmed.getId(), null, reqm());
        assertEquals("business", result.get("mode"));
        assertEquals("业务确认版", result.get("modeLabel"));
        String html = (String) result.get("html");
        assertTrue(html.contains("业务确认版"), "应含版本徽标");
        assertTrue(html.contains("实施单元"), "业务确认版应使用「实施单元」术语");
        // 精简摘要：不含用户故事数/故事点合计
        assertFalse(html.contains("用户故事数"), "业务确认版摘要应精简（无故事数）");
        assertFalse(html.contains("故事点合计"), "业务确认版摘要应精简（无故事点）");
    }

    @Test
    void illegalModeReturns400() {
        ReleasePlan draft = planOf(ReleaseStatus.DRAFT);
        com.bank.aird.common.BusinessException e = assertThrows(
                com.bank.aird.common.BusinessException.class,
                () -> releaseService.exportHtml(draft.getId(), "hacker", reqm()));
        assertEquals(400, e.getCode());
    }
}
