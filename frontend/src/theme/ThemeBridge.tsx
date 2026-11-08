import React, { useEffect } from 'react';
import { theme } from 'antd';

/**
 * 把 AntD 主题 token 映射为壳层 CSS 变量（ARCH-v1.1 §3.2）。
 *
 * <p>壳层 `index.css` 只引用 `--aird-*` 变量，不写死十六进制色值；token 仍以
 * `tokens-B.json` 为唯一来源。</p>
 */
export default function ThemeBridge({ children }: { children: React.ReactNode }) {
  const { token } = theme.useToken();

  useEffect(() => {
    const style = document.documentElement.style;
    style.setProperty('--aird-bg-layout', token.colorBgLayout);
    style.setProperty('--aird-bg-container', token.colorBgContainer);
    style.setProperty('--aird-text', token.colorText);
    style.setProperty('--aird-text-secondary', token.colorTextSecondary);
    style.setProperty('--aird-text-tertiary', token.colorTextTertiary);
    style.setProperty('--aird-border', token.colorBorder);
    style.setProperty('--aird-border-secondary', token.colorBorderSecondary);
    style.setProperty('--aird-primary', token.colorPrimary);
    style.setProperty('--aird-primary-bg', token.colorPrimaryBg);
    style.setProperty('--aird-success', token.colorSuccess);
    style.setProperty('--aird-warning', token.colorWarning);
    style.setProperty('--aird-error', token.colorError);
  }, [token]);

  return <>{children}</>;
}
