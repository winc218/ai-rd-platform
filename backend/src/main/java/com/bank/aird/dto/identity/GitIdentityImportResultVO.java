package com.bank.aird.dto.identity;

/**
 * Git 身份批量导入结果（对齐 07 §21.1 接口 47 / PRD §4L.3）。
 *
 * @param total        总行数
 * @param successCount 成功行数
 * @param failCount    失败行数
 * @param rows         逐行结果
 */
public record GitIdentityImportResultVO(
        int total,
        int successCount,
        int failCount,
        java.util.List<Row> rows) {

    /** 逐行结果。 */
    public record Row(int rowNo, String username, boolean success, String message) {
    }
}
