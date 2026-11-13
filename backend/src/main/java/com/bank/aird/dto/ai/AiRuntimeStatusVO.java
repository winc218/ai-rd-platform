package com.bank.aird.dto.ai;

import java.util.List;

/**
 * AI 运行时状态（{@code GET /api/v1/ai/runtime-status}）。
 *
 * <p><b>契约要点</b>：{@code mode} 是<b>唯一</b>模式字段，前端不得自行推断（不许看配置里的 baseUrl
 * 自己猜）。{@code stageSkills[].applied} 是"混合态逐阶段标注"的数据源——本轮只有部分阶段真实执行，
 * 页头徽标要据此逐阶段显示，不能笼统写"真实 AI"。</p>
 *
 * @param mode            MOCK / REAL
 * @param reason          判定原因：FORCE_MOCK / NO_DEFAULT_CONFIG / CONFIG_INACTIVE / MOCK_BASE_URL /
 *                        NO_MODEL / DEFAULT_CONFIG_ACTIVE
 * @param forceMock       强制 Mock 开关（app.ai.default-mock）
 * @param modelConfigId   命中的默认配置 ID（可空）
 * @param modelConfigName 命中的默认配置名（可空）
 * @param baseUrl         命中的 Base URL（可空）
 * @param model           命中的模型名（可空）
 * @param apiKeyConfigured 是否已配置 key（永不返回值本体）
 * @param apiKeySource    DB / ENV / NONE
 * @param degradedConfig  是否检测到多条默认配置（脏数据）
 * @param stageSkills     各阶段实际是否走真实
 */
public record AiRuntimeStatusVO(String mode, String reason, boolean forceMock,
                                Long modelConfigId, String modelConfigName,
                                String baseUrl, String model,
                                boolean apiKeyConfigured, String apiKeySource,
                                boolean degradedConfig,
                                List<StageSkillVO> stageSkills) {

    /**
     * 单个阶段的真实执行状态。
     *
     * @param order     阶段序号 1..11（取 {@code SkillStageEnum.getOrder()}）。
     *                  前端按它渲染 ①~⑪，<b>不要在前端维护映射表</b>（阶段一变就漂）
     * @param stage     阶段枚举名
     * @param stageName 中文名
     * @param skillCode 该阶段绑定的 Skill 编码（阶段 3 装配后有值）
     * @param version   Skill 版本
     * @param enabled   Skill 是否启用
     * @param applied   本轮该阶段是否真的走真实模型
     */
    public record StageSkillVO(int order, String stage, String stageName, String skillCode,
                               String version, boolean enabled, boolean applied) {
    }
}
