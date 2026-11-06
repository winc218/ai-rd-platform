#!/usr/bin/env bash
# ==============================================================================
# 一键同步：把本地改动提交并推送到 GitHub
# ------------------------------------------------------------------------------
# 用途：项目约定「每次代码更新后必须同步」。本脚本把「提交 + 推送 + 校验」
#       收成一条命令，避免改完忘记推。
# 用法：./sync.sh "说明这次改了什么"
#       ./sync.sh            # 无改动时可直接跑，仅推送已有的本地提交
# 退出码：0=已同步或无需同步；1=缺提交说明；2=远程领先需先拉取；3=推送失败
# ==============================================================================
set -u

SCRIPT_DIR="$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)"
cd "$SCRIPT_DIR" 2>/dev/null || exit 1

BRANCH="main"
MSG="${1:-}"

# 未配置身份时兜底（仓库级配置优先，不影响全局）
if [ -z "$(git config --get user.name 2>/dev/null)" ]; then
  git config user.name "winc218"
  git config user.email "winc218@users.noreply.github.com"
fi

# ------------------------------------------------------------------ 1. 提交
if [ -n "$(git status --porcelain)" ]; then
  if [ -z "$MSG" ]; then
    echo "[FAIL] 有未提交的改动，必须提供提交说明" >&2
    echo "       用法：./sync.sh \"说明这次改了什么\"" >&2
    echo "       当前改动：" >&2
    git status --short | head -20 >&2
    exit 1
  fi
  echo "[INFO] 待提交改动："
  git status --short | head -20 | sed 's/^/       /'
  git add -A || exit 3
  git commit -q -m "$MSG" || { echo "[FAIL] 提交失败" >&2; exit 3; }
  echo "[OK]   已提交 $(git log --oneline -1)"
else
  echo "[OK]   工作区无未提交改动"
fi

# ------------------------------------------------- 2. 推送前确认远程没领先
git fetch -q origin "$BRANCH" 2>/dev/null
BEHIND=$(git rev-list --count "HEAD..origin/$BRANCH" 2>/dev/null || echo 0)
if [ "${BEHIND:-0}" -gt 0 ]; then
  echo "[FAIL] 远程有 $BEHIND 个本地没有的提交，直接推会失败或造成分叉" >&2
  echo "       请先执行：git pull --rebase origin $BRANCH" >&2
  exit 2
fi

AHEAD=$(git rev-list --count "origin/$BRANCH..HEAD" 2>/dev/null || echo 0)
if [ "${AHEAD:-0}" -eq 0 ]; then
  echo "[OK]   已与远程一致，无需推送"
  exit 0
fi

# ------------------------------------------------------------------ 3. 推送
echo "[INFO] 推送 $AHEAD 个提交到 origin/$BRANCH …"
if ! git push -q origin "$BRANCH"; then
  echo "[FAIL] 推送失败（检查 SSH 认证：ssh -T git@github.com）" >&2
  exit 3
fi

# -------------------------------------------------------------- 4. 校验结果
LOCAL_SHA=$(git rev-parse HEAD)
REMOTE_SHA=$(git rev-parse "origin/$BRANCH")
if [ "$LOCAL_SHA" = "$REMOTE_SHA" ]; then
  echo "[OK]   同步完成 ${LOCAL_SHA:0:7}"
else
  echo "[WARN] 本地与 origin/$BRANCH 的 SHA 不一致，请人工核对" >&2
fi
