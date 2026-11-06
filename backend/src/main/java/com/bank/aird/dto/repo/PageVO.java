package com.bank.aird.dto.repo;

import java.util.List;

/**
 * 通用分页视图。
 */
public record PageVO<T>(List<T> records, long total, int page, int size) {

    public static <T> PageVO<T> of(List<T> records, long total, int page, int size) {
        return new PageVO<>(records, total, page, size);
    }
}
