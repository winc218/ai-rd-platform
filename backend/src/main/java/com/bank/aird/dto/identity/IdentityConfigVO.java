package com.bank.aird.dto.identity;

import java.time.Instant;
import java.util.List;

/**
 * Git 邮箱后缀白名单视图（{@code GET /api/v1/system/identity-config}）。
 *
 * <p><b>为什么要返回「生效值来源」</b>：白名单有两个来源——库里的运营配置与
 * {@code application.yml} 的默认值，两者可能不一致（例如库里那行读不出来）。只给一个数组的话，
 * 运维无法回答「我现在看到的这份到底是库里的、还是重启后回落的默认」。所以来源、是否成功读库、
 * 以及一句话说明都给出来。</p>
 *
 * <p><b>开关不在本表里</b>：{@code enforceDomain} 是 {@code app.git-identity.enforce-domain}
 * 的<b>生效值</b>，只读——它是部署决策（默认关闭），改它要改部署配置并重启。界面上把这一点写清楚，
 * 比给一个「能点但存不住」的开关诚实。</p>
 *
 * @param enforceDomain            是否启用邮箱后缀校验（开关生效值）
 * @param enforceDomainKey         对应配置键名（运维照着改，不用翻文档）
 * @param allowedDomains           生效的后缀白名单（已归一化：小写、无前导 @）
 * @param allowedDomainsSource     白名单来源：{@code DB}（库里的运营配置）/ {@code YML_DEFAULT}（yml 默认）
 * @param allowedDomainsSourceLabel 来源的中文说明（直接展示）
 * @param loadedFromDb             本次运行是否真的从库里读到了白名单；
 *                                 {@code false} = 库里没有行或读不出来（后者后端有 log.error）
 * @param updatedAt                库里那行的最近保存时间（来源为 DB 时有值）
 * @param updatedBy                库里那行的最近保存人（可空）
 * @param effectiveNote            一句话说明当前生效语义（后端给，前端不自造措辞）
 */
public record IdentityConfigVO(
        boolean enforceDomain,
        String enforceDomainKey,
        List<String> allowedDomains,
        String allowedDomainsSource,
        String allowedDomainsSourceLabel,
        boolean loadedFromDb,
        Instant updatedAt,
        Long updatedBy,
        String effectiveNote) {
}
