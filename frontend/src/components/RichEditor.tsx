import React, { useEffect, useRef } from 'react';
import { Button, Space } from 'antd';
import {
  BoldOutlined, ItalicOutlined, UnderlineOutlined,
  UnorderedListOutlined, OrderedListOutlined,
} from '@ant-design/icons';

interface Props {
  value: string;
  onChange: (html: string) => void;
  placeholder?: string;
  readOnly?: boolean;
}

/** 简化富文本编辑器（contenteditable + 工具栏；满足 PRD「可简化为 contenteditable 工具栏」）。 */
export default function RichEditor({ value, onChange, placeholder, readOnly }: Props) {
  const ref = useRef<HTMLDivElement>(null);

  useEffect(() => {
    if (ref.current && ref.current.innerHTML !== (value || '')) {
      ref.current.innerHTML = value || '';
    }
    // 仅在外部值变化时同步
    // eslint-disable-next-line react-hooks/exhaustive-deps
  }, [value]);

  const exec = (command: string, arg?: string) => {
    document.execCommand(command, false, arg);
    onChange(ref.current?.innerHTML || '');
  };

  return (
    <div>
      {!readOnly && (
        <div className="rte-toolbar">
          <button type="button" onClick={() => exec('bold')} title="加粗"><BoldOutlined /></button>
          <button type="button" onClick={() => exec('italic')} title="斜体"><ItalicOutlined /></button>
          <button type="button" onClick={() => exec('underline')} title="下划线"><UnderlineOutlined /></button>
          <button type="button" onClick={() => exec('formatBlock', '<h2>')} title="标题">H2</button>
          <button type="button" onClick={() => exec('formatBlock', '<h3>')} title="子标题">H3</button>
          <button type="button" onClick={() => exec('formatBlock', '<p>')} title="正文">正文</button>
          <button type="button" onClick={() => exec('insertUnorderedList')} title="无序列表"><UnorderedListOutlined /></button>
          <button type="button" onClick={() => exec('insertOrderedList')} title="有序列表"><OrderedListOutlined /></button>
          <button type="button" onClick={() => exec('removeFormat')} title="清除格式">清除</button>
        </div>
      )}
      <div
        ref={ref}
        className="rte-area"
        contentEditable={!readOnly}
        data-placeholder={placeholder || '请输入内容…'}
        onInput={() => onChange(ref.current?.innerHTML || '')}
        suppressContentEditableWarning
      />
    </div>
  );
}

export function RichEditorActions({ onSave, saving }: { onSave: () => void; saving?: boolean }) {
  return (
    <Space style={{ marginTop: 8 }}>
      <Button type="primary" size="small" onClick={onSave} loading={saving}>保存内容</Button>
    </Space>
  );
}
