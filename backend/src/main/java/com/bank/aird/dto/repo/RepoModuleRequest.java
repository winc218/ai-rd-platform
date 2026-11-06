package com.bank.aird.dto.repo;

/**
 * 仓库模块新增/更新请求（对齐 07 §9.1）。keyClassesJson 为关键类摘要 JSON。
 */
public record RepoModuleRequest(
        String modulePath,
        String moduleName,
        String responsibility,
        String keyClassesJson,
        String packagePrefix,
        Integer sort) {
}
