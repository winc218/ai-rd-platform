import type { PaginationProps } from 'antd';

/**
 * 全站列表分页统一预设（v1.2 UI 一致性整改）。
 *
 * <p>统一四项，避免各页「大分页 / 小分页」混用：</p>
 * <ul>
 *   <li>尺寸：default（32px，与需求/提测/计划等列表一致；不再随表格 small 变 24px）</li>
 *   <li>每页条数：默认 10，可切 10/20/50/100</li>
 *   <li>总数文案：`第 x-y 条 / 共 N 条`，固定在分页左侧</li>
 *   <li>跳页：显示快速跳转</li>
 * </ul>
 */
export const TABLE_PAGINATION: PaginationProps = {
  size: 'default',
  defaultPageSize: 10,
  showSizeChanger: true,
  pageSizeOptions: ['10', '20', '50', '100'],
  showQuickJumper: true,
  showTotal: (total, range) => `第 ${range[0]}-${range[1]} 条 / 共 ${total} 条`,
};

/**
 * 在统一预设上做局部覆盖（受控分页、自定义总数文案等）。
 *
 * @param overrides AntD 分页属性，覆盖同名预设项
 */
export function tablePagination(overrides: PaginationProps = {}): PaginationProps {
  return { ...TABLE_PAGINATION, ...overrides };
}
