import React, { useEffect, useState } from 'react';
import { Select } from 'antd';
import { repoApi } from '../api/repo';

/**
 * 仓库选择器：加载仓库列表并以下拉展示（`名称（repoKey）`）。
 *
 * <p><b>P1 修复</b>：默认调用低权限接口 <code>GET /repos/options</code>（仅需登录），
 * 避免需求管理员等无 <code>repo:manage</code> 权限角色触发 403 导致下拉为空。
 * 仅当显式需要包含停用仓库（<code>includeDisabled=true</code>）时才回退到需 <code>repo:manage</code>
 * 的 <code>GET /repos</code> 列表接口。</p>
 */
export interface RepoSelectProps {
  value?: number;
  onChange?: (v: number | undefined, repo?: any) => void;
  placeholder?: string;
  style?: React.CSSProperties;
  allowClear?: boolean;
  disabled?: boolean;
  includeDisabled?: boolean;
  /** 已选仓库（回显用，可避免依赖列表加载）。 */
  repos?: any[];
}

export default function RepoSelect({
  value,
  onChange,
  placeholder = '选择仓库',
  style,
  allowClear = true,
  disabled,
  includeDisabled = false,
  repos,
}: RepoSelectProps) {
  const [list, setList] = useState<any[]>(repos || []);

  useEffect(() => {
    if (repos) {
      setList(repos);
      return;
    }
    // 低权限默认走 /repos/options（仅启用仓库）；需要停用仓库时才用需 repo:manage 的 /repos。
    const req = includeDisabled ? repoApi.list() : repoApi.options();
    req
      .then((resp) => setList(resp.data.data || []))
      .catch(() => setList([]));
  }, [repos, includeDisabled]);

  const options = list
    .filter((r) => includeDisabled || r.status !== 'DISABLED')
    .map((r) => ({ value: r.id, label: `${r.name}（${r.repoKey}）`, repo: r }));

  return (
    <Select
      showSearch
      optionFilterProp="label"
      value={value}
      placeholder={placeholder}
      style={style}
      allowClear={allowClear}
      disabled={disabled}
      options={options}
      onChange={(v) => {
        const hit = options.find((o) => o.value === v);
        onChange?.(v as number | undefined, hit?.repo);
      }}
    />
  );
}
