package com.bank.aird.enums;

/**
 * 代码托管平台（对齐 V24 迁移 / {@code repo.provider}）。
 *
 * <p>为什么需要区分：GitLab 与 GitHub 的差异<b>不是配置项而是协议层</b>的——建分支要先取 SHA、
 * 原子提交走 Git Data API、没有 approve 端点。{@code GitLabSyncService} 按平台换客户端，
 * 未接入的能力必须 fail-closed 而不是返回「查不到」（那会被上层当成「没拦住」而放行）。</p>
 *
 * <p><b>兼容性</b>：实体列默认 {@code GITLAB}，存量仓库一行都不用改。本枚举只承担
 * 「入库前归一化」与「给人看的 label」两件事，路由仍按字符串比较（{@code equalsIgnoreCase}），
 * 所以库里已有的小写/历史值不会因为枚举引入而失效。</p>
 */
public enum RepoProvider {

    GITLAB("GitLab"),
    GITHUB("GitHub");

    private final String label;

    RepoProvider(String label) {
        this.label = label;
    }

    public String getLabel() {
        return label;
    }

    /**
     * 归一化用户输入；{@code null}/{@code 空串} 返回 {@code null}（表示「未指定」，由调用方决定默认值）。
     *
     * @throws IllegalArgumentException 取值不在本枚举内
     */
    public static RepoProvider parseOrNull(String raw) {
        if (raw == null || raw.isBlank()) {
            return null;
        }
        String v = raw.trim();
        for (RepoProvider p : values()) {
            if (p.name().equalsIgnoreCase(v)) {
                return p;
            }
        }
        throw new IllegalArgumentException("不支持的仓库托管平台：" + v + "（可选 GITLAB / GITHUB）");
    }

    /** 取 label；未知/空值回退到 {@link #GITLAB} 的 label，与实体默认值保持一致。 */
    public static String labelOf(String provider) {
        try {
            RepoProvider p = parseOrNull(provider);
            return (p == null ? GITLAB : p).getLabel();
        } catch (IllegalArgumentException e) {
            // 历史脏数据不应该让列表接口 500；路由侧同样把未知值按 GITLAB 处理
            return GITLAB.getLabel();
        }
    }
}
