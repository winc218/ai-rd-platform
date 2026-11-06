package com.bank.aird.repository;

import com.bank.aird.entity.Template;
import com.bank.aird.enums.TemplateType;
import org.springframework.data.jpa.repository.JpaRepository;

import java.util.List;
import java.util.Optional;

public interface TemplateRepository extends JpaRepository<Template, Long> {
    List<Template> findByType(TemplateType type);
    Optional<Template> findByTypeAndDefaultFlagTrue(TemplateType type);
}
