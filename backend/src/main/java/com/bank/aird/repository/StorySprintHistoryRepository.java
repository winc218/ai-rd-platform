package com.bank.aird.repository;

import com.bank.aird.entity.StorySprintHistory;
import org.springframework.data.jpa.repository.JpaRepository;

import java.util.List;

public interface StorySprintHistoryRepository extends JpaRepository<StorySprintHistory, Long> {
    List<StorySprintHistory> findByUserStoryIdOrderByOperateTimeDesc(Long userStoryId);
}
