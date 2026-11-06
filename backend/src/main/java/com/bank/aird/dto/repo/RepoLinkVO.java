package com.bank.aird.dto.repo;

import java.math.BigDecimal;
import java.time.Instant;

/**
 * 需求/故事 ↔ 仓库关联视图对象（含推测理由/置信度/留痕）。
 */
public record RepoLinkVO(
        Long id,
        Long requirementId,
        Long userStoryId,
        Long repoId,
        String repoName,
        String repoKey,
        String modulePath,
        String source,
        String sourceLabel,
        String reason,
        BigDecimal confidence,
        String matchedModulesJson,
        Boolean humanOverridden,
        String aiSuggestedRepoJson,
        String createdByName,
        Instant createdAt,
        Instant updatedAt) {
}
