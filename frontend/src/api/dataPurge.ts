import client from './client';

/**
 * 数据维护（试用期数据清除）接口。
 *
 * 后端 `DataPurgeController`（`/api/v1/system/data-purge`）全部方法要求 `system:data-purge`
 * 权限点（仅平台管理员）。**执行清除是不可逆操作**，前端只承担「收集确认信息 + 展示回执」，
 * 所有安全校验（确认短语、当前管理员密码、域合法性）均由服务端重新执行。
 */

/** 单表行数明细。 */
export interface PurgeTableVO {
  /** 物理表名 */
  table: string;
  /** 当前行数 */
  rows: number;
  /** 表不存在时后端标记为 true（按 0 行处理） */
  missing?: boolean;
}

/** 单个清理域。 */
export interface PurgeDomainVO {
  code: string;
  name: string;
  desc: string;
  risk: string;
  totalRows: number;
  tables: PurgeTableVO[];
}

/** scope / preview 的统一返回结构。 */
export interface PurgeScopeVO {
  domains: PurgeDomainVO[];
  totalDomains: number;
  totalRows: number;
}

/** 执行回执中单域删除行数。 */
export interface PurgeDomainResultVO {
  code: string;
  name: string;
  deletedRows: number;
}

/** 执行回执。 */
export interface PurgeReceiptVO {
  purgedAt: string;
  operator: string;
  domains: PurgeDomainResultVO[];
  totalDeleted: number;
  backupPath: string | null;
  durationMs: number;
  sequenceReset: boolean;
  seedDisabled: boolean;
  auditNote?: string;
}

/** 演示数据播种封锁状态。 */
export interface SeedGuardVO {
  /** 是否已封锁（app_meta.demo.seed.disabled=true） */
  seedDisabled: boolean;
  /** 配置文件 app.demo.seed-enabled 当前值 */
  seedEnabled: boolean;
  /** 重启后是否还会播种 */
  willSeedOnRestart: boolean;
}

/** 执行清除请求体。 */
export interface PurgeExecutePayload {
  domains: string[];
  confirmPhrase: string;
  password: string;
  backup: boolean;
}

export const dataPurgeApi = {
  /** 各域行数明细（只读）。 */
  scope: () => client.get('/system/data-purge/scope'),
  /** 预演：只统计所选域，不删除。 */
  preview: (domains: string[]) => client.post('/system/data-purge/preview', { domains }),
  /** 执行清除（不可逆）。 */
  execute: (payload: PurgeExecutePayload) => client.post('/system/data-purge/execute', payload),
  /** 恢复演示数据播种（重启后生效）。 */
  restoreSeed: () => client.post('/system/data-purge/restore-seed'),
  /** 当前播种封锁状态。 */
  seedGuard: () => client.get('/system/data-purge/seed-guard'),
};
