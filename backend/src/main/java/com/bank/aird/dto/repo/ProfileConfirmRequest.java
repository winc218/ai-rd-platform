package com.bank.aird.dto.repo;

import java.util.Map;

/**
 * 档案确认请求（对齐 07 §9.2）。editedContent 为人工编辑后的档案内容（可空则取草稿）。
 */
public record ProfileConfirmRequest(Long draftId, Map<String, Object> editedContent) {
}
