package com.bank.aird.repository;

import com.bank.aird.entity.CodeSequence;
import org.springframework.data.jpa.repository.JpaRepository;

public interface CodeSequenceRepository extends JpaRepository<CodeSequence, String> {
}
