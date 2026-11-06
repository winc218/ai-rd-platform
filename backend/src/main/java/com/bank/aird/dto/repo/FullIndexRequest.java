package com.bank.aird.dto.repo;

/**
 * 全量索引请求（对齐 07 §9.3 接口 17）。branch 可空，默认仓库 defaultBranch。
 */
public record FullIndexRequest(String branch) {
}
