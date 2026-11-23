package com.bank.aird.dto.evidence;

import java.util.List;

/**
 * 审计导出的一行（21 列，顺序 = {@code EvidenceExportService.HEADERS}）。
 *
 * <p><b>为什么 CSV 与 JSON 都用这一个类型</b>：两套渲染 = 两个口径，迟早分叉（本仓已经栽过
 * {@code IDENTITY_CHECK_LABEL} 那份并行真值）。这里所有字段在构造时就已填好占位词，
 * 渲染层只负责"把 21 个字符串按顺序拼出去"，不再做任何取值判断。</p>
 *
 * <p><b>每格必有值</b>：空白单元格在审计阅读里等于"这里没问题"，而事实往往是"这里没查"。
 * 所以本 record 的每个分量都不允许 null——由 {@code EvidenceExportService} 负责填
 * {@code 未采集 / 不适用 / 未登记} 这类占位词。</p>
 *
 * <p><b>第 20/21 列为什么加在**末尾**而不是插在「报告所在提交」后面</b>：设计 §6.2 的 19 列
 * 顺序是「不可变」的，而 §6.4 明确引用了「第 18 列 = 数据完整性」。在中间插入会把第 18 列挪走，
 * 让一条已经写进设计的判据失去指向。新增维度追加在末尾，既有列位一个都不动。</p>
 *
 * @param requirementCode  需求编号
 * @param requirementTitle 需求标题
 * @param stageOrder       阶段序号
 * @param stageLabel       阶段名称
 * @param stageStatus      阶段状态（已确认/进行中/未开始）
 * @param evidenceLevel    证据等级（E0~E5）
 * @param levelStatement   26 号文 §4「平台能说」
 * @param identityAnchor   身份锚（A0~A2）
 * @param anchorStatement  26 号文 §4.2「界面必须写」
 * @param nextLevelBlocker 为什么不是上一档
 * @param basis            判定依据（{@code k=v; k=v}）
 * @param codeCommitFull   被验提交（全 sha，写成 Excel 文本形式）
 * @param codeCommitShort  被验提交（短 sha）
 * @param branchName       分支
 * @param authorEmail      作者邮箱（自述）
 * @param reportCommit     报告所在提交
 * @param ingestedAt       报告接收时间
 * @param dataIntegrity    数据完整性（历史数据怎么标）
 * @param judgedAt         判定时间
 * @param ancestryState    祖先关系（第 20 列，V41 起；GitLab 写「该平台不支持祖先关系查询」）
 * @param whyNotE4         为什么不是 E4（第 21 列；与第 10 列不同：第 10 列答「为什么不是上一档」，
 *                         这一列答「为什么不是 E4」——E2 行的上一档是 E3，从第 10 列看不出先后问题）
 */
public record EvidenceExportRow(
        String requirementCode,
        String requirementTitle,
        String stageOrder,
        String stageLabel,
        String stageStatus,
        String evidenceLevel,
        String levelStatement,
        String identityAnchor,
        String anchorStatement,
        String nextLevelBlocker,
        String basis,
        String codeCommitFull,
        String codeCommitShort,
        String branchName,
        String authorEmail,
        String reportCommit,
        String ingestedAt,
        String dataIntegrity,
        String judgedAt,
        String ancestryState,
        String whyNotE4) {

    /**
     * 按导出列顺序取值。
     *
     * @return 21 个字符串（与 {@code HEADERS} 一一对应、顺序一致）
     */
    public List<String> cells() {
        return List.of(requirementCode, requirementTitle, stageOrder, stageLabel, stageStatus,
                evidenceLevel, levelStatement, identityAnchor, anchorStatement, nextLevelBlocker,
                basis, codeCommitFull, codeCommitShort, branchName, authorEmail, reportCommit,
                ingestedAt, dataIntegrity, judgedAt, ancestryState, whyNotE4);
    }
}
