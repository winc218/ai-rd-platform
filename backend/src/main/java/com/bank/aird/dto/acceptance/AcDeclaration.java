package com.bank.aird.dto.acceptance;

import java.util.List;

/**
 * 验收动作的"表态"（{@code PUT /acs/{id}/accept} 的 body）。设计 §4.3。
 *
 * <p><b>门禁开启时二选一，缺省即 400</b>：要么给 {@code basis[]}（至少 1 条），
 * 要么给 {@code exempt.reason}（声明本条不需要依据）。两类同时给是 400——
 * "既挂依据又声明免证"会让「依据条数 = 0」这条 D 态定义失效。</p>
 *
 * <p><b>门禁关闭时不许带表态</b>：关闭态不采集依据，静默忽略会让人以为存下来了，
 * 所以也是 400（文案点名配置键与开启方法）。空 body / {@code {}} 在关闭态是合法的，
 * 用来兼容既有调用方。</p>
 *
 * @param basis  依据清单（1..20 条；20 是代码级 sanity 上限，不是产品阈值）
 * @param exempt 免证声明（与 {@code basis} 互斥）
 */
public record AcDeclaration(List<BasisInput> basis, ExemptInput exempt) {

    /**
     * 免证声明（D 态）。
     *
     * @param reason 理由：trim 后非空、≤512、不得是 {@code 无} / {@code /} / {@code -} /
     *               {@code n/a} / {@code NA} 这类占位符（PRD §4.1 明文）
     */
    public record ExemptInput(String reason) {
    }

    /** 是否带了任何一类表态（空 body、{@code {}}、两个字段都为 null 都算"没表态"）。 */
    public boolean hasAnyDeclaration() {
        return (basis != null && !basis.isEmpty()) || exempt != null;
    }
}
