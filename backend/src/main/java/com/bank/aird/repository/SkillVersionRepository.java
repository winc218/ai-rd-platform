package com.bank.aird.repository;

import com.bank.aird.entity.SkillVersion;
import org.springframework.data.jpa.repository.JpaRepository;

import java.util.List;

public interface SkillVersionRepository extends JpaRepository<SkillVersion, Long> {
    List<SkillVersion> findBySkillIdOrderByIdDesc(Long skillId);
}
