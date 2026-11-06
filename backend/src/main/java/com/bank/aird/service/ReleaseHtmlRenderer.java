package com.bank.aird.service;

import com.bank.aird.common.BusinessException;
import com.bank.aird.entity.ReleasePlan;
import freemarker.template.Configuration;
import freemarker.template.Template;
import freemarker.template.TemplateExceptionHandler;
import org.springframework.stereotype.Component;

import jakarta.annotation.PostConstruct;
import java.io.StringWriter;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

/**
 * 投产清单 HTML 渲染器（Freemarker 单模板 mode 参数化：dev 开发确认版 / business 业务确认版）。
 */
@Component
public class ReleaseHtmlRenderer {

    private Configuration cfg;

    @PostConstruct
    public void init() {
        cfg = new Configuration(Configuration.VERSION_2_3_31);
        cfg.setClassForTemplateLoading(getClass(), "/templates/release-plan");
        cfg.setDefaultEncoding("UTF-8");
        cfg.setTemplateExceptionHandler(TemplateExceptionHandler.RETHROW_HANDLER);
    }

    /**
     * 渲染投产清单 HTML。
     *
     * @param mode dev=开发确认版（完整统计+牵头人）/ business=业务确认版（精简摘要+「实施单元」术语）
     */
    public String render(ReleasePlan plan, List<Map<String, Object>> tree, String mode,
                         int reqCount, int featureCount, int storyCount, int storyPointSum) {
        try {
            Template template = cfg.getTemplate("release_plan.ftl");
            Map<String, Object> model = new HashMap<>();
            model.put("mode", mode);
            model.put("business", "business".equals(mode));
            model.put("planName", plan.getName());
            model.put("releaseCode", plan.getReleaseCode());
            model.put("releaseDate", plan.getReleaseDate() == null ? "-" : plan.getReleaseDate().toString());
            model.put("statusLabel", plan.getStatus().getLabel());
            model.put("tree", tree);
            model.put("reqCount", reqCount);
            model.put("featureCount", featureCount);
            model.put("storyCount", storyCount);
            model.put("storyPointSum", storyPointSum);
            // 术语切换：业务确认版「特性」→「实施单元」
            model.put("featureLabel", "business".equals(mode) ? "实施单元" : "特性");
            StringWriter writer = new StringWriter();
            template.process(model, writer);
            return writer.toString();
        } catch (Exception e) {
            throw new BusinessException(500, "投产清单 HTML 渲染失败：" + e.getMessage());
        }
    }
}
