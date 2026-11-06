import React, { useEffect, useState } from 'react';
import { Select } from 'antd';
import { repoApi } from '../api/repo';

/**
 * 模块选择器：按 `repoId` 加载该仓库模块清单（`modulePath` 精确到模块/包级）。
 * `repoId` 为空时禁用。用于故事级仓库/模块关联。
 */
export interface ModuleSelectProps {
  repoId?: number;
  value?: string;
  onChange?: (v: string | undefined) => void;
  placeholder?: string;
  style?: React.CSSProperties;
  allowClear?: boolean;
  disabled?: boolean;
}

export default function ModuleSelect({
  repoId,
  value,
  onChange,
  placeholder = '选择模块（modulePath）',
  style,
  allowClear = true,
  disabled,
}: ModuleSelectProps) {
  const [list, setList] = useState<any[]>([]);

  useEffect(() => {
    if (!repoId) {
      setList([]);
      return;
    }
    repoApi
      .modules(repoId)
      .then((resp) => setList(resp.data.data || []))
      .catch(() => setList([]));
  }, [repoId]);

  const options = list.map((m) => ({
    value: m.modulePath,
    label: `${m.modulePath}${m.moduleName ? `（${m.moduleName}）` : ''}`,
  }));

  return (
    <Select
      showSearch
      optionFilterProp="label"
      value={value}
      placeholder={placeholder}
      style={style}
      allowClear={allowClear}
      disabled={disabled || !repoId}
      options={options}
      onChange={(v) => onChange?.(v as string | undefined)}
    />
  );
}
