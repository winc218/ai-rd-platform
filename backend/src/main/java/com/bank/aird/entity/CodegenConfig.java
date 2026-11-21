package com.bank.aird.entity;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.Id;
import jakarta.persistence.Table;
import lombok.Data;

import java.time.Instant;

/**
 * 代码生成系统配置的<b>落库快照</b>（单行表，{@code id} 固定 1）。
 *
 * <p><b>为什么是 JSON 列</b>：这些配置项还会长（{@code gitlab} 子对象就是后加的）。列式表会让
 * 「每加一个开关一条迁移」，而迁移是有代价的（生产要停机窗口、要回滚脚本）。JSON 列把演进
 * 成本压到「服务层多认一个字段」。</p>
 *
 * <p><b>代价（必须知道，不许假装没有）</b>：{@code config_json} <b>无法被 SQL 约束校验</b>——
 * 数据库管不了「这个字段该有还是该缺、类型对不对」。所以读取端（{@code CodeGenConfigService}）
 * 必须逐字段做「缺 → 用默认值」的兜底，绝不能假设字段齐全；JSON 整体解析失败时还要能
 * 回落到 {@code application.yml} 而不是启动失败。</p>
 *
 * <p><b>敏感项</b>：{@code gitlab.token} / {@code gitlab.webhookSecret} 在 JSON 里是
 * AES-256-GCM 密文（{@code v1:} 前缀，复用 {@code CredentialCryptoService}），
 * <b>库里不允许出现明文</b>。这条由 {@code CodeGenConfigPersistenceTest} 钉住。</p>
 *
 * <p><b>优先级</b>：库里的值覆盖 {@code application.yml}（后者是「默认值」，界面上的保存才是
 * 「当前配置」）。例外：{@code app.codegen.lock-store} 是启动期锁定项，不落库——
 * 落库会让「改一次配置」在下次启动时悄悄换掉锁实现，属于不该由界面决定的事。</p>
 */
@Data
@Entity
@Table(name = "codegen_config")
public class CodegenConfig {

    /** 单行表固定主键。 */
    @Id
    private Integer id;

    /** 配置快照 JSON（敏感项为密文；字段可能缺失，读取端必须容错）。 */
    // 与迁移里的 TEXT 一致（MySQL 无 clob 类型；H2 的 MySQL 模式把 TEXT 映射为 CLOB）
    @Column(name = "config_json", nullable = false, columnDefinition = "TEXT")
    private String configJson;

    /** 最近一次保存时间。 */
    @Column(name = "updated_at", nullable = false)
    private Instant updatedAt;

    /** 最近一次保存的操作人（可空：SYSTEM/内部调用）。 */
    @Column(name = "updated_by")
    private Long updatedBy;
}
