package com.bank.aird.enums;

import java.util.List;

/**
 * 数据清除域定义（系统管理 · 数据维护）。
 *
 * <p>每个域由「编码 / 中文名 / 说明 / 风险提示 / 要清空的真实表名清单」构成。
 * 表名清单直接用于 {@code JdbcTemplate} 的 {@code DELETE FROM <table>} 与行数统计，
 * 必须是数据库里的<b>真实物理表名</b>（已逐个核对实体上的 {@code @Table(name = ...)}）。</p>
 *
 * <p><b>【永久保护线 · 任何域都不得包含】</b></p>
 * <ul>
 *   <li>{@code users} —— 仅 {@link #DEMO_ACCOUNT} 域可按固定白名单（reqm/dev/qa/biz）删除；</li>
 *   <li>{@code sys_role} / {@code menu} / {@code role_menu} —— 账号体系与权限配置；</li>
 *   <li>{@code user_role} —— 仅随 {@link #DEMO_ACCOUNT} 删除对应行；</li>
 *   <li>{@code template} / {@code skill} / {@code skill_version} / {@code model_config} —— 平台级配置。</li>
 * </ul>
 *
 * <p>该保护线由 {@code DataPurgeService} 在启动期与执行期做双重断言（{@code assertTablesNotProtected}），
 * 后人误把保护表塞进某个域时会直接抛异常，而不是悄悄删掉账号/模板。</p>
 *
 * <p><b>表名与类名不一致的实体（已核实）</b>：{@code User → users}、{@code Role → sys_role}；
 * 其余实体类名与表名一一对应（驼峰转蛇形）。{@code CodeSequence} 无独立域——它不随任何域物理删除，
 * 仅在勾选 {@link #REQUIREMENT} 时执行 {@code DELETE FROM code_sequence} 重置编号。</p>
 */
public enum PurgeDomainEnum {

    /** 需求及全部产物：需求 → 计划 → 需规 → 特性 → 故事 → AC → 评审/审批 → 生成任务 → 产物/报告/导出。 */
    REQUIREMENT(
            "REQUIREMENT",
            "需求及全部产物",
            "需求、需求计划、需规、特性、用户故事、AC、评审与审批记录、AI 生成任务与产物、测试报告、导出记录",
            "删除后所有需求流程数据不可恢复，需求编号序列将重置为从 1 开始",
            List.of(
                    "requirement",
                    "requirement_plan",
                    "spec_document",
                    "feature",
                    "user_story",
                    "acceptance_criteria",
                    // V45：AC 验收依据（不随需求域清理会变成孤儿行，且它属于同一条业务事实）
                    "acceptance_basis",
                    "review_record",
                    "stage_approval",
                    "stage_block_record",
                    "generation_task",
                    "artifact_result",
                    "test_report",
                    "export_record",
                    "feature_phase_record"
            )),

    /** 迭代 / 提测 / 投产：迭代、会议、故事迁移留痕、投产计划与投产项。 */
    AGILE(
            "AGILE",
            "迭代 / 提测 / 投产",
            "迭代、迭代会议、故事入迭代迁移留痕、投产计划、投产项",
            "删除后迭代与投产计划全部清空，故事与迭代的归属关系一并丢失",
            List.of(
                    "sprint",
                    "sprint_meeting",
                    "story_sprint_history",
                    "release_plan",
                    "release_item"
            )),

    /** 仓库与代码记录：仓库档案、模块、画像、记忆索引、关联、代码生成与认领、Git 凭据。 */
    REPO(
            "REPO",
            "仓库与代码记录",
            "仓库、模块、画像与草稿、记忆分块/索引/变更日志、仓库负责人、变更依赖、需求/故事仓库关联、"
                    + "代码生成任务与校验记录、认领与催办记录、MR 审批记录、用户 Git 凭据",
            "删除后仓库档案与代码生成/认领记录全部清空，需要重新维护仓库与 Git 凭据",
            List.of(
                    "repo",
                    "repo_module",
                    "repo_profile",
                    "repo_profile_draft",
                    "repo_memory_chunk",
                    "repo_memory_index",
                    "repo_memory_change_log",
                    "repo_leader",
                    "repo_change_dependency",
                    "req_repo_link",
                    "story_repo_link",
                    "code_gen_task",
                    "code_gen_verify_record",
                    "code_claim_record",
                    "commit_identity_snapshot",
                    "claim_remind_record",
                    "mr_approval_record",
                    "user_git_credential"
            )),

    /** 审计与日志：审计日志、Skill 执行日志（删除顺序上必须最后执行）。 */
    AUDIT(
            "AUDIT",
            "审计与日志",
            "审计日志、Skill 执行日志",
            "删除后历史操作不可追溯；本次清除动作本身会在删除之后重新写入一条审计留痕",
            List.of(
                    "audit_log",
                    "skill_execution_log"
            )),

    /**
     * 演示业务账号：仅固定白名单 reqm / dev / qa / biz，及其 user_role 关联行。
     *
     * <p><b>严禁删除 admin</b>：{@code DataPurgeService} 在删除前会做运行时断言，
     * 目标集合一旦包含 admin 直接抛业务异常。</p>
     *
     * <p>表顺序：先删 {@code user_role}（依赖 users 当前行做子查询），再删 {@code users}。</p>
     */
    DEMO_ACCOUNT(
            "DEMO_ACCOUNT",
            "演示业务账号",
            "仅删除演示账号 reqm / dev / qa / biz 及其角色关联（admin 与真实账号不受影响）",
            "删除后这些演示账号无法登录；账号体系、角色、菜单、模板、Skill、模型配置永久保留",
            List.of(
                    "user_role",
                    "users"
            ));

    private final String code;
    private final String name;
    private final String desc;
    private final String risk;
    private final List<String> tables;

    PurgeDomainEnum(String code, String name, String desc, String risk, List<String> tables) {
        this.code = code;
        this.name = name;
        this.desc = desc;
        this.risk = risk;
        this.tables = tables;
    }

    public String getCode() {
        return code;
    }

    public String getName() {
        return name;
    }

    public String getDesc() {
        return desc;
    }

    public String getRisk() {
        return risk;
    }

    /** 该域要清空的真实物理表名（DEMO_ACCOUNT 为白名单行的条件删除，见 DataPurgeService）。 */
    public List<String> getTables() {
        return tables;
    }

    /**
     * 按编码精确查找域（大小写不敏感）。
     *
     * @param code 域编码
     * @return 匹配的域；未找到返回 {@code null}（由调用方决定拒绝策略，绝不静默忽略）
     */
    public static PurgeDomainEnum of(String code) {
        if (code == null) {
            return null;
        }
        String normalized = code.trim().toUpperCase(java.util.Locale.ROOT);
        for (PurgeDomainEnum value : values()) {
            if (value.code.equals(normalized)) {
                return value;
            }
        }
        return null;
    }
}
