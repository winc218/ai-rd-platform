package com.bank.aird.entity;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.Id;
import jakarta.persistence.Table;
import lombok.Data;

import java.time.Instant;

/**
 * Git 邮箱<b>后缀白名单</b>的落库快照（单行表，{@code id} 固定 1）。
 *
 * <p><b>为什么只有白名单、没有开关</b>：开关（{@code app.git-identity.enforce-domain}）是
 * <b>部署决策</b>，归属部署配置；白名单是<b>运营数据</b>，归属运行时。把开关也塞进本表，会让人以为
 * 「界面上能开的开关已经持久化了」——那是本仓反复出现的「看起来配置好了、其实没存」。
 * 所以本表的 {@code allowed_domains} 改了立即生效，而开关要改部署配置。</p>
 *
 * <p><b>格式</b>：逗号分隔的后缀列表，与 {@code app.git-identity.allowed-domains} 同格式，
 * 两边可互换、可对照。解析仍走同一份代码（{@code GitIdentityConfig.allowedDomainList()} 与
 * {@code GitIdentityValidator.isDomainAllowed}），不在这里另写一套。</p>
 *
 * <p><b>匹配语义是后缀，不是全等</b>：条目 {@code abc-bank.com} 命中 {@code a@abc-bank.com}，
 * 也命中 {@code a@mail.abc-bank.com}。细节见校验器的 javadoc。</p>
 */
@Data
@Entity
@Table(name = "identity_config")
public class IdentityConfig {

    /** 单行表固定主键。 */
    @Id
    private Integer id;

    /** 逗号分隔的后缀白名单（已归一化：小写、无前导 @、无空项）。 */
    @Column(name = "allowed_domains", nullable = false, columnDefinition = "TEXT")
    private String allowedDomains;

    /** 最近一次保存时间。 */
    @Column(name = "updated_at", nullable = false)
    private Instant updatedAt;

    /** 最近一次保存的操作人（可空：SYSTEM/内部调用）。 */
    @Column(name = "updated_by")
    private Long updatedBy;
}
