import React, { useEffect, useState } from 'react';
import { Card, Space, Tag } from 'antd';
import { systemConfigApi } from '../api/systemConfig';

/**
 * 平台接入与策略 · 5 张**只读**配置卡（可复用组件）。
 *
 * <p>数据源：`GET /api/v1/system-config`（后端**只读白名单**，敏感项仅返回布尔）。
 * 对应原型「系统管理 → 代码生成配置」页签下的 5 张卡，顺序与原型一致：
 * ① 基础设施接入（外部提供，不自建）→ ② 并发控制 → ③ Webhook 配置 →
 * ④ 向量检索（embedding）· 可插拔 → ⑤ 仓库索引策略。</p>
 *
 * <p>设计约束（刻意不提供编辑能力）：配置以 application.yml / 环境变量为**唯一来源**，
 * 页面只做只读展示，避免「界面值」与「运行值」双写冲突。</p>
 *
 * <p>请求去重：`usePlatformConfig` 使用模块级缓存（cache + 进行中的 Promise），
 * 因此「系统管理 → 代码生成配置」页签反复切换、或多张卡同时在挂载时，
 * 5 张卡只会触发 **1 次** `GET /system-config` 请求（后续直接复用缓存）。</p>
 */

/** 只读提示文案（5 张卡右上角统一）。 */
const READONLY_HINT = '只读 · 修改请改 application.yml / 环境变量';

/** 5 张只读卡的整体说明（供容器与「代码生成配置」页签混排时共用，避免两处文案漂移）。 */
export const PLATFORM_CONFIG_READONLY_NOTICE =
  '平台接入与策略卡为只读展示：配置以 application.yml / 环境变量为唯一来源，页面不提供编辑（避免双写不一致）；如需调整请改配置并重启/重新注入后生效。';

// ==================== 数据：模块级共享缓存 ====================

/** 已解析的配置快照（null 表示请求失败/为空，也视为「已加载」以免反复重试）。 */
let configCache: any = null;
/** 是否已完成过一次加载（成功或失败）。 */
let configLoaded = false;
/** 进行中的请求（并发挂载时共享同一个 Promise，避免重复请求）。 */
let configPromise: Promise<any> | null = null;

/** 仅供测试/调试：清空缓存（页面运行期不调用）。 */
export function resetPlatformConfigCache(): void {
  configCache = null;
  configLoaded = false;
  configPromise = null;
}

/** 触发（或复用）一次配置加载；并发调用共享同一 Promise。 */
function loadPlatformConfig(): Promise<any> {
  if (configLoaded) {
    return Promise.resolve(configCache);
  }
  if (!configPromise) {
    configPromise = systemConfigApi
      .get()
      .then((resp: any) => {
        configCache = resp?.data?.data ?? null;
        return configCache;
      })
      // 读取失败不打断页面：置空并标记「已加载」，避免页签切换时反复重试刷屏
      .catch(() => {
        configCache = null;
        return null;
      })
      .then((data: any) => {
        configLoaded = true;
        configPromise = null;
        return data;
      });
  }
  return configPromise;
}

/**
 * 读取 5 组只读配置（带模块级缓存）。
 *
 * @returns cfg 配置快照（未加载完成时为 null）；loading 是否仍在加载
 */
export function usePlatformConfig(): { cfg: any; loading: boolean } {
  const [cfg, setCfg] = useState<any>(() => (configLoaded ? configCache : null));
  const [loading, setLoading] = useState<boolean>(!configLoaded);

  useEffect(() => {
    let alive = true;
    if (configLoaded) {
      setCfg(configCache);
      setLoading(false);
      return () => {
        alive = false;
      };
    }
    setLoading(true);
    loadPlatformConfig()
      .then((data: any) => {
        if (!alive) return;
        setCfg(data);
        setLoading(false);
      })
      .catch(() => {
        if (!alive) return;
        setCfg(null);
        setLoading(false);
      });
    return () => {
      alive = false;
    };
  }, []);

  return { cfg, loading };
}

// ==================== 只读渲染小工具 ====================

/** 只读配置行：左 label、右 value（值统一走 valueText / boolText 兜底）。 */
function ConfigRows({ items }: { items: Array<{ label: string; value: React.ReactNode }> }) {
  return (
    <div style={{ display: 'flex', flexDirection: 'column', gap: 8 }}>
      {items.map((it) => (
        <div key={it.label} style={{ display: 'flex', alignItems: 'flex-start', fontSize: 13 }}>
          <span style={{ flex: '0 0 176px', width: 176, color: '#5b6b7f' }}>{it.label}</span>
          <span style={{ flex: 1, minWidth: 0, wordBreak: 'break-all' }}>{it.value}</span>
        </div>
      ))}
    </div>
  );
}

/** 文本值：未配置统一显示灰字「未配置」，不显示 null / 空串。 */
function valueText(v: any): React.ReactNode {
  if (v === null || v === undefined || String(v).trim() === '') {
    return <span style={{ color: '#8a9bb0' }}>未配置</span>;
  }
  return <span>{String(v)}</span>;
}

/** 布尔值：以「已配置 / 未配置」（或「已启用 / 未启用」）表达，不显示原始 true / false。 */
function boolText(v: any, yes: string = '已配置', no: string = '未配置'): React.ReactNode {
  return v
    ? <Tag color="green">{yes}</Tag>
    : <span style={{ color: '#8a9bb0' }}>{no}</span>;
}

/** 只读卡右上角标注。 */
function readonlyExtra() {
  return <span style={{ fontSize: 12, color: '#8a9bb0' }}>{READONLY_HINT}</span>;
}

// ==================== 5 张卡（可单独使用，便于按原型顺序编排） ====================

/** 卡片公共入参：配置快照与加载态由父级统一注入（保证只发一次请求）。 */
export interface PlatformCardProps {
  /** 配置快照（`GET /system-config` 的 data）。 */
  cfg: any;
  /** 是否仍在加载（首次加载中显示骨架，避免闪现「未配置」）。 */
  loading?: boolean;
  /** 外层间距等样式（如在其它卡片间混排时传 marginBottom）。 */
  style?: React.CSSProperties;
}

/** ① 基础设施接入（外部提供，不自建）。 */
export function InfrastructureCard({ cfg, loading = false, style }: PlatformCardProps) {
  const infra = cfg?.infrastructure || {};
  const db = infra.database || {};
  const redis = infra.redis || {};
  const obs = infra.obs || {};
  return (
    <Card
      size="small" style={style}
      loading={loading && !cfg} title="基础设施接入（外部提供，不自建）" extra={readonlyExtra()}
    >
      <ConfigRows
        items={[
          { label: '运行环境 Profile', value: valueText(infra.activeProfile) },
          {
            label: '数据库（GoldenDB / MySQL）',
            value: (
              <Space size={8} wrap>
                {valueText(db.type)}
                <code style={{ fontSize: 12 }}>{db.endpoint || '—'}</code>
                {boolText(db.configured, '已接入', '未配置')}
              </Space>
            ),
          },
          {
            label: 'Redis 缓存',
            value: (
              <Space size={8} wrap>
                {boolText(redis.configured, '已接入', '未接入')}
                <span style={{ color: '#5b6b7f' }}>实现：{valueText(redis.cacheType)}</span>
                <code style={{ fontSize: 12 }}>{redis.endpoint || '—'}</code>
              </Space>
            ),
          },
          {
            label: '对象存储（华为 OBS）',
            value: (
              <Space size={8} wrap>
                <span style={{ color: '#5b6b7f' }}>类型：{valueText(obs.storageType)}</span>
                {boolText(obs.configured, '已接入', '未配置')}
                <code style={{ fontSize: 12 }}>{obs.endpoint || '—'}</code>
                {obs.bucket ? <span style={{ color: '#5b6b7f' }}>桶：{obs.bucket}</span> : null}
                {obs.basePath ? <span style={{ color: '#5b6b7f' }}>前缀：{obs.basePath}</span> : null}
              </Space>
            ),
          },
          {
            label: '密钥展示口径',
            value: <span style={{ color: '#8a9bb0' }}>仅展示接入状态与端点，Access Key / Secret Key / 口令一律不在页面回显</span>,
          },
        ]}
      />
    </Card>
  );
}

/** ② 并发控制（架构 §7 · 决策3）。 */
export function ConcurrencyCard({ cfg, loading = false, style }: PlatformCardProps) {
  const concurrency = cfg?.concurrency || {};
  const lockStore = concurrency.lockStore;
  return (
    <Card
      size="small" style={style}
      loading={loading && !cfg} title="并发控制（架构 §7 · 决策3）" extra={readonlyExtra()}
    >
      <ConfigRows
        items={[
          { label: '最大并发数', value: valueText(concurrency.maxConcurrency) },
          { label: '队列容量', value: valueText(concurrency.queueCapacity) },
          {
            label: '锁后端',
            value: (
              <Space size={8} wrap>
                <code style={{ fontSize: 12 }}>{lockStore || '—'}</code>
                {lockStore === 'memory'
                  ? <span style={{ color: '#c88a1a' }}>非分布式锁，仅开发/测试（生产须 redis）</span>
                  : null}
              </Space>
            ),
          },
          { label: '需求级锁 TTL（秒）', value: valueText(concurrency.lockTtlSeconds) },
        ]}
      />
    </Card>
  );
}

/** ③ Webhook 配置（架构 §5.3 增量更新触发）。 */
export function WebhookCard({ cfg, loading = false, style }: PlatformCardProps) {
  const webhook = cfg?.webhook || {};
  return (
    <Card
      size="small" style={style}
      loading={loading && !cfg} title="Webhook 配置（架构 §5.3）" extra={readonlyExtra()}
    >
      <ConfigRows
        items={[
          {
            label: 'Webhook secret',
            // 安全红线：只显示「已配置 / 未配置」，绝不回显 secret 值
            value: boolText(webhook.secretConfigured, '已配置', '未配置'),
          },
          { label: '默认分支', value: valueText(webhook.defaultBranch) },
          {
            label: 'Mock 模式',
            value: boolText(webhook.mock, '已开启（不连真实 GitLab）', '已关闭'),
          },
          { label: 'GitLab 集成', value: boolText(webhook.gitlabEnabled, '已启用', '未启用') },
          { label: 'push 回调路径', value: valueText(webhook.repoWebhookPath) },
          { label: 'MR approve 回调路径', value: valueText(webhook.approveWebhookPath) },
        ]}
      />
    </Card>
  );
}

/** ④ 向量检索（embedding）· 可插拔（架构 §8 · 决策9）。 */
export function VectorRetrievalCard({ cfg, loading = false, style }: PlatformCardProps) {
  const vector = cfg?.vectorRetrieval || {};
  return (
    <Card
      size="small" style={style}
      loading={loading && !cfg} title="向量检索（embedding）· 可插拔" extra={readonlyExtra()}
    >
      <ConfigRows
        items={[
          { label: '检索模式', value: valueText(vector.mode) },
          { label: '检索策略', value: valueText(vector.strategy) },
          { label: 'embedding', value: boolText(vector.embeddingEnabled, '已启用', '未启用') },
          { label: 'embedding 模型', value: valueText(vector.embeddingModel) },
          { label: '检索片段上限 topK', value: valueText(vector.topK) },
          { label: '推测置信度阈值', value: valueText(vector.confidenceThreshold) },
        ]}
      />
    </Card>
  );
}

/**
 * ⑥ Git 身份策略（v1.3：邮箱域校验开关的**生效值**）。
 *
 * <p>为什么要有这张卡：`app.git-identity.enforce-domain` **默认关闭**，关闭意味着平台不再校验
 * 邮箱域。页面上看不到当前取值，运维只能靠猜——`report.self-declared-policy` 已经这么坑过一次
 * （配错静默回落，事后无处可查）。这里把开关、键名、名单与一句话解释一起摆出来。</p>
 *
 * <p>措辞直接取后端的 `note`（唯一文案来源），前端不再自己拼一套；名单也用后端的生效值。</p>
 */
export function GitIdentityPolicyCard({ cfg, loading = false, style }: PlatformCardProps) {
  const policy = cfg?.gitIdentity || {};
  return (
    <Card
      size="small" style={style}
      loading={loading && !cfg}       title="Git 身份策略（黑名单 · 必填口径 · 只读）" extra={readonlyExtra()}
    >
      <ConfigRows
        items={[
          {
            // 与可编辑区块同一套术语：说「启用邮箱后缀校验」，不说「强校验」
            label: '启用邮箱后缀校验',
            value: boolText(policy.enforceDomain, '已启用（黑名单 + 白名单生效）', '未启用（默认，不校验邮箱域）'),
          },
          { label: '配置键（改它需重启）', value: valueText(policy.enforceDomainKey) },
          { label: '允许域白名单', value: (policy.allowedDomains || []).join(', ') || '—' },
          { label: '个人邮箱黑名单', value: (policy.blockedDomains || []).join(', ') || '—' },
          { label: '要求 gitEmailVerified', value: boolText(policy.requireVerified, '是', '否') },
          { label: '说明', value: valueText(policy.note) },
        ]}
      />
    </Card>
  );
}

/** ⑤ 仓库索引策略（架构 §5 三层架构）。 */
export function RepoIndexCard({ cfg, loading = false, style }: PlatformCardProps) {
  const index = cfg?.repoIndex || {};
  return (
    <Card
      size="small" style={style}
      loading={loading && !cfg} title="仓库索引策略（架构 §5 三层架构）" extra={readonlyExtra()}
    >
      <ConfigRows
        items={[
          { label: '单仓库文件数上限', value: valueText(index.maxRepoFiles) },
          { label: '批量解析文件数', value: valueText(index.batchSize) },
          { label: '索引临时目录', value: valueText(index.tmpDir) },
          { label: '索引 Mock 开关', value: boolText(index.mock, '已开启', '已关闭') },
        ]}
      />
    </Card>
  );
}
