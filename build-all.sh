#!/usr/bin/env bash
# ============================================================================
# build-all.sh —— 前后端一体化打包：前端 dist + 后端 fat jar → 单个可运行 jar
# ----------------------------------------------------------------------------
# 作用（一条命令完成，行内最推荐的做法）：
#   1) 前置检查：JDK >= 17（17/21 为基线）、node >= 18、npm、mvn
#   2) 构建前端 → frontend/dist（node_modules 已可用则直接复用；否则 npm ci，失败回退 npm install）
#   3) 打包后端 → backend/target/ai-rd-platform-1.0.0.jar
#      该 jar 内含 frontend/dist（BOOT-INF/classes/static/），
#      java -jar 起来就是完整系统：单进程、单端口 8080，前端后端不再分开部署。
#   4) 产物自检：确认 index.html 与其引用的 assets/*.js|*.css 都真的进了 jar
#      （防止「前端没打进去白屏」或「hash 不匹配导致资源 404」）
#
# 用法：
#   ./build-all.sh                   # 完整构建（前端 + 后端）
#   ./build-all.sh --skip-frontend   # 只打包后端，复用现成的 frontend/dist（只改了后端时最快）
#   ./build-all.sh --help
#
# 说明：任何一步失败立即退出（set -euo pipefail），并给出中文提示，便于行内构建机排障。
# ============================================================================

set -euo pipefail

ROOT_DIR="$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)"
FRONTEND_DIR="$ROOT_DIR/frontend"
BACKEND_DIR="$ROOT_DIR/backend"

info()  { printf '\033[32m[INFO]\033[0m  %s\n' "$*"; }
warn()  { printf '\033[33m[WARN]\033[0m  %s\n' "$*"; }
fail()  { printf '\033[31m[ERROR]\033[0m %s\n' "$*" >&2; exit 1; }

# 自检结果累加器：RUNBOOK 里那句「全部通过」必须是跑出来的，不是写死的。
# 2026-11-25 反例：把自检②③ 整段删掉，bash -n rc=0、自检⓪ 也不报，
#   而 RUNBOOK 仍打印「自检 ⓪①②③ 全过」——文案在替没跑的判据背书。
# 所以：① 每个通过分支登记一枚；② 打印 RUNBOOK 之前断言集合恰好等于 EXPECTED_SELFCHECKS。
SELFCHECK_PASSED=""
EXPECTED_SELFCHECKS="⓪①②③⑤"

# 自检⓪：本脚本自身必须能被 bash 无告警地完整解析。
# 背景 2026-11-25：`done <<EOF` 的终止符未被识别时，bash 只在 stderr 给一句 warning、退出码仍为 0，
#   226 行起的整段代码不执行，构建却照常打印「已自检通过」。产物自检 ①②③ 都在那之后，一条都跑不到。
# 这一条必须放在最前面：它检查的是「后面的代码会不会根本不执行」，其余自检只能检查「执行到之后对不对」。
# 判据是两条，方向不同、不能互相替代：
#   ① 退出码必须为 0（语法错误时是 2）—— 覆盖「脚本根本跑不到底」；
#   ② stderr 里不允许有 here-document 告警 —— 这一类的退出码恰好是 0，只有第 ① 条会漏掉它。
SELF_SYNTAX_RC=0
SELF_SYNTAX_MSG="$(bash -n "${BASH_SOURCE[0]}" 2>&1)" || SELF_SYNTAX_RC=$?
if [ "$SELF_SYNTAX_RC" -ne 0 ]; then
  fail "自检失败⓪：脚本自身语法检查不通过（bash -n 退出码 $SELF_SYNTAX_RC），构建不能继续。
       bash -n 输出：$SELF_SYNTAX_MSG"
fi
case "$SELF_SYNTAX_MSG" in
  *here-document*)
    fail "自检失败⓪：脚本存在未闭合的 here-document（bash 只给 warning、退出码仍为 0，其后整段代码不会执行）。
       排查：bash -n build-all.sh 2>&1 | grep here-document 看具体行号；确认 <<EOF / <<RUNBOOK 终止符顶格且拼写一致。" ;;
esac
SELFCHECK_PASSED="${SELFCHECK_PASSED}⓪"

# 打印本脚本头部注释（shebang 之后、到收尾分隔线之前），避免写死行号导致维护漂移
usage() { sed -n '2,/^# =\{10,\}$/p' "${BASH_SOURCE[0]}" | sed 's/^# \{0,1\}//' | sed '$d'; }

# ---------------------------------------------------------------------------
# 0. 参数解析
# ---------------------------------------------------------------------------
# SKIP_FRONTEND=1：跳过「安装前端依赖 + npm run build」，直接用现成的 frontend/dist。
# 适用于「本次只改了后端代码」的场景，可省掉 20~60 秒的前端构建。
SKIP_FRONTEND=0
while [ $# -gt 0 ]; do
  case "$1" in
    --skip-frontend) SKIP_FRONTEND=1; shift ;;
    --help|-h)       usage; exit 0 ;;
    *)               fail "未知参数：$1（可用 --skip-frontend / --help）" ;;
  esac
done

info "工程根目录：$ROOT_DIR"

# ---------------------------------------------------------------------------
# 1. 环境检查
# ---------------------------------------------------------------------------
command -v java >/dev/null 2>&1 || fail "未找到 java，请先安装 JDK 17 或 JDK 21，并把 \$JAVA_HOME/bin 加入 PATH。"
command -v mvn  >/dev/null 2>&1 || fail "未找到 mvn，请先安装 Maven 3.8+ 并把 bin 目录加入 PATH。"

JAVA_VERSION_RAW="$(java -version 2>&1 | head -n 1)"
JAVA_VER="$(printf '%s' "$JAVA_VERSION_RAW" | sed -E 's/.*version "([^"]+)".*/\1/')"
# 兼容 1.8.0_xxx 与 17.0.9 / 21 / 20.0.2 两种版本号风格
JAVA_MAJOR="$(printf '%s' "$JAVA_VER" | awk -F'[._-]' '{ if ($1 == "1") print $2; else print $1 }')"

case "$JAVA_MAJOR" in
  ''|*[!0-9]*) fail "无法识别 JDK 版本：$JAVA_VERSION_RAW。请切换到 JDK 17 或 JDK 21。" ;;
esac

if [ "$JAVA_MAJOR" -lt 17 ]; then
  fail "当前 JDK 版本为 $JAVA_MAJOR（$JAVA_VER），本项目要求 JDK 17 或 JDK 21。请切换 JAVA_HOME 后重试（例：export JAVA_HOME=\$(/usr/libexec/java_home -v 17)）。"
elif [ "$JAVA_MAJOR" -ne 17 ] && [ "$JAVA_MAJOR" -ne 21 ]; then
  warn "当前 JDK 版本为 $JAVA_MAJOR（$JAVA_VER），建议使用 JDK 17 或 JDK 21（行内生产基线）。构建将继续。"
fi

if [ "$SKIP_FRONTEND" = "1" ]; then
  # 跳过前端构建时不需要 node/npm，但必须已经有可用的 dist，否则打出来的 jar 是白屏
  [ -f "$FRONTEND_DIR/dist/index.html" ] \
    || fail "已指定 --skip-frontend，但 $FRONTEND_DIR/dist/index.html 不存在。
       请先执行一次完整构建：./build-all.sh"
  info "环境检查通过：JDK $JAVA_VER / $(mvn -v | head -n 1)（--skip-frontend：复用现成 frontend/dist）"
else
  command -v node >/dev/null 2>&1 || fail "未找到 node，请先安装 Node.js 18+（前端构建必需）。"
  command -v npm  >/dev/null 2>&1 || fail "未找到 npm，请确认 Node.js 安装完整。"

  NODE_MAJOR="$(node -v | sed -E 's/^v([0-9]+).*/\1/')"
  if [ "${NODE_MAJOR:-0}" -lt 18 ]; then
    fail "当前 Node.js 版本为 $(node -v)，Vite 5 需要 Node.js 18+，请升级后重试。"
  fi
  info "环境检查通过：JDK $JAVA_VER / Node $(node -v) / npm $(npm -v) / $(mvn -v | head -n 1)"
fi

# ---------------------------------------------------------------------------
# 1.5 工作树校验（分层：源码类硬 fail，其余只 warn）
# ---------------------------------------------------------------------------
# 背景 2026-11-25：两次「脏树进构建」。11:31 那次把未提交的 CodeGenModePanel.tsx 等 3 个源码文件
#   打进了 dist 和 jar —— 构建报绿，产物却是「任何一次提交里都不存在的东西」，还覆盖了干净产物。
#   而它自己查不出来：自检 ①②③ 验的是「jar 与 frontend/dist 一致」，两边都脏时它们一致地错。
# 分层理由（产品经理 2026-11-25 拍板）：源码类路径一脏，产物就不再对应任何一次提交，必须拦住；
#   而 docs/ 脏是常态（多个会话同时改文档），一刀切硬 fail 会逼人绕过 —— 判据一旦逼人绕过，比没有更糟。
# 用全量 --porcelain 而不是 -uno：未跟踪的新源码文件也必须被看见，漏掉它们比现在更糟。
# 不设 --allow-dirty 之类的口子：本脚本是交付路径（它做产物自检、打印可交付的 RUNBOOK 说明），
#   脏树产物本来就不该走这条路。只想本地试跑请直接用 mvn 打包，不要用 build-all.sh。
# 本校验**不**登记进 EXPECTED_SELFCHECKS（自检④）：④ 守的是 RUNBOOK 那句「自检 ⓪①②③ 全过」，
#   而本条不产出「通过」字样进那句话，它只有「拦住」与「放行」两种结果。
#
# 构建基线（2026-11-25 产品经理拍板，三条缺一不可）：
#   ① HEAD + 工作树状态 —— 说清「这次构建跑在什么代码上」；
#   ② 产物 sha256 进 RUNBOOK —— 说清「交付出去的是哪一份字节」（中间那屏会被滚掉，
#      只有 RUNBOOK 是别人会复制的东西）；
#   ③ 整包 md5/sha256 只标识「这一份」，**不能**当「两次构建是否等价」的判据 ——
#      同一 commit 打三次 md5 全不同（fb58c1b3… / 22c25d38… / de2ced59…，字节数都是
#      99,326,262，entry 级 CRC 差异 0），差异只来自 zip 条目的时间戳。
#   为什么「HEAD + 干净」还不够：2026-11-25 实测 8080 那个 jar（构建时 PRE_HEAD=a3044f9、
#      PRE_STATUS=[ ] 即干净），jar 内 BOOT-INF/classes 下 46 个非 .class entry 里，
#      2 个字节不等于 HEAD（application.yml 19683B/307 个 CRLF、V34.sql 1948B/27 个 CRLF，
#      HEAD 侧分别是 19376B/0 与 1921B/0），归一化后逐字节相同。
#      功能等价、字节不等价 —— 所以「干净」这句话必须配产物指纹才完整。
BUILD_HEAD="(非 git 仓库)"
BUILD_STATUS="(无法判断)"
if git -C "$ROOT_DIR" rev-parse --git-dir >/dev/null 2>&1; then
  # 必须用 -z：`status --porcelain` 对带空格/非 ASCII 的路径会加双引号并转义
  #   （实测 `?? "frontend/src/a b.tsx"`），那样 `case frontend/src/*` 匹配不上，
  #   源码文件会被归进「非源码」而**静默放行**，还报「源码类路径干净」——比不报更糟。
  #   -z 下 git 不加引号，路径原样输出。
  # -z 的格式与普通模式差一处：重命名/复制（R/C）会紧跟一条**只有原路径、没有状态前缀**的记录，
  #   必须成对消费，否则那条原路径会被当成一条畸形状态行。
  # 必须再加 -uall：默认的 `-unormal` 会把「整目录都未跟踪」折叠成一行目录名
  #   （实测 `?? frontend/` 而不是 `?? frontend/src/a.tsx`），于是 `frontend/src/*` 匹配不上、
  #   又是一次静默放行。同一个洞的第二种外形（2026-11-25 12:33 实测复现）：
  #     仓库里 frontend/ 从未被跟踪 + 新建 frontend/src/a.tsx → 默认判据 RC=0「工作树干净」，
  #     -uall 下变成 `?? frontend/src/a.tsx` → 拦住；新增 Maven 模块目录 `newmodule/pom.xml` 同理。
  #   -uall 会列到文件级，代价实测可忽略（真仓库 3 轮：plain 0.05s / -uall -z 0.05–0.06s）。
  # 关键：原来这里写的是 `... | tr '\0' '\n' || true`，那个 || true 挂在**整条管道**上，
  #   把 git 自己的失败一并吞掉，于是「查不到」和「没有改动」在下面长得一模一样（都是空串）
  #   → 判「工作树干净」。这是 fail-open：.git/index 损坏（`index file smaller than expected`，
  #   多会话同时动 git 时常发生）时 git status rc=128、输出为空，而工作区可能正躺着没提交的源码。
  #   实测（2026-11-26 夹具）：脏源码 + 正常 index → 拦住 rc=1；
  #   同一夹具只把 index 弄坏 → 打印「工作树校验通过：工作树干净」并按干净放行。
  #   修法：把 git 的退出码单独取出来（不能简单删掉 || true，那样 set -e 会直接终止，
  #   报的是 git 的原始 fatal、看不出是哪一步），先判 rc 再决定信不信这次输出。
  if DIRTY_RAW="$(git -C "$ROOT_DIR" status --porcelain -uall -z 2>/dev/null | tr '\0' '\n')"; then
    DIRTY_RC=0
  else
    DIRTY_RC=$?
  fi
  if [ "$DIRTY_RC" != "0" ]; then
    fail "工作树校验失败：git status 本身失败（退出码 $DIRTY_RC），无法判断工作区是否干净。
       常见原因：.git/index 损坏（报 index file smaller than expected）、index.lock 残留、
       或两个会话同时动 git。多会话并行是这台机器的常态，所以这条必须 fail-closed：
       先跑 git status 看原始报错，修复（必要时删 .git/index 再 git reset）后重跑构建。
       为什么不能当成「干净」放过：查不到 ≠ 没有改动，实测脏源码会被这样静默打进 jar。"
  fi
  DIRTY_ROWS=""   # 每行：<状态码> TAB <路径> [TAB <原路径>]
  DIRTY_SRC=""
  DIRTY_REST=""
  if [ -n "$DIRTY_RAW" ]; then
    st_want_old=0
    st_pend_status=""
    st_pend_to=""
    while IFS= read -r st_line; do
      [ -z "$st_line" ] && continue
      if [ "$st_want_old" = "1" ]; then
        DIRTY_ROWS="${DIRTY_ROWS}${st_pend_status}"$'\t'"${st_pend_to}"$'\t'"${st_line}"$'\n'
        st_want_old=0
        continue
      fi
      st_status="${st_line:0:2}"
      st_path="${st_line:3}"
      case "$st_status" in
        R*|?R|C*|?C)
          st_pend_status="$st_status"; st_pend_to="$st_path"; st_want_old=1 ;;
        *)
          DIRTY_ROWS="${DIRTY_ROWS}${st_status}"$'\t'"${st_path}"$'\n' ;;
      esac
    done <<< "$DIRTY_RAW"

    while IFS=$'\t' read -r st_status st_p1 st_p2; do
      [ -z "$st_status" ] && continue
      is_src=0
      for st_p in "$st_p1" "$st_p2"; do
        [ -z "$st_p" ] && continue
        case "$st_p" in
          backend/src/*|frontend/src/*|frontend/scripts/*) is_src=1 ;;
          pom.xml|*/pom.xml|package.json|*/package.json) is_src=1 ;;
        esac
      done
      st_disp="${st_status} ${st_p1}"
      [ -n "$st_p2" ] && st_disp="${st_status} ${st_p1}  <-  ${st_p2}"
      if [ "$is_src" = "1" ]; then
        DIRTY_SRC="${DIRTY_SRC}  ${st_disp}"$'\n'
      else
        DIRTY_REST="${DIRTY_REST}  ${st_disp}"$'\n'
      fi
    done <<< "$DIRTY_ROWS"
  fi

  if [ -n "$DIRTY_SRC" ]; then
    printf '工作树校验：被拦下的源码类路径（逐条）：\n%s' "$DIRTY_SRC" >&2
    fail "工作树校验失败：源码类路径有未提交改动，产物将不对应任何一次提交，不能交付。
       处理：先提交或 stash 这些改动再构建；只想本地试跑请直接用 mvn 打包。
       注：自检 ①②③ 抓不到这一类 —— 它们验的是「jar 与 frontend/dist 一致」，两边都脏时会一致地错。"
  elif [ -n "$DIRTY_REST" ]; then
    warn "工作树校验：源码类路径干净；以下非源码改动只提醒、不阻断（docs/ 脏是常态）："
    printf '%s' "$DIRTY_REST"
    info "工作树校验通过：源码类路径（backend/src、frontend/src、frontend/scripts、pom.xml、package.json）无未提交改动"
  else
    info "工作树校验通过：工作树干净"
  fi

  # ── 1.5b 换行符漂移（只提醒、不阻断）──────────────────────────────────────
  # 这是 git status 结构性看不见的一类「工作区与 index 字节不一致」：
  #   文件被写成 CRLF 时 status 一开始会报 ` M`；但一旦有人 `git add` 过，
  #   index 的 stat size 就被记成 CRLF 的字节数，此后 status / diff 都认为没变，
  #   而工作区仍是 CRLF。`git checkout --` 与 `checkout --force` 都还原不回来
  #   （实测：只有 rm 再 checkout 才回 LF）。所以「status 干净」≠「字节等于 HEAD」。
  # 判据用 ls-files --eol：它真的读工作区文件，不信 stat 缓存。
  # 必须加 -z：普通输出会按 core.quotePath 把非 ASCII 路径转义成八进制串
  #   （本仓 .git/config 恰好设了 core.quotePath=false，别的克隆不一定），
  #   转义后的路径打印出来不可读、也没法直接拿去 rm/checkout。
  #   -z 只换记录分隔符，记录内部仍是 TAB 分列。
  # 为什么只提醒不阻断（2026-11-25 实测，同一 commit 两种检出对比）：
  #   .java 编译出的 .class 字节完全相同；Flyway 9.22.3 的 ChecksumCalculator 逐行
  #   readLine() 后算 CRC32，对 CRLF 不敏感（V34 CRLF 1948B 与 LF 1921B 都得 549374678）。
  #   它不改变交付物行为，只是让「干净」这句话与「字节等于 HEAD」不一致。
  # 注意：这一段自己的语义是「只提醒、不阻断」，所以它**不能**因为 git 失败就终止构建
  #   （set -e 下，赋值里的命令替换失败会直接退出 —— 那等于把「只提醒」变成「硬阻断」，
  #   而且死在一个与本段无关的 index 损坏上，报错还看不出是谁的问题）。
  #   但也不能把失败当成「没有漂移」——那是另一种 fail-open，只是没人看得见。
  #   做法：取 rc，失败时明确打一句 warn 说这次没查成，然后继续构建。
  if EOL_DRIFT="$(git -C "$ROOT_DIR" ls-files --eol -z 2>/dev/null \
    | tr '\0' '\n' \
    | awk -F'\t' '$1 ~ /i\/lf/ && $1 ~ /w\/(crlf|mixed)/ && $1 !~ /eol=crlf/ { print $2 }')"; then
    EOL_RC=0
  else
    EOL_RC=$?
  fi
  if [ "$EOL_RC" != "0" ]; then
    warn "工作树校验：换行符漂移检查未完成（git ls-files 退出码 $EOL_RC），本项跳过、不阻断构建。"
    EOL_DRIFT=""
  fi
  if [ -n "$EOL_DRIFT" ]; then
    EOL_TOTAL="$(printf '%s\n' "$EOL_DRIFT" | wc -l | tr -d ' ')"
    # 会进产物的子集单独计数：真正影响交付物的只有这几处，其余（docs/）与产物无关。
    EOL_PROD="$(printf '%s\n' "$EOL_DRIFT" | grep -cE '^(backend/src/main/|frontend/src/|frontend/scripts/|pom\.xml|package\.json)' || true)"
    warn "工作树校验：另有 $EOL_TOTAL 个工作区文件是 CRLF/混合换行，而仓库里存的是 LF（只提醒、不阻断；其中会进产物的 $EOL_PROD 个）"
    printf '%s\n' "$EOL_DRIFT" | awk 'NR<=10 { print "      " $0 }'
    if [ "$EOL_TOTAL" -gt 10 ]; then
      info "  …其余 $((EOL_TOTAL - 10)) 条用 bash check-eol-drift.sh 列全（该脚本只报不拦，退出码恒 0）"
    fi
    info "  不阻断的依据：.class 字节完全相同；Flyway 9.22.3 的 checksum 对 CRLF 不敏感（V34 两种换行均 549374678）"
  fi

  # 构建基线①：把「这次构建跑在什么代码上」打出来。
  # 用 -C "$ROOT_DIR" 而不是依赖当前目录：本脚本中途会 cd 进 frontend/、backend/。
  # git rev-parse 在非 git 目录 rc=128 且往 stderr 打 fatal: —— 这里在已经确认是
  #   git 仓库的分支内，所以不会出现；外面那层 else 已把 BUILD_HEAD 置成占位文案。
  BUILD_HEAD="$(git -C "$ROOT_DIR" rev-parse --short HEAD 2>/dev/null || echo '(未知)')"
  # 这里只做「打一句给人看的状态」，不承担拦截职责（拦截在 1.5 段已经做过、且是 fail-closed）。
  # 但它在 set -e 下同样不能裸奔：git status 失败会让赋值以 128 终止整个构建，
  #   而这一步的位置已经在构建基线打印之前，报错会看不出是哪一段出的问题。
  if DIRTY_COUNT="$(git -C "$ROOT_DIR" status --porcelain -uall 2>/dev/null | wc -l | tr -d ' ')"; then
    :
  else
    DIRTY_COUNT="?"
    warn "构建基线：git status 无法执行，工作树状态未知（1.5 段的拦截已独立判定过）。"
  fi
  if [ "$DIRTY_COUNT" = "0" ]; then
    BUILD_STATUS="干净"
  else
    BUILD_STATUS="有 $DIRTY_COUNT 处未提交改动（源码类见上；本构建仅用于本地试跑，不可作为交付物）"
  fi
  info "构建基线：HEAD ${BUILD_HEAD} / 工作树 ${BUILD_STATUS}"
else
  warn "工作树校验：$ROOT_DIR 不是 git 仓库，跳过（无法判断产物对应哪次提交）"
fi

# ---------------------------------------------------------------------------
# 2. 构建前端 → frontend/dist
# ---------------------------------------------------------------------------
if [ "$SKIP_FRONTEND" = "1" ]; then
  warn "========== [1/3] 跳过前端构建（--skip-frontend），复用 $FRONTEND_DIR/dist =========="
else
  info "========== [1/3] 构建前端（依赖安装 && npm run build）=========="
  cd "$FRONTEND_DIR"

  # 兼容性处理：本工程早期用过 pnpm（现已统一为 npm + package-lock.json）。
  # 若 node_modules 是 pnpm 装的（存在 .pnpm 目录 / .modules.yaml），npm 的依赖树算法
  # 无法复用该结构，会报 "Cannot read properties of null (reading 'matches')"。
  # 此目录可由 lock 完整重建，直接清理后重装。
  if [ -d "$FRONTEND_DIR/node_modules/.pnpm" ] || [ -f "$FRONTEND_DIR/node_modules/.modules.yaml" ]; then
    warn "检测到 pnpm 安装的 node_modules，npm 无法复用该结构，正在清理后重新安装……"
    rm -rf "$FRONTEND_DIR/node_modules"
  fi

  # --include=dev：vite/typescript/@vitejs 均在 devDependencies，缺了无法构建（npm 7+ 默认跳过 dev）
  #
  # 前置保护（P2-9）：npm ci 会「先删 node_modules 再装」。在完全离线、只靠预置
  # node_modules 的机器上，一旦 registry / 本地缓存不可达，npm ci 会把原本可用的依赖弄没。
  # 因此先判断「node_modules 已存在且依赖树自洽（npm ls --depth=0 exit 0）」→ 直接复用，
  # 只有不满足时才走 npm ci → 失败回退 npm install。
  REUSE_DEPS=0
  if [ -d "$FRONTEND_DIR/node_modules" ] && npm ls --depth=0 >/dev/null 2>&1; then
    REUSE_DEPS=1
    info "检测到可用的 node_modules 且 npm ls --depth=0 通过，复用已有依赖（跳过安装）"
  fi

  if [ "$REUSE_DEPS" = "1" ]; then
    info "复用已有依赖，跳过 npm ci / npm install"
  elif [ -f package-lock.json ]; then
    # 优先 npm ci：严格按 package-lock.json 安装，版本可复现、速度更快；
    # 若 lock 与 package.json 不同步（改过依赖却没提交 lock），自动回退 npm install 重建。
    info "使用 npm ci 按 package-lock.json 精确安装依赖"
    if ! npm ci --include=dev --no-audit --no-fund; then
      warn "npm ci 失败（lock 可能与 package.json 不同步），回退 npm install 重新解析……"
      npm install --include=dev --no-audit --no-fund \
        || fail "依赖安装失败：请检查 npm registry 是否可达（行内可配置 https://nexus.xxx/repository/npm-public/）。"
    fi
  else
    npm install --include=dev --no-audit --no-fund \
      || fail "依赖安装失败：请检查 npm registry 是否可达（行内可配置 https://nexus.xxx/repository/npm-public/）。"
  fi

  # Windows 兜底：esbuild 的**可执行文件所在路径**被拦截时，它会删不掉自己的临时文件，
  # 报 `[vite:esbuild-transpile] remove ...: Access is denied`，构建必红。
  #
  # 已排除的因素（2026-11-15 实测）：版本差异（同一份 sha256 的 esbuild.exe 换个目录
  # 就恢复正常）、二进制损坏（sha256 与全新安装一致）、临时目录不可写（换 AppData /
  # 工作区 / 仓库内三处均红）、沙箱（关闭后同样红）。真正相关的只有一件事：
  # 从仓库所在路径（实测是 `Documents/...`）启动的 esbuild 子进程无法删除 %TEMP% 下的文件。
  #
  # 兜底只改「从哪运行」：把同一份二进制复制到仓库外的 %LOCALAPPDATA%\aird-build，
  # 再用 ESBUILD_BINARY_PATH 指过去。不改版本、不改代码、不动仓库位置。
  # 正常机器上第一次 `npm run build` 就过，这里根本不会执行。
  esbuild_retry_outside_repo() {
    case "$(uname -s)" in
      MINGW*|MSYS*|CYGWIN*) ;;
      *) return 1 ;;
    esac
    # 用户已显式指定就不覆盖：那是他的选择，脚本不替人做主
    [ -n "${ESBUILD_BINARY_PATH:-}" ] && return 1
    local src="$FRONTEND_DIR/node_modules/@esbuild/win32-x64/esbuild.exe"
    [ -f "$src" ] || return 1
    local base="${LOCALAPPDATA:-}" dest_dir dest_win
    [ -n "$base" ] || return 1
    case "$base" in
      *:*) base="$(cygpath -u "$base" 2>/dev/null || return 1)" ;;
    esac
    dest_dir="$base/aird-build"
    mkdir -p "$dest_dir" || return 1
    cp -f "$src" "$dest_dir/esbuild.exe" || return 1
    dest_win="$(cygpath -w "$dest_dir/esbuild.exe" 2>/dev/null || printf '%s' "$dest_dir/esbuild.exe")"
    warn "esbuild 临时文件被路径拦截（Windows 已知问题）。改用仓库外副本重试：$dest_win"
    ESBUILD_BINARY_PATH="$dest_win" npm run build
  }

  npm run build || esbuild_retry_outside_repo \
    || fail "前端构建（npm run build）失败：请查看上方 vite 报错（常见为 TS 类型错误）。"

  [ -f "$FRONTEND_DIR/dist/index.html" ] || fail "前端构建产物缺失：$FRONTEND_DIR/dist/index.html 不存在。"
  info "前端产物就绪：$FRONTEND_DIR/dist"
fi

# ---------------------------------------------------------------------------
# 3. 打包后端（默认路径：maven-resources-plugin 把 ../frontend/dist 拷进 jar）
# ---------------------------------------------------------------------------
info "========== [2/3] 打包后端（mvn clean package -DskipTests）=========="
cd "$BACKEND_DIR"

mvn clean package -DskipTests \
  || fail "后端打包失败：请查看上方 Maven 报错（若为依赖下载失败，请检查行内 Maven 私服配置）。"

# ---------------------------------------------------------------------------
# 4. 产物自检（关键：防止交付一个白屏包）
# ---------------------------------------------------------------------------
info "========== [3/3] 产物自检 =========="

JAR_PATH="$(ls -1 "$BACKEND_DIR"/target/*.jar 2>/dev/null | grep -v '\.original$' | head -n 1 || true)"
[ -n "${JAR_PATH:-}" ] || fail "未找到打包产物：$BACKEND_DIR/target/*.jar 不存在。"

JAR_SIZE_BYTES="$(wc -c < "$JAR_PATH" | tr -d ' ')"
JAR_SIZE_HUMAN="$(du -h "$JAR_PATH" | cut -f1)"
# 产物指纹：sha256 只标识「这一份字节」，不能用于「两次构建是否等价」（见 1.5 段注释③）。
# sha256sum 在 Git for Windows / MSYS 里都有；万一没有就降级为「(不可用)」而不是让构建失败。
# 注意：本脚本开头是 set -euo pipefail，赋值里的命令替换一旦失败会直接终止脚本，
# 走不到下一行的兜底。所以必须在这里就地 || true，否则「降级」是死代码：
# 包已经打好、RUNBOOK 还没打印就死掉，是最坏的一种死法。
JAR_SHA256="$(sha256sum "$JAR_PATH" 2>/dev/null | awk '{print $1}' || true)"
[ -n "$JAR_SHA256" ] || JAR_SHA256="(sha256sum 不可用)"

info "打包完成 ✔"
info "产物路径：$JAR_PATH"
info "产物体积：$JAR_SIZE_HUMAN（$JAR_SIZE_BYTES 字节）"

command -v jar >/dev/null 2>&1 || fail "未找到 jar 命令（JDK 自带），无法自检产物，请把 \$JAVA_HOME/bin 加入 PATH。"

# 一次性把 jar 条目列表落到临时文件，避免后续多次读 jar（大 jar 反复解压索引很慢）
JAR_ENTRIES="$(mktemp)"
trap 'rm -f "$JAR_ENTRIES"' EXIT
jar tf "$JAR_PATH" | tr -d '\r' > "$JAR_ENTRIES"

# 自检①：前端首页是否进了 jar
if grep -q 'BOOT-INF/classes/static/index.html' "$JAR_ENTRIES"; then
  info "自检通过①：jar 内已包含 BOOT-INF/classes/static/index.html"
  SELFCHECK_PASSED="${SELFCHECK_PASSED}①"
else
  fail "自检失败①：前端产物未进入 jar，请检查 frontend/dist 是否构建成功。
       排查：① 确认 $FRONTEND_DIR/dist/index.html 存在；
             ② 确认 mvn 执行时未加 -Dskip.frontend.copy=true；
             ③ 不要用 mvn package（不加 clean）复用旧的 target/classes。"
fi

# 自检②：index.html 里引用的带 hash 的 assets 文件名是否也都在 jar 内。
# 作用：防止「index.html 是新的、assets 是旧的」这类 hash 不匹配 —— 页面能打开但 JS/CSS 全 404，表现为白屏。
ASSET_MISSING=0
ASSET_COUNT=0
while IFS= read -r asset_ref; do
  [ -z "$asset_ref" ] && continue
  ASSET_COUNT=$((ASSET_COUNT + 1))
  if ! grep -q "BOOT-INF/classes/static/$asset_ref" "$JAR_ENTRIES"; then
    ASSET_MISSING=$((ASSET_MISSING + 1))
    warn "jar 内缺少 index.html 引用的资源：$asset_ref"
  fi
done < <(grep -oE 'assets/[A-Za-z0-9._-]+\.(js|css)' "$FRONTEND_DIR/dist/index.html" | sort -u)

if [ "$ASSET_COUNT" -eq 0 ]; then
  # 2026-11-25 改为 fail：这里原来是 warn + 继续（fail-open）。
  # 后果实测：index.html 里零个 assets 引用时，自检② 跳过、自检③ 的分子分母都「有 1 个 js」而判通过，
  # 构建照常打印「已自检通过」、EXIT=0 —— 而这样的页面加载时一行 JS 都不会执行。
  # 自检② 的语义是「引用必须在 jar 内」，前件为空时它不可能成立，所以这里不能算通过。
  fail "自检失败②：index.html 中没有解析到任何 assets/*.js|*.css 引用，hash 一致性无从校验（判据前置条件缺失，不是通过）。
       处理：确认 frontend/dist/index.html 是真实的 vite 产物（应含 <script type=\"module\" src=\"/assets/index-*.js\">）；
             若前端采用了内联脚本等其它形态，请改本判据，不要让它静默跳过。"
elif [ "$ASSET_MISSING" -gt 0 ]; then
  fail "自检失败②：index.html 引用的 $ASSET_MISSING 个资源在 jar 内不存在（hash 不匹配会导致白屏）。
       处理：执行 mvn clean 后重新完整打包（./build-all.sh），不要复用旧的 target/classes。"
else
  info "自检通过②：index.html 引用的 $ASSET_COUNT 个 assets 资源均已在 jar 内（hash 一致）"
  SELFCHECK_PASSED="${SELFCHECK_PASSED}②"
fi

# 自检③：jar 内 assets 的数量是否与 frontend/dist 一致（查「多余」与「缺失」两个方向）。
# 作用：自检②只查「index.html 引用的那几个在不在」，查不出「jar 里还躺着上一版的旧 bundle」。
# 新旧并存时 index.html 引用的是新的、文件也在，自检②全绿；但多的那个旧文件永远不会被人发现，
# 而它一旦被某处按旧名引用就是 404。只有数量对账能发现这一类。
# 前件：dist/assets 必须存在。缺了就是「读不到」，不是「真的是 0 个」——
# 没有这一条时 find 报错被 2>/dev/null 吃掉、wc -l 给 0，脚本会反过来指控 jar「多了一个」。
if [ ! -d "$FRONTEND_DIR/dist/assets" ]; then
  fail "自检失败③：$FRONTEND_DIR/dist/assets 不存在，无法做数量对账（这是判据前置条件缺失，不是通过）。
       处理：先确认前端构建产物存在，再重新打包。"
fi

ASSET_EXTRA=0
for asset_ext in js css; do
  DIST_ASSET_N="$(find "$FRONTEND_DIR/dist/assets" -maxdepth 1 -type f -name "*.$asset_ext" 2>/dev/null | wc -l | tr -d ' ')"
  JAR_ASSET_N="$(grep -c "BOOT-INF/classes/static/assets/[^/]*\.$asset_ext$" "$JAR_ENTRIES" || true)"
  JAR_ASSET_N="${JAR_ASSET_N:-0}"
  if [ "$JAR_ASSET_N" -gt "$DIST_ASSET_N" ]; then
    warn "jar 内 $asset_ext 资源比 frontend/dist 多 $((JAR_ASSET_N - DIST_ASSET_N)) 个（新旧 bundle 并存）"
    ASSET_EXTRA=$((ASSET_EXTRA + JAR_ASSET_N - DIST_ASSET_N))
  elif [ "$JAR_ASSET_N" -lt "$DIST_ASSET_N" ]; then
    warn "jar 内 $asset_ext 资源比 frontend/dist 少 $((DIST_ASSET_N - JAR_ASSET_N)) 个（有文件没进 jar）"
    ASSET_EXTRA=$((ASSET_EXTRA + DIST_ASSET_N - JAR_ASSET_N))
  fi
done

if [ "$ASSET_EXTRA" -gt 0 ]; then
  fail "自检失败③：jar 内 assets 数量与 frontend/dist 不一致（合计差 $ASSET_EXTRA 个）。
       处理：执行 mvn clean 后重新完整打包（./build-all.sh），不要复用旧的 target/classes。"
else
  info "自检通过③：jar 内 assets 的 js/css 数量与 frontend/dist 一致（无多余、无缺失）"
  SELFCHECK_PASSED="${SELFCHECK_PASSED}③"
fi

# 自检⑤：jar 内的 index.html 必须与 frontend/dist/index.html **逐字节相同**。
# 为什么 ①②③ 抓不到这一格：
#   ① 只问「jar 里有没有 index.html」——上一个版本的 index.html 也「有」；
#   ② 用 **dist/**index.html 去查 jar 里的 assets 引用在不在，两边不同源时：
#      若 jar 的 index.html 是旧的、引用的旧 assets 也还在 jar 里（③ 没查出来之前），② 照样绿；
#   ③ 只对账 assets 的**个数**，不看内容，也不覆盖 index.html 本身（它是 static/ 根下，不在 assets/）。
#   所以「dist 换了、jar 里的 index.html 是旧的」这一类只有逐字节比能抓到。
# 2026-11-25 实测过一次真实后果：那次构建把未提交的 3 个前端文件打进了 dist 和 jar，
#   构建报绿、产物却是「源码里没有的东西」；同一天还出现过 dist 与 jar 不同源。
#
# 实现说明（本机限制，别改成 unzip -p，也别用 mktemp -d）：
#   ① 本机既没有 unzip 也没有 7z；`jar xf` 在**目录条目不存在**时会报
#      `java.io.IOException: BOOT-INF\classes\static: 无法创建目录`（退出码 1），
#      所以必须先自己 mkdir -p 出父目录再抽。
#   ② **不能用 `mktemp -d`**：本机它落在 `C:\Users\<u>\AppData\Local\Temp\tmp.XXXX`，
#      而 java.exe 往那里写会被拒（`BOOT-INF\classes\static\index.html (拒绝访问)`，
#      实测 bash 的 mkdir 能建、java 的 FileOutputStream 打不开）。这一步在本机踩过，
#      后果是自检⑤ 恒报「抽不出来」，把一个正确的产物判成不可交付。
#      所以临时目录开在 backend/target/ 下（与 jar 同卷、可写、且已被 .gitignore 覆盖）。
INDEX_TMP="$BACKEND_DIR/target/selfcheck5.d"
rm -rf "$INDEX_TMP"
mkdir -p "$INDEX_TMP/BOOT-INF/classes/static"
if ! ( cd "$INDEX_TMP" && jar xf "$JAR_PATH" BOOT-INF/classes/static/index.html ) >/dev/null 2>&1; then
  rm -rf "$INDEX_TMP"
  fail "自检失败⑤：无法从 jar 中取出 BOOT-INF/classes/static/index.html（jar xf 失败）。
       这是判据执行不了，不是通过 —— 「取不到」和「一致」必须分开报。
       若 jar 内确实没有该文件，自检① 会先报它；这里报的是抽不出来。"
fi
# 必须显式确认抽出来了：实测 `jar xf` 在**条目不存在**时**退出码仍是 0**（什么都不解出来）。
# 只看退出码的话，这一档会一路走到下面 cmp 失败，然后被报成「jar 与 dist 不同源」——
# 理由完全错，人就会去重新打包，而真正的原因是 jar 里根本没有这个文件。
if [ ! -f "$INDEX_TMP/BOOT-INF/classes/static/index.html" ]; then
  rm -rf "$INDEX_TMP"
  fail "自检失败⑤：jar xf 退出码为 0，但 BOOT-INF/classes/static/index.html 并未被解出。
       实测 `jar xf` 对不存在的条目返回 0 且不解出任何文件，所以这里不能只信退出码。
       「取不到」与「不一致」必须分开报：这一条是取不到。"
fi
if [ ! -f "$FRONTEND_DIR/dist/index.html" ]; then
  rm -rf "$INDEX_TMP"
  fail "自检失败⑤：$FRONTEND_DIR/dist/index.html 不存在，无法与 jar 内的比对（前置条件缺失，不是通过）。"
fi
if cmp -s "$FRONTEND_DIR/dist/index.html" "$INDEX_TMP/BOOT-INF/classes/static/index.html"; then
  rm -rf "$INDEX_TMP"
  info "自检通过⑤：jar 内的 index.html 与 frontend/dist/index.html 逐字节相同"
  SELFCHECK_PASSED="${SELFCHECK_PASSED}⑤"
else
  _dist_sha="$(sha256sum "$FRONTEND_DIR/dist/index.html" 2>/dev/null | awk '{print $1}')"
  _jar_sha="$(sha256sum "$INDEX_TMP/BOOT-INF/classes/static/index.html" 2>/dev/null | awk '{print $1}')"
  rm -rf "$INDEX_TMP"
  fail "自检失败⑤：jar 内的 index.html 与 frontend/dist/index.html 不是同一份字节（dist 与 jar 不同源）。
       dist sha256：${_dist_sha:-取不到}
       jar  sha256：${_jar_sha:-取不到}
       处理：执行 mvn clean 后重新完整打包（./build-all.sh），不要复用旧 target/classes。"
fi

# 自检④：执行过的自检集合必须恰好等于 EXPECTED_SELFCHECKS。
# 前件为空 → fail；少一条 → fail；将来加了新判据却没登记 → fail。
# 这一条管的是「RUNBOOK 那句全过」是不是真的，而不是再多验一次产物。
if [ "$SELFCHECK_PASSED" != "$EXPECTED_SELFCHECKS" ]; then
  fail "自检失败④：实际通过的自检集合与预期不符（已登记：'$SELFCHECK_PASSED'，预期：'$EXPECTED_SELFCHECKS'）。
       处理：要么有判据没跑到/被判失败，要么新增了判据但忘了登记 EXPECTED_SELFCHECKS。"
fi

# ---------------------------------------------------------------------------
# 5. 运行提示（单 jar 一条命令即可运行）
# ---------------------------------------------------------------------------
JAR_REL="${JAR_PATH#"$ROOT_DIR"/}"

cat <<RUNBOOK

----------------------------------------------------------------------------
构建完成：前端 dist + 后端 fat jar → 单个可运行 jar（自检 ${SELFCHECK_PASSED} 全过）

【构建基线】HEAD ${BUILD_HEAD} / 工作树 ${BUILD_STATUS}
【产物指纹】sha256 ${JAR_SHA256}
            （${JAR_SIZE_HUMAN} / ${JAR_SIZE_BYTES} 字节）
            仅标识「这一份字节」；同一 commit 反复构建 sha256 会变（zip 条目时间戳），
            不能拿它判断两次构建是否等价。

【运行】java -jar $JAR_REL
       （零配置直跑：未指定 profile 时默认按 dev 运行；生产须显式 SPRING_PROFILES_ACTIVE=prod 并注入 AES_KEY_REF）
访问 http://localhost:8080/
【说明】该 jar 已内含前端，单进程单端口，无需单独部署前端
----------------------------------------------------------------------------
RUNBOOK
