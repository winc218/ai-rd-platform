-- =====================================================================
-- V35: Git 邮箱后缀白名单落库（单行表）
--
-- 起因：`app.git-identity.allowed-domains` 只能靠环境变量 / application.yml，改一次要重启、
-- 还要改部署脚本。内网有多个统一后缀（如 abcbank.com / mail.abcbank.com），运维需要在界面上
-- 直接维护，且改完立刻生效。
--
-- 为什么只存白名单、不存开关：开关是部署决策（`app.git-identity.enforce-domain`，默认关闭），
-- 归属部署配置；白名单是运营数据，归属运行时。把两者塞进一张表会让人以为「界面上能开的开关
-- 已经持久化了」，而实际没有——那正是本仓反复出现的「看起来配置好了、其实没存」。
--
-- 格式：逗号分隔的后缀列表，与 yml 的 `allowed-domains` 同格式（两边可互换、可对照）。
-- 语义说明见 GitIdentityValidator.isDomainAllowed：**后缀匹配**，不是全等。
--
-- 单行表（id 固定 1），写法与 V34 codegen_config 一致。
-- =====================================================================
create table if not exists identity_config (
  id              int        primary key,
  allowed_domains text       not null,
  updated_at      timestamp  not null,
  updated_by      bigint
);
