package com.bank.aird.repository;

import com.bank.aird.entity.UserGitCredential;
import com.bank.aird.enums.GitCredentialType;
import org.springframework.data.jpa.repository.JpaRepository;

import java.util.List;
import java.util.Optional;

/**
 * 个人 Git 凭据仓储（路径A）。
 */
public interface UserGitCredentialRepository extends JpaRepository<UserGitCredential, Long> {

    List<UserGitCredential> findByUserId(Long userId);

    Optional<UserGitCredential> findByUserIdAndRepoIdAndCredentialType(Long userId, Long repoId,
                                                                       GitCredentialType credentialType);
}
