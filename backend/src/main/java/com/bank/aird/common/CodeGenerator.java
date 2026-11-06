package com.bank.aird.common;

import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;

/**
 * 业务编号生成器（MVP 采用时间戳编号；生产可替换为雪花 ID 或数据库发号器）。
 */
public final class CodeGenerator {

    private static final DateTimeFormatter FMT = DateTimeFormatter.ofPattern("yyyyMMddHHmmssSSS");

    private CodeGenerator() {
    }

    public static String nextRequirementCode() {
        return "REQ-" + LocalDateTime.now().format(FMT);
    }

    public static String nextBatchCode() {
        return "BATCH-" + LocalDateTime.now().format(FMT);
    }
}
