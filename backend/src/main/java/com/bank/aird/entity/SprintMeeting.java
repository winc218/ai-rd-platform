package com.bank.aird.entity;

import com.bank.aird.enums.MeetingType;
import jakarta.persistence.*;
import lombok.Data;

import java.time.Instant;

/**
 * 迭代会议记录（仅 AC 清单快照，不留纪要正文）。
 */
@Data
@Entity
@Table(name = "sprint_meeting")
public class SprintMeeting {
    @Id
    private Long id;

    @Column(nullable = false)
    private Long sprintId;

    @Enumerated(EnumType.STRING)
    @Column(nullable = false, length = 16)
    private MeetingType meetingType;

    private Instant meetingTime;

    private Long operatorId;
    private String operatorName;

    /** 本次确认/验收的 AC 清单快照 JSON。 */
    @Column(columnDefinition = "LONGTEXT")
    private String acSummaryJson;

    @Column(nullable = false)
    private Instant createdAt = Instant.now();
}
