package com.bank.aird.dto.system;

import lombok.Data;

import java.util.List;

/**
 * 数据清除预演请求（只统计，不删除）。
 */
@Data
public class PurgePreviewRequest {

    /** 要预演的域编码列表（{@code PurgeDomainEnum.code}），至少一个。 */
    private List<String> domains;
}
