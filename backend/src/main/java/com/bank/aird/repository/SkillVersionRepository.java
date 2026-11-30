package com.bank.aird.repository;

import com.bank.aird.entity.SkillVersion;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Query;

import java.util.List;

public interface SkillVersionRepository extends JpaRepository<SkillVersion, Long> {
    List<SkillVersion> findBySkillIdOrderByIdDesc(Long skillId);

    /**
     * 「没有采集过正文字段基线」的版本行（V48 之前的历史数据），供升级回填使用。
     *
     * <p><b>为什么不用派生查询</b>：Spring Data JPA 的派生关键字里没有 {@code IsBlank}，
     * 而这里必须同时覆盖 {@code NULL}（迁移刚加的列）与 {@code ''}（被工具写成空串的历史行）。
     * 写成 {@code <?> or <>} 组合的派生查询既读不出来也不稳定，所以显式给 JPQL，
     * {@code trim(...) = ''} 顺带把「只有空格」也纳入同一口径。</p>
     *
     * <p><b>只在启动时调用一次</b>（{@code SkillBaselineBackfill}），不进任何请求链路：
     * 所以它不需要索引，也不需要分页——{@code skill_version} 的行数是「Skill 数量 × 版本数」，
     * 几十级，一次全表扫的代价远小于为它维护一个索引的写放大（与 V48 的结论一致）。</p>
     *
     * @return 待回填基线的版本（可能为空）
     */
    @Query("select v from SkillVersion v where v.templateSha256 is null or trim(v.templateSha256) = ''")
    List<SkillVersion> findVersionsWithoutTemplateBaseline();
}
