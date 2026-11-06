package com.bank.aird.common;

import java.math.BigDecimal;

/**
 * 全局常量：门禁阈值、默认模板等单一来源。
 */
public final class Constants {

    private Constants() {
    }

    public static final int SUCCESS_CODE = 0;

    /** 三档结论阈值：>=80 开发就绪（绿），60~79 可研发介入（橙），<60 暂不建议（红）。 */
    public static final BigDecimal GREEN_THRESHOLD = new BigDecimal("80");
    public static final BigDecimal ORANGE_THRESHOLD = new BigDecimal("60");

    /** 需求编号前缀。 */
    public static final String REQ_CODE_PREFIX = "REQ";
    public static final String BATCH_CODE_PREFIX = "BATCH";

    /** 内置默认需求说明书模板名。 */
    public static final String DEFAULT_TEMPLATE_NAME = "内置默认需求说明书模板";

    /** 内置默认模板内容。 */
    public static final String DEFAULT_TEMPLATE_CONTENT = """
            # 需求说明书

            ## 1. 需求背景
            （请描述业务背景与要解决的问题）

            ## 2. 需求目标
            （请描述本需求希望达成的目标，尽量量化）

            ## 3. 需求范围
            （请描述功能范围与不在范围内的事项）

            ## 4. 功能需求
            （请按模块/场景逐条描述）

            ## 5. 非功能需求
            （性能、安全、可用性、合规等）

            ## 6. 验收标准
            （可量化、可验证的验收条件）

            ## 7. 风险与依赖
            （依赖的外部系统、数据、风险点）
            """;
}
