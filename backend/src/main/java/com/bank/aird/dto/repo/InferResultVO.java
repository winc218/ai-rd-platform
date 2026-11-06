package com.bank.aird.dto.repo;

import java.math.BigDecimal;
import java.util.List;

/**
 * AI 推测结果视图：落库关联 + 仅建议（低于置信度阈值不落库，#40）。
 */
public record InferResultVO(
        Long requirementId,
        Long userStoryId,
        List<RepoLinkVO> persisted,
        List<RepoLinkVO> suggestions,
        int candidateCount,
        BigDecimal threshold) {
}
