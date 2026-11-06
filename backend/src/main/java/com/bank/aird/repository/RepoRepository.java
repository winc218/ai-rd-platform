package com.bank.aird.repository;

import com.bank.aird.entity.Repo;
import com.bank.aird.enums.RepoStatus;
import com.bank.aird.enums.RepoType;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

import java.util.List;
import java.util.Optional;

/**
 * 仓库注册中心仓储。
 */
public interface RepoRepository extends JpaRepository<Repo, Long> {

    Optional<Repo> findByRepoKey(String repoKey);

    /** 按 GitLab project id 定位仓库（webhook 事件驱动回查用）。 */
    Optional<Repo> findFirstByProjectId(String projectId);

    boolean existsByRepoKey(String repoKey);

    List<Repo> findAllByOrderByCreatedAtDesc();

    List<Repo> findByStatus(RepoStatus status);

    List<Repo> findByStatusAndType(RepoStatus status, RepoType type);

    /** 关键词检索（名称/业务键/职责 模糊匹配）。 */
    @Query("select r from Repo r where (:keyword is null or lower(r.name) like lower(concat('%', :keyword, '%')) "
            + "or lower(r.repoKey) like lower(concat('%', :keyword, '%')) "
            + "or lower(r.responsibility) like lower(concat('%', :keyword, '%'))) "
            + "and (:type is null or r.type = :type) and (:status is null or r.status = :status) "
            + "order by r.createdAt desc")
    List<Repo> search(@Param("keyword") String keyword,
                      @Param("type") RepoType type,
                      @Param("status") RepoStatus status);
}
