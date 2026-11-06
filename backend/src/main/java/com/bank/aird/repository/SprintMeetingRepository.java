package com.bank.aird.repository;

import com.bank.aird.entity.SprintMeeting;
import com.bank.aird.enums.MeetingType;
import org.springframework.data.jpa.repository.JpaRepository;

import java.util.List;

public interface SprintMeetingRepository extends JpaRepository<SprintMeeting, Long> {
    List<SprintMeeting> findBySprintIdOrderByCreatedAtDesc(Long sprintId);
    boolean existsBySprintIdAndMeetingType(Long sprintId, MeetingType meetingType);
}
