package com.bank.aird.entity;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.Id;
import jakarta.persistence.Table;
import lombok.Data;

/**
 * 编号序列表（Redis 不可用时的 DB 兜底：code:seq:* 键自增）。
 */
@Data
@Entity
@Table(name = "code_sequence")
public class CodeSequence {
    @Id
    @Column(length = 128)
    private String seqKey;

    @Column(nullable = false)
    private Long seqValue = 0L;
}
