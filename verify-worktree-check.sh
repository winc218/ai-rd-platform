#!/usr/bin/env bash
# ==============================================================================
# verify-worktree-check.sh —— build-all.sh「1.5 工作树校验」的回归夹具
# ------------------------------------------------------------------------------
# 为什么要有这个脚本（2026-11-25）：那段判据在一天内被改了三次，每一次都是
#   「看起来对、但在某个方向上静默放行」。已知的失效外形恰好三种，都是**放行**方向：
#
#     外形 A  带空格的路径 —— `status --porcelain` 会给 `?? "frontend/src/a b.tsx"`
#             加双引号，`${st_line:3}` 取到带前引号的串，`case` 前缀匹配不上。
#             （修法：改 `-z`；`core.quotePath=false` 去不掉这对引号，实测过）
#     外形 B  整目录未跟踪 —— 默认 `-unormal` 把 `?? frontend/src/a.tsx` 折叠成
#             `?? frontend/`，前缀匹配不上。（修法：加 `-uall`）
#     外形 C  重命名移出源码区 —— `-z` 下 R/C 后面跟一条**没有状态前缀**的裸路径。
#             直接 `${st_line:3}` 直切会把它切成 `kend/src/Old.java`，两条都坏；
#             而「移出 src」等于删掉一个类，编译会缺类，是最该拦的一档。
#             （修法：把 `-z` 流解析成中间表，R/C 成对消费，两条路径都过 case）
#
#   这三档是这个解析的**失效边界**。谁再改那段代码，改完照这四档复跑。
#
# 关键设计：**判据段从 build-all.sh 现场抽取**，不复制一份到这里。
#   复制会漂移 —— 脚本里存的是旧判据、build-all.sh 里是新判据，跑绿了什么也没证明。
#   这正是本仓今天在清的「判据盯的是它记忆里的写法，不是真实代码」。
#
# 用法：
#   bash verify-worktree-check.sh          # 跑，全过 exit=0，任一档不符 exit=1
# ==============================================================================

set -uo pipefail

ROOT_DIR="$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)"
BUILD_ALL="$ROOT_DIR/build-all.sh"
TMP_ROOT="$(mktemp -d 2>/dev/null || echo "${TMPDIR:-/tmp}/wtcheck.$$")"
mkdir -p "$TMP_ROOT"
trap 'rm -rf "$TMP_ROOT"' EXIT

RED=''; GREEN=''; YELLOW=''; RESET=''
if [ -t 1 ]; then RED=$'\033[31m'; GREEN=$'\033[32m'; YELLOW=$'\033[33m'; RESET=$'\033[0m'; fi

PASS=0; FAIL=0
ok()   { printf '%sPASS%s  %s\n' "$GREEN" "$RESET" "$*"; PASS=$((PASS + 1)); }
bad()  { printf '%sFAIL%s  %s\n' "$RED" "$RESET" "$*"; FAIL=$((FAIL + 1)); }
note() { printf '%sNOTE%s  %s\n' "$YELLOW" "$RESET" "$*"; }

# ---------- 前置：从 build-all.sh 现场抽取判据段 ----------
[ -f "$BUILD_ALL" ] || { printf 'ERROR 找不到 %s\n' "$BUILD_ALL" >&2; exit 2; }

BLOCK="$TMP_ROOT/block.sh"
sed -n '/^if git -C "\$ROOT_DIR" rev-parse --git-dir/,/^fi$/p' "$BUILD_ALL" > "$BLOCK"
BLOCK_LINES=$(wc -l < "$BLOCK" | tr -d ' ')
if [ "$BLOCK_LINES" -lt 20 ]; then
  printf 'ERROR 从 build-all.sh 抽判据段只抽到 %s 行，抽取锚点失效 —— 先修本脚本的锚点\n' "$BLOCK_LINES" >&2
  exit 2
fi
# 元断言：抽出来的段必须真的包含两条关键实现，否则说明抽错了段（不是判据坏了）
if ! grep -q 'status --porcelain' "$BLOCK"; then
  printf 'ERROR 抽到的判据段里没有 git status —— 抽取锚点失效\n' >&2; exit 2
fi
note "判据段：$BLOCK_LINES 行（从 build-all.sh 现场抽取）"

# 把判据段包成可执行：补 info/warn/fail 三个壳和 ROOT_DIR
RUNNER="$TMP_ROOT/runner.sh"
{
  printf '#!/usr/bin/env bash\nset -euo pipefail\n'
  printf 'ROOT_DIR="$1"\n'
  printf 'info(){ printf "[INFO] %%s\\n" "$*"; }; warn(){ printf "[WARN] %%s\\n" "$*"; }; fail(){ printf "[ERROR] %%s\\n" "$*" >&2; exit 1; }\n'
  cat "$BLOCK"
} > "$RUNNER"
chmod +x "$RUNNER"

# ---------- 夹具：每档一个干净的临时仓库 ----------
# 源码区按真实仓结构铺：backend/src、frontend/src、frontend/scripts、backend/pom.xml
mk_fixture() {
  local d="$1"
  rm -rf "$d"; mkdir -p "$d"
  (
    cd "$d" || exit 1
    git init -q .
    git config user.email t@example.com
    git config user.name t
    mkdir -p backend/src/main frontend/src/pages frontend/scripts docs
    printf 'class App {}\n'                > backend/src/main/App.java
    printf 'export const a = 1;\n'         > frontend/src/pages/a.tsx
    printf 'export const k = 1;\n'         > frontend/scripts/contract.mjs
    printf '{"name":"fixture"}\n'          > frontend/package.json
    printf '<project/>\n'                  > backend/pom.xml
    printf '# readme\n'                    > docs/readme.md
    git add -A && git commit -qm init
  )
}
run_case() { ( cd "$1" && bash "$RUNNER" . >"$TMP_ROOT/out" 2>&1 ); }

# ---------- 档 0：干净树必须放行（否则判据变成"一律拦"，等于没有判据） ----------
D="$TMP_ROOT/c0"; mk_fixture "$D"
if run_case "$D"; then ok "档0 干净树 → 放行"; else bad "档0 干净树 → 被拦了（判据过严，会逼人绕过）"; sed 's/^/       /' "$TMP_ROOT/out"; fi

# ---------- 档 0b：只有 docs 脏必须放行（warn 不阻断） ----------
printf 'change\n' >> "$D/docs/readme.md"
if run_case "$D"; then ok "档0b 只有 docs 脏 → 放行（warn）"; else bad "档0b only-docs 脏 → 被拦了（docs 脏是常态，会逼人绕过）"; sed 's/^/       /' "$TMP_ROOT/out"; fi

# ---------- 档 A：带空格的未跟踪源码 ----------
D="$TMP_ROOT/cA"; mk_fixture "$D"
printf 'export const b = 2;\n' > "$D/frontend/src/pages/a b.tsx"
if run_case "$D"; then bad "档A 带空格未跟踪源码 → 放行了（外形 A 复发）"; sed 's/^/       /' "$TMP_ROOT/out"; else ok "档A ?? \"frontend/src/...a b.tsx\" → 拦"; fi

# ---------- 档 B：整个顶层目录未跟踪 → 默认 -unormal 会折叠成 "?? 顶层目录/" ----------
# 注意（2026-11-25 实测，这里我第一版写错过）：折叠只在【该顶层目录在仓库里从未出现过】时发生。
#   已跟踪目录（本仓的 frontend/、backend/）下面的新子目录**不会**折叠 —— 因为父目录已跟踪，
#   git 会走到子目录那一层。所以这一档必须造一个「从未出现过的新顶层目录」，否则测不到外形 B。
#   这也意味着：真仓常态下 -uall 与 -unormal 等价；-uall 是给「新增模块目录」这类边缘情况兜底的。
D="$TMP_ROOT/cB"; mk_fixture "$D"
mkdir -p "$D/newmodule/src/main/java"
printf '<project/>\n'                          > "$D/newmodule/pom.xml"
printf 'class N {}\n'                          > "$D/newmodule/src/main/java/N.java"
if run_case "$D"; then bad "档B 全新顶层目录（含 pom.xml）→ 放行了（外形 B 复发：目录被折叠成 ?? newmodule/）"; sed 's/^/       /' "$TMP_ROOT/out"; else ok "档B ?? newmodule/（全新顶层目录含 pom.xml，会折叠）→ 拦"; fi

# ---------- 档 C1：重命名移出源码区（等于删掉一个类） ----------
D="$TMP_ROOT/cC1"; mk_fixture "$D"
( cd "$D" && git mv backend/src/main/App.java docs/App.java ) >/dev/null 2>&1
if run_case "$D"; then bad "档C1 重命名移出源码区 → 放行了（外形 C 复发：裸路径被直切）"; sed 's/^/       /' "$TMP_ROOT/out"; else ok "档C1 R backend/src/... -> docs/... （移出，等于删类）→ 拦"; fi

# ---------- 档 C2：重命名移入源码区 ----------
D="$TMP_ROOT/cC2"; mk_fixture "$D"
( cd "$D" && git mv docs/readme.md frontend/src/moved.md ) >/dev/null 2>&1
if run_case "$D"; then bad "档C2 重命名移入源码区 → 放行了"; sed 's/^/       /' "$TMP_ROOT/out"; else ok "档C2 R docs/... -> frontend/src/... （移入）→ 拦"; fi

# ---------- 档 C3：源码区内改名 ----------
D="$TMP_ROOT/cC3"; mk_fixture "$D"
( cd "$D" && git mv frontend/src/pages/a.tsx frontend/src/pages/b.tsx ) >/dev/null 2>&1
if run_case "$D"; then bad "档C3 源码区内改名 → 放行了"; sed 's/^/       /' "$TMP_ROOT/out"; else ok "档C3 R frontend/src/pages/a.tsx -> b.tsx（区内）→ 拦"; fi

# ---------- 档 D：已跟踪源码被改（最基本的一档，防止改坏成"一律放行"） ----------
D="$TMP_ROOT/cD"; mk_fixture "$D"
printf '// changed\n' >> "$D/frontend/src/pages/a.tsx"
if run_case "$D"; then bad "档D 已跟踪源码被改 → 放行了（判据整个失效）"; sed 's/^/       /' "$TMP_ROOT/out"; else ok "档D M frontend/src/... （已跟踪源码被改）→ 拦"; fi

# ---------- 档 E：frontend/scripts 下的文件被改 ----------
# 判据里 `frontend/scripts/*` 这一支没有别的档覆盖：把这一支整个删掉，A~D 全绿。
#   契约脚本本身是构建产物的一部分（它决定 dist 对不对），改它和改 src 一样会让产物
#   不对应任何一次提交。（2026-11-25 PM 报，我复核确认为真漏）
D="$TMP_ROOT/cE"; mk_fixture "$D"
printf 'export const k = 2;\n' > "$D/frontend/scripts/contract.mjs"
if run_case "$D"; then bad "档E frontend/scripts 下的文件被改 → 放行了（判据漏了这一支）"; sed 's/^/       /' "$TMP_ROOT/out"; else ok "档E M frontend/scripts/... → 拦"; fi

# ---------- 档 F1：frontend/package.json 被改（依赖变了就可能换构建产物） ----------
# `package.json|*/package.json` 这一半同样没有档覆盖：删掉它 A~E 全绿。
D="$TMP_ROOT/cF1"; mk_fixture "$D"
printf '{"name":"fixture","dependencies":{"x":"1"}}\n' > "$D/frontend/package.json"
if run_case "$D"; then bad "档F1 frontend/package.json 被改 → 放行了（判据漏了 package.json 这一支）"; sed 's/^/       /' "$TMP_ROOT/out"; else ok "档F1 M frontend/package.json → 拦"; fi

# ---------- 档 F2：仓库根 package.json（判据里那一支的裸名形态） ----------
# `package.json` 不带前缀那一半，只有「根上有这个文件」才区分得出来；夹具原本没有根 package.json。
D="$TMP_ROOT/cF2"; mk_fixture "$D"
printf '{"name":"root","workspaces":["frontend"]}\n' > "$D/package.json"
if run_case "$D"; then bad "档F2 根 package.json 新增 → 放行了（裸名那一支失效）"; sed 's/^/       /' "$TMP_ROOT/out"; else ok "档F2 ?? package.json（未跟踪，根上）→ 拦"; fi

# ---------- 档 G：根 pom.xml（同理，裸 `pom.xml` 那一半） ----------
D="$TMP_ROOT/cG"; mk_fixture "$D"
printf '<project/>\n' > "$D/pom.xml"
if run_case "$D"; then bad "档G 根 pom.xml 新增 → 放行了（裸名 pom.xml 那一支失效）"; sed 's/^/       /' "$TMP_ROOT/out"; else ok "档G ?? pom.xml（未跟踪，根上）→ 拦"; fi

# ---------- 档 H：git status 本身失败（index 损坏）→ 必须 fail-closed ----------
# 外形 D（2026-11-26 Chief 报，我复核成立）：`git status ... | tr ... || true` 那个 || true
#   挂在整条管道上，把 git 的失败一并吞成空输出，于是「查不到」「没有改动」长得一样
#   → 打印「工作树校验通过：工作树干净」。而工作区里可能正躺着没提交的源码。
#   触发条件不是人为造：.git/index 损坏（`index file smaller than expected`）在多会话
#   同时动 git 时会发生；本机今天就有三个会话在同一个仓里。
#   这一档造「脏源码 + 损坏 index」，正确行为是拦 —— 但**只看 rc 不够**：
#   实测（2026-11-26）修复前的 b25c334 在这一档也是 rc=128，因为它先打印了
#   「工作树校验通过：工作树干净」，然后被 1.5b 换行段的裸命令替换崩掉。
#   也就是说：rc!=0 但理由完全错，两个缺陷互相掩盖，夹具若只看 rc 会把这一档判成 PASS。
#   所以必须同时断言「输出里不许出现『工作树干净』」——拦必须拦对理由。
assert_fail_for_git_error() {
  local tag="$1" d="$2"
  if run_case "$d"; then
    bad "$tag → 放行了（外形 D：git 失败被当成「没有改动」）"
    sed 's/^/       /' "$TMP_ROOT/out"; return
  fi
  if grep -q '工作树校验通过' "$TMP_ROOT/out"; then
    bad "$tag → rc!=0 但理由错：它先说「工作树校验通过」，是被别处的崩溃带死的（两缺陷互相掩盖）"
    sed 's/^/       /' "$TMP_ROOT/out"; return
  fi
  if ! grep -q 'git status 本身失败' "$TMP_ROOT/out"; then
    bad "$tag → 拦了但没说是 git 失败（人看不懂该修 index 还是修代码）"
    sed 's/^/       /' "$TMP_ROOT/out"; return
  fi
  ok "$tag → 拦（fail-closed，且理由是 git 失败）"
}

D="$TMP_ROOT/cH"; mk_fixture "$D"
printf '// changed\n' >> "$D/backend/src/main/App.java"
printf 'GARBAGE' > "$D/.git/index"
assert_fail_for_git_error "档H 脏源码 + 损坏 index" "$D"

# ---------- 档 I：index 损坏但工作树干净 → 仍然要拦（不许「猜干净」） ----------
# 与档H成对：如果只在「有输出」时才拦，档H会被「输出非空」蒙混过关。
#   index 损坏时任何结论都不可信 —— 干净与否都拦，人修好 index 再构建。
D="$TMP_ROOT/cI"; mk_fixture "$D"
printf 'GARBAGE' > "$D/.git/index"
assert_fail_for_git_error "档I 干净工作区 + 损坏 index" "$D"

# ---------- 档 J：换行漂移检查失败时，构建不许被它拖死（该段语义是「只提醒」） ----------
# 这一档和 H/I 是一对反例：H/I 要求工作树校验 fail-closed，
#   而 1.5b 换行段声明的是「只提醒、不阻断」，所以它自己失败时必须降级为 warn 继续。
#   （2026-11-26 实测：无 || true 时 git ls-files 失败 = 赋值以 128 终止整个构建，
#    等于把「只提醒」变成「硬阻断」，且报错看不出是哪一段。）
#   做法：单独抽出 1.5b 段的 EOL 赋值与降级分支来跑，不跑整段（整段会先被 H 那类拦住）。
EOL_BLOCK="$TMP_ROOT/eol.sh"
# 抽到「降级分支的 fi 关闭」为止。不能用 sed 的范围匹配收尾：降级块后半截是个 fi，
#   而 `EOL_DRIFT=""` 与那个 fi 之间没有可作锚点的唯一行；用 awk 走状态机更稳。
awk '
  /^  if EOL_DRIFT="\$\(git -C "\$ROOT_DIR" ls-files --eol/ { on = 1 }
  on { print }
  on && /^    EOL_DRIFT=""$/ { seen_empty = 1; next }
  on && seen_empty && /^  fi$/ { exit }
' "$BUILD_ALL" > "$EOL_BLOCK"
# 元断言：抽出来必须是完整的 if/else/fi 结构（数 fi 是否够），否则 runner 会语法错、
#   那一档就变成「抽取失败」而不是「判据失败」—— 两种红必须分得开。
EOL_IFS=$(grep -c '^  *if ' "$EOL_BLOCK" || true)
EOL_FIS=$(grep -c '^  *fi$' "$EOL_BLOCK" || true)
if grep -q 'EOL_RC' "$EOL_BLOCK" && [ "$EOL_IFS" -ge 2 ] && [ "$EOL_FIS" -ge 2 ]; then
  D="$TMP_ROOT/cJ"; mk_fixture "$D"
  printf 'GARBAGE' > "$D/.git/index"
  {
    printf '#!/usr/bin/env bash\nset -euo pipefail\nROOT_DIR="$1"\n'
    printf 'info(){ :; }; warn(){ printf "[WARN] %%s\\n" "$*"; }; fail(){ printf "[ERROR] %%s\\n" "$*" >&2; exit 1; }\n'
    cat "$EOL_BLOCK"
    printf 'printf "REACHED_END\\n"\n'
  } > "$TMP_ROOT/eolrun.sh"
  if ( cd "$D" && bash "$TMP_ROOT/eolrun.sh" . >"$TMP_ROOT/out" 2>&1 ); then
    if grep -q 'REACHED_END' "$TMP_ROOT/out" && grep -q '未完成' "$TMP_ROOT/out"; then
      ok "档J 漂移检查失败 → warn 后继续（没把「只提醒」变成硬阻断）"
    else
      bad "档J 漂移检查失败 → 跑完了但没说清楚（缺「未完成」提示，人会以为真没漂移）"
      sed 's/^/       /' "$TMP_ROOT/out"
    fi
  else
    bad "档J 漂移检查失败 → 直接把构建终止了（该段声明的是「只提醒、不阻断」）"
    sed 's/^/       /' "$TMP_ROOT/out"
  fi
else
  bad "档J 抽取失效：1.5b 段里没有 EOL_RC 降级分支（锚点或实现变了，先修本脚本）"
fi

# ---------- 档 K：`git rm` 源码（D 已暂存） ----------
# 这是 9 种 git 状态里最后一个没档钉住的（2026-11-26 PM 复查 15 档时指出，
#   我当天补上）。删除已跟踪源码 = 删掉一个类，编译会缺类，比「改了」更该拦。
# 两种删除形态必须**分开两档**，因为 porcelain 的状态码位置不同：
#   git rm          → `D  path`（暂存区删，第 1 列是 D）
#   rm（工作区删）  → ` D path`（工作区删，第 2 列是 D）
# 判据用的 case 是 `*D*` 形态还是只认第 1 列，只有分开测才分得出来。
D="$TMP_ROOT/cK"; mk_fixture "$D"
( cd "$D" && git rm -q backend/src/main/App.java ) >/dev/null 2>&1
if run_case "$D"; then bad "档K git rm 源码（D 已暂存）→ 放行了（删除类没拦）"; sed 's/^/       /' "$TMP_ROOT/out"; else ok "档K git rm backend/src/main/App.java → 拦"; fi

# ---------- 档 L：直接删工作区里的源码（ D 未暂存） ----------
D="$TMP_ROOT/cL"; mk_fixture "$D"
rm -f "$D/frontend/src/pages/a.tsx"
if run_case "$D"; then bad "档L 删工作区源码（ D 未暂存）→ 放行了（删除类没拦）"; sed 's/^/       /' "$TMP_ROOT/out"; else ok "档L rm frontend/src/pages/a.tsx → 拦"; fi

# ---------- 汇总 ----------
printf '\n------------------------------------------------------------\n'
if [ "$FAIL" -eq 0 ]; then
  printf '%s结论：PASS —— %s 档全部符合预期%s\n' "$GREEN" "$PASS" "$RESET"
  printf -- '------------------------------------------------------------\n'
  exit 0
else
  printf '%s结论：FAIL —— %s 档不符（PASS %s）%s\n' "$RED" "$FAIL" "$PASS" "$RESET"
  printf -- '------------------------------------------------------------\n'
  exit 1
fi
