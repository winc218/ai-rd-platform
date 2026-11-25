#!/usr/bin/env bash
# ==============================================================================
# check-eol-drift.sh —— 工作区「换行符漂移」检测（只报不拦）
# ------------------------------------------------------------------------------
# 判据来源：git ls-files --eol 真的读工作区文件（不信 stat 缓存），每行三列：
#     <index 换行> <工作区换行> <attr>  TAB  <路径>
# 命中条件（三者同时成立）：
#     1) index 是 i/lf              —— 仓库里存的是 LF
#     2) 工作区是 w/crlf 或 w/mixed —— 被写成了 CRLF 或混合换行
#     3) attr 没有声明 eol=crlf     —— 声明了 eol=crlf 的（*.bat/*.ps1）CRLF 是规定动作，必须排除
#
# 为什么不看 git status（2026-11-25 实测，本仓主检出）：
#   - attr 声明 eol=lf 的文件被写成 CRLF 后，status 一开始会报 ` M`；
#   - 一旦有人 `git add` 过，index 的 stat size 被记成 CRLF 的字节数，此后 status / diff
#     都认为「没变」，而工作区仍是 CRLF；`git checkout --` 与 `git checkout --force` 都还原
#     不回来（只有 rm 再 checkout，或让 git 重新检出，才回 LF）。
#   - 所以 status 的「干净」不等于「工作区与 HEAD 的字节一致」；本脚本补的就是这一格。
#
# 为什么只报不拦（影响已量，2026-11-25，同一 commit 两种检出对比）：
#   - .java 编译出的 .class 一个字节都不差；
#   - Flyway 9.22.3 的 ChecksumCalculator 逐行 readLine() 后算 CRC32，对 CRLF 不敏感
#     （V34__codegen_config.sql：CRLF 1948B 与 LF 1921B 都得 549374678）；
#   - 只有 application.yml / V34.sql 两个 zip 条目的 CRC 不同，归一化后逐字节相同。
#   也就是说它不改变交付物的行为，只让「构建声称干净」与「实际字节」不一致。
#
# 边界（结构上防不了，不写成断言）：
#   - 已经被提交进 index 的 CRLF（i/crlf）不在本判据范围内 —— 那是历史提交问题；
#   - 被 .gitignore 忽略的真源码不会出现在 ls-files 里（与 status 同盲区）。
#
# 用法：
#   bash check-eol-drift.sh [仓库目录]      # 默认本脚本所在目录
# 输出：每行一个漂移路径；无漂移则无输出。
# 退出码：0（含「有漂移」——只报不拦）；不是 git 仓库 2。
# ==============================================================================

set -uo pipefail

ROOT_DIR="${1:-$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)}"

if ! git -C "$ROOT_DIR" rev-parse --git-dir >/dev/null 2>&1; then
  printf 'ERROR 不是 git 仓库，无法判断换行符：%s\n' "$ROOT_DIR" >&2
  exit 2
fi

# 用 -z 而不是普通输出：普通输出会按 core.quotePath 把非 ASCII 路径转义成
#   "docs/\344\270\255..." 这样的八进制串（本仓 .git/config 里恰好设了
#   core.quotePath=false，别的克隆/worktree 不一定），一旦被转义，打印出来的
#   路径既不可读、也没法直接拿去 rm/checkout。-z 下路径原样输出。
#   -z 只把记录分隔符从换行换成 NUL，记录内部的 TAB 分隔符不变，故仍按 TAB 切列。
git -C "$ROOT_DIR" ls-files --eol -z \
  | tr '\0' '\n' \
  | awk -F'\t' '$1 ~ /i\/lf/ && $1 ~ /w\/(crlf|mixed)/ && $1 !~ /eol=crlf/ { print $2 }'

exit 0
