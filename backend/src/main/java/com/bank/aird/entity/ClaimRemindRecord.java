package com.bank.aird.entity;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.Id;
import jakarta.persistence.Table;
import lombok.Data;

import java.time.Instant;

/**
 * 催办记录（幂等，对齐 07 §15.2.6）。UNIQUE(dedupKey)。
 */
@Data
@Entity
@Table(name = "claim_remind_record")
public class ClaimRemindRecord {
    @Id
    private Long id;

    @Column(nullable = false)
    private Long codeGenTaskId;

    /** 催办轮次（第 N 次）。 */
    @Column(nullable = false)
    private Integer remindRound = 1;

    /** IN_APP / EMAIL / IM（多选时多条）。 */
    @Column(length = 32)
    private String channel;

    /** 提醒对象（主：牵头人；抄送：管理员）。 */
    private Long targetUserId;

    @Column(nullable = false)
    private Boolean success = false;

    /** 幂等去重键 = task:{id}:round:{n}:channel:{c}。 */
    @Column(nullable = false, unique = true, length = 128)
    private String dedupKey;

    @Column(nullable = false)
    private Instant sentAt = Instant.now();
}
