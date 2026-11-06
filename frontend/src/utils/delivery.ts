/**
 * 交付契约（需求级「仓库与交付设定」）前端状态。
 *
 * 说明：后端未持久化「交付契约已确认/重新设定」状态（仅 `POST /repo-links/confirm`
 * 写审计留痕），与原型 V5.0 的 `rl.confirmed` 语义一致。故本状态在**前端持久化**
 * （localStorage，按需求 id 分键），用于「初期设定 → 确认只读 → 重新设定留痕」状态机。
 */

export interface DeliveryContractState {
  /** 是否已确认（确认后只读）。 */
  confirmed: boolean;
  /** 最近一次「重新设定」原因（留痕）。 */
  lastResetReason?: string;
  /** 最近一次「重新设定」操作人（留痕）。 */
  lastResetBy?: string;
  /** 最近一次「重新设定」时间（留痕）。 */
  lastResetAt?: string;
}

const STORE_KEY = 'aird_delivery_contract';

type StoreShape = Record<string, DeliveryContractState>;

function readAll(): StoreShape {
  try {
    return JSON.parse(localStorage.getItem(STORE_KEY) || '{}') as StoreShape;
  } catch {
    return {};
  }
}

function writeAll(store: StoreShape): void {
  localStorage.setItem(STORE_KEY, JSON.stringify(store));
}

/** 读取某需求的交付契约状态（缺省为未确认、可编辑）。 */
export function getDeliveryContract(reqId: number): DeliveryContractState {
  return readAll()[String(reqId)] || { confirmed: false };
}

/** 确认交付设定 → 转只读。 */
export function confirmDeliveryContract(reqId: number): void {
  const store = readAll();
  const prev = store[String(reqId)] || { confirmed: false };
  store[String(reqId)] = { ...prev, confirmed: true };
  writeAll(store);
}

/** 重新设定（已确认 → 可编辑），记录变更原因留痕（只追加不可改）。 */
export function resetDeliveryContract(reqId: number, reason: string, by?: string): void {
  const store = readAll();
  store[String(reqId)] = {
    confirmed: false,
    lastResetReason: reason,
    lastResetBy: by,
    lastResetAt: new Date().toISOString().slice(0, 19).replace('T', ' '),
  };
  writeAll(store);
}

/** 跨仓库统一提交策略（前端本地设定；后端接口未承载时作 UI 语义）。 */
const STRATEGY_KEY = 'aird_delivery_xrepo_strategy';

export function getXrepoStrategy(reqId: number): 'STRICT' | 'INDEPENDENT' {
  try {
    const store = JSON.parse(localStorage.getItem(STRATEGY_KEY) || '{}') as Record<string, string>;
    return store[String(reqId)] === 'INDEPENDENT' ? 'INDEPENDENT' : 'STRICT';
  } catch {
    return 'STRICT';
  }
}

export function setXrepoStrategy(reqId: number, strategy: 'STRICT' | 'INDEPENDENT'): void {
  let store: Record<string, string> = {};
  try {
    store = JSON.parse(localStorage.getItem(STRATEGY_KEY) || '{}');
  } catch {
    store = {};
  }
  store[String(reqId)] = strategy;
  localStorage.setItem(STRATEGY_KEY, JSON.stringify(store));
}
