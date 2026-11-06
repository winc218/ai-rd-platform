package com.bank.aird.service;

import com.bank.aird.entity.Requirement;
import com.bank.aird.enums.RequirementStatus;
import org.springframework.stereotype.Service;

import java.time.LocalDate;
import java.time.temporal.ChronoUnit;
import java.util.LinkedHashMap;
import java.util.Map;

/**
 * 里程碑预警服务（只读计算，不参与状态流转）：
 * 距最近一个「未完成」里程碑日期 < 5 天 → 醒目高亮预警；已完成里程碑不纳入计算。
 */
@Service
public class MilestoneService {

    private static final long WARNING_DAYS = 5;

    /**
     * 计算预警信息；无预警返回 null。
     *
     * @return {milestone, date, daysLeft, level}
     */
    public Map<String, Object> warningOf(Requirement req) {
        if (req.getStatus().isTerminal()) {
            return null;
        }
        LocalDate today = LocalDate.now();
        // 里程碑完成口径：按需求状态推进度近似判定
        // 计划开发日期：进入代码生成+评审（⑤）后视为已开发
        // 计划提测日期：需求已完成（⑧ 确认）后视为已提测
        // 计划投产日期：需求归档后视为已投产
        Integer order = req.getStatus().stageOrder();
        boolean devDone = order != null && order >= 5;
        boolean testDone = req.getStatus() == RequirementStatus.COMPLETED;
        boolean releaseDone = Boolean.TRUE.equals(req.getArchived());

        Map<String, Object> warning = null;
        warning = pickCloser(warning, check("计划开发", req.getPlanDevDate(), devDone, today));
        warning = pickCloser(warning, check("计划提测", req.getPlanTestDate(), testDone, today));
        warning = pickCloser(warning, check("计划投产", req.getPlanReleaseDate(), releaseDone, today));
        return warning;
    }

    private Map<String, Object> check(String name, LocalDate date, boolean done, LocalDate today) {
        if (date == null || done) {
            return null;
        }
        long days = ChronoUnit.DAYS.between(today, date);
        if (days < WARNING_DAYS) {
            Map<String, Object> m = new LinkedHashMap<>();
            m.put("milestone", name);
            m.put("date", date.toString());
            m.put("daysLeft", days);
            m.put("level", days < 0 ? "overdue" : (days <= 2 ? "high" : "warning"));
            m.put("text", days < 0 ? name + "已逾期 " + (-days) + " 天" : "距" + name + "仅剩 " + days + " 天");
            return m;
        }
        return null;
    }

    private Map<String, Object> pickCloser(Map<String, Object> a, Map<String, Object> b) {
        if (a == null) return b;
        if (b == null) return a;
        return ((Long) b.get("daysLeft")) < ((Long) a.get("daysLeft")) ? b : a;
    }
}
