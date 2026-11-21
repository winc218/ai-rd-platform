-- =====================================================================
-- V34: 代码生成系统配置落库（单行表）
--
-- 起因：`CodeGenConfigService.update()` 只改内存里的 @Configuration 字段，没有任何 save。
-- 于是在「系统配置 → 代码生成配置」里改的 GitLab 地址与 mock 开关 **重启即失效**，
-- 静默回到 application.yml 默认（mock=true、endpoint 空）——用户当晚因此把一次 mock 数据
-- 当成了真实数据。配置能在界面上改、却留不住，比不能改更危险：人以为自己配置过了。
--
-- 为什么是 JSON 列而不是几十个列：这些开关还在长（本轮就加过 gitlab 子对象），列式会让
-- 「每加一个开关一条迁移」。代价必须写清楚：**JSON 列无法被 SQL 约束校验**，
-- 因此读取端必须做「缺字段 → 用默认值」的兜底，不能假设字段齐全（见 CodeGenConfigService）。
--
-- 为什么是单行表：这是「一个部署一套生成配置」，不是业务实体。id 固定 1，
-- 由服务层保证；不做自增，避免出现第二行让「读哪一行」变成运气问题。
--
-- 敏感项（gitlab.token / gitlab.webhookSecret）在 config_json 里必须是密文
-- （AES-256-GCM，复用 CredentialCryptoService 的 v1: 格式），库里不允许出现明文。
-- =====================================================================
-- 列类型用 TEXT 而不是 clob：本仓既有迁移（V11 起的 *_json 列）一律用 TEXT，
-- 且存在 MySQL profile（application-mysql.yml）——MySQL 没有 clob 类型，写死 clob
-- 会让 MySQL 部署的迁移直接失败。H2（MODE=MySQL）把 TEXT 映射为 CLOB，语义不变。
create table if not exists codegen_config (
  id          int          primary key,
  config_json text         not null,
  updated_at  timestamp    not null,
  updated_by  bigint
);
