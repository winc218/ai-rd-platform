package com.bank.aird.service;

import com.bank.aird.repository.UserStoryRepository;
import org.springframework.stereotype.Service;

import java.util.List;
import java.util.Map;

/**
 * 产品 Backlog：所有「未加入任何迭代」的用户故事。
 */
@Service
public class BacklogService {

    private final UserStoryRepository userStoryRepository;
    private final SprintService sprintService;

    public BacklogService(UserStoryRepository userStoryRepository, SprintService sprintService) {
        this.userStoryRepository = userStoryRepository;
        this.sprintService = sprintService;
    }

    public List<Map<String, Object>> list(String keyword) {
        return userStoryRepository.findBySprintIdIsNull().stream()
                .filter(s -> keyword == null || keyword.isBlank()
                        || s.getCode().contains(keyword) || s.getTitle().contains(keyword))
                .map(sprintService::toStoryCardVO)
                .toList();
    }
}
