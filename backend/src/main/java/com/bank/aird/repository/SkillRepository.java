package com.bank.aird.repository;

import com.bank.aird.entity.Skill;
import com.bank.aird.enums.SkillStageEnum;
import org.springframework.data.jpa.repository.JpaRepository;

import java.util.List;
import java.util.Optional;

public interface SkillRepository extends JpaRepository<Skill, Long> {
    Optional<Skill> findBySkillCode(String skillCode);
    boolean existsBySkillCode(String skillCode);
    List<Skill> findByStageOrderBySortAsc(SkillStageEnum stage);
    Optional<Skill> findByStageAndIsDefaultTrue(SkillStageEnum stage);
}
