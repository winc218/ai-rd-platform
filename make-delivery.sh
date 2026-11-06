#!/usr/bin/env bash
# ==============================================================================
# make-delivery.sh —— 生成「交付包」（瘦身产物）
#
# 用途：把开发工作区（含 node_modules / target / 截图 / 归档等 200M+ 的中间物）
#       裁剪成可直接交付给行内构建机 / 运维的精简源码包。
#
# 只出一种包：
#   src（源码包）：源码 + 构建脚本 + 环境变量模板。行内自行用 mvn 编译打包，
#                 产物是内含前端的单个 jar（java -jar 单进程单端口运行）。
#
# 用法：
#   ./make-delivery.sh                 # 生成源码包
#   ./make-delivery.sh --out /tmp/pkg  # 自定义输出目录（默认 ./_delivery）
#   ./make-delivery.sh --help
#
# 说明：本脚本只做「复制 + 排除 + 压缩 + 打包后断言」，不修改源码，不执行构建。
#       打包后会逐个校验必需项（含 .env.example / .gitignore 两个 dotfile），
#       缺任何一项立即报错退出并删除不完整包，避免误发。
#       包内文件数必须与 Windows 版 make-delivery.ps1 产出的 zip 完全一致。
# ==============================================================================

set -euo pipefail

# ---------- 参数解析 ----------
OUT_DIR="_delivery"

while [ $# -gt 0 ]; do
    case "$1" in
        --out)      OUT_DIR="${2:-}"; [ -z "$OUT_DIR" ] && { echo "错误：--out 需要一个目录参数"; exit 1; }; shift 2 ;;
        --help|-h)
            # 打印本脚本头部注释（shebang 之后、到收尾分隔线之前）
            sed -n '2,/^# =\{10,\}$/p' "$0" | sed 's/^# \{0,1\}//' | sed '$d'
            exit 0 ;;
        *) echo "未知参数：$1（用 --help 查看用法）"; exit 1 ;;
    esac
done

# ---------- 前置检查 ----------
# 必须在本项目根目录执行，否则排除规则和相对路径都会错
if [ ! -f "backend/pom.xml" ] || [ ! -f "frontend/package.json" ]; then
    echo "错误：请在本项目根目录执行（即包含 backend/ 与 frontend/ 的那一层）。"
    exit 1
fi

command -v tar >/dev/null 2>&1 || { echo "错误：缺少 tar 命令。"; exit 1; }

# ---------- 版本与时间戳 ----------
# 取项目自身的 version（不能取第一个 <version>，那是 spring-boot-starter-parent 的版本）
VERSION="$(awk '/<artifactId>ai-rd-platform<\/artifactId>/{f=1} f && /<version>/{gsub(/.*<version>|<\/version>.*/,""); gsub(/[ \t]/,""); print; exit}' backend/pom.xml)"
[ -z "$VERSION" ] && VERSION="unknown"
STAMP="$(date +%Y%m%d)"
SRC_NAME="aird-src-${VERSION}-${STAMP}"

# ---------- 排除规则（按「名字」匹配、任意层级，与 make-delivery.ps1 完全对齐） ----------
# 说明：凡属「可重建」「本地私有」「体积大且非交付物」的一律排除。
#       ps1 侧是按「目录名 / 文件名」判断（在任意层级生效），因此这里对每个名字都同时给出
#       `NAME` 与 `*/NAME` 两种模式（tar 的 `*` 可跨越 `/`），保证两侧排除结果逐字节一致，
#       否则「tar.gz 与 zip 文件数必须相同」这条断言会失败。
EXCLUDES=(
    # —— 目录（任意层级）——
    --exclude=node_modules                 # 211M，npm ci 可重建
    --exclude='*/node_modules'
    --exclude=target                       # 构建产物，mvn package 可重建
    --exclude='*/target'
    --exclude=dist                         # 已打进 jar（BOOT-INF/classes/static），源码包里不需要
    --exclude='*/dist'
    --exclude=screenshots                  # 开发期验收截图
    --exclude='*/screenshots'
    --exclude=_archive                     # 历史备份归档
    --exclude='*/_archive'
    --exclude=_delivery                    # 本脚本自己的输出目录（防止递归包含）
    --exclude='*/_delivery'
    --exclude=data                         # 运行期对象存储（启动自动重建），含 backend/data
    --exclude='*/data'
    --exclude=.git
    --exclude='*/.git'
    --exclude=.idea
    --exclude='*/.idea'
    --exclude=.vscode
    --exclude='*/.vscode'
    # —— 文件 ——
    # 注意：只排除本地真实配置 .env，绝不排除 .env.example（模板必须交付）
    --exclude=.env                         # 本地实际配置，绝不外发
    --exclude='*/.env'
    --exclude=nohup.out
    --exclude='*/nohup.out'
    --exclude=.DS_Store
    --exclude='*/.DS_Store'
    --exclude='*.log'                      # `*` 可跨 `/`，天然匹配任意层级
    --exclude='*.bak-*'
    --exclude='*.tmp'
)

# ---------- 交付包必需项（打包后逐个断言，缺一即失败） ----------
# .env.example / .gitignore 是最容易被压缩环节「静默吞掉」的 dotfile，
# 因此与构建入口文件一起列为硬性校验项（ps1 侧使用同一份清单）。
REQUIRED_ITEMS=(
    ".env.example"
    ".gitignore"
    ".gitattributes"
    "README.md"
    "build-all.sh"
    "backend/pom.xml"
    "frontend/package.json"
    # Windows 入口脚本：用户就是从包里解压后双击这些脚本，缺一个都等于交付失败
    "check-env.bat"
    "check-env.ps1"
    "build-all.bat"
    "make-delivery.bat"
    "make-delivery.ps1"
)

# ---------- 工具函数 ----------
human() { du -sh "$1" 2>/dev/null | cut -f1; }

copy_tree() {
    # 用 tar 管道复制（行内环境可能没有 rsync），同时应用排除规则
    local dest="$1"
    mkdir -p "$dest"
    tar -cf - "${EXCLUDES[@]}" . 2>/dev/null | tar -xf - -C "$dest"
}

# 打包后断言：必需项必须都在包内；任一缺失 → 报错、删除不完整包、exit 1。
# 同时输出包内文件数，用于与 ps1 产出的 zip 交叉核对。
assert_package() {
    local pkg="$1"
    local list
    local missing=()
    local item

    # 先把条目清单落到临时文件：`set -o pipefail` 下 `tar ... | grep -q` 会让 grep 提前
    # 关闭管道，tar 收到 SIGPIPE 后整条管道被判失败（即使命中），因此必须先落盘再 grep。
    list="$(mktemp)"
    tar tzf "$pkg" > "$list"

    for item in "${REQUIRED_ITEMS[@]}"; do
        # 包内路径形如 <SRC_NAME>/<item>，用 -x 整行匹配，避免子串误判
        if ! grep -qxF "${SRC_NAME}/${item}" "$list"; then
            missing+=("$item")
        fi
    done

    if [ ${#missing[@]} -gt 0 ]; then
        echo "[ERROR] 交付包校验失败：缺少 ${missing[*]}"
        echo "        已删除不完整的包：${pkg}"
        rm -f "$list"
        rm -f "$pkg"
        exit 1
    fi
    echo "      ✓ 断言通过：${#REQUIRED_ITEMS[@]} 个必需项均在包内（${REQUIRED_ITEMS[*]}）"

    # 文件数（不含目录项，目录项以 / 结尾）
    FILE_COUNT="$(grep -v '/$' "$list" | wc -l | tr -d ' ')"
    echo "      ✓ 包内文件数：${FILE_COUNT}"
    echo "      注：tar.gz 与 zip（make-delivery.ps1）的文件数必须相同（当前均为 ${FILE_COUNT}）"

    rm -f "$list"
}

# 清理输出目录里的历史包，防止误发旧包。
# 只删同一后缀（*.tar.gz）且不是本次生成的包：zip 与 tar.gz 必须能共存，
# 否则「tar.gz vs zip 交叉核对」这一步就没法做了。
clean_old_packages() {
    local keep_name="$1"
    local removed=0
    local f

    shopt -s nullglob
    for f in "${OUT_DIR}"/aird-src-*.tar.gz; do
        if [ "$(basename "$f")" != "$keep_name" ]; then
            rm -f "$f"
            removed=$((removed + 1))
        fi
    done
    shopt -u nullglob

    if [ "$removed" -gt 0 ]; then
        echo "      已清理 ${removed} 个历史包（仅保留本次生成的 tar.gz）"
    fi
}

# ---------- 开始 ----------
mkdir -p "$OUT_DIR"
OUT_ABS="$(cd "$OUT_DIR" && pwd)"

echo "=============================================="
echo " 交付包生成"
echo " 版本   : ${VERSION}"
echo " 输出到 : ${OUT_ABS}"
echo "=============================================="
echo ""

# ========== 1. 源码包 ==========
echo "[1/1] 生成源码包 ${SRC_NAME} ..."
SRC_TMP="${OUT_DIR}/${SRC_NAME}"
rm -rf "$SRC_TMP"
copy_tree "$SRC_TMP"

# 源码包内附一份打包清单，方便对方核对完整性
cat > "${SRC_TMP}/PACKAGE-INFO.txt" <<EOF
交付包类型：源码包（需自行构建）
项目版本  ：${VERSION}
打包时间  ：$(date '+%Y-%m-%d %H:%M:%S')
包名      ：${SRC_NAME}.tar.gz

【已包含】
  backend/            后端源码（Java 17 / Spring Boot 3.2）
  frontend/           前端源码（React 18 + Vite 5）
  build-all.sh / build-all.bat  一键构建脚本（构建前端 dist + 打包后端 fat jar）
  make-delivery.sh / make-delivery.bat / make-delivery.ps1  本交付包脚本
  check-env.bat / check-env.ps1  环境自检入口（首次运行先跑这个，再跑 build-all）
  .env.example        环境变量模板
  .gitignore          Git 忽略规则（dotfile，属必需交付项）
  README.md           完整启动部署与排障文档
  PACKAGE-INFO.txt    本清单

【已排除（可重建或不应外发）】
  frontend/node_modules    npm ci 可重建
  backend/target           mvn package 可重建
  frontend/dist            构建时自动生成
  data/  backend/data/     运行期对象存储，启动自动重建
  screenshots/ _archive/   开发过程产物
  .env                     本地实际配置（含真实凭据，绝不外发）

【构建方式（二选一）】
  1) 一键脚本：  ./build-all.sh          （Windows: build-all.bat）
  2) 手动：
       cd frontend && npm ci --include=dev && npm run build
       cd ../backend && mvn clean package -DskipTests
     产物：backend/target/ai-rd-platform-${VERSION}.jar（内含 BOOT-INF/classes/static）

【启动（本地/演示，零配置）】
  方式一·开发调试：cd backend && mvn spring-boot:run
  方式二·服务器  ：java -jar backend/target/ai-rd-platform-${VERSION}.jar
  说明：无需任何环境变量；未指定 profile 时后端按 spring.profiles.default 默认以 dev 运行
        （凭据加密使用内置开发密钥，够本地/POC 用）。
  访问 http://localhost:8080/

【生产部署必读】
  - 必须显式 SPRING_PROFILES_ACTIVE=prod（或其他非 dev/test/local 值），不要用 dev
    （dev 启用内置公开兜底密钥，仅限本地演示）
  - 必须注入 CREDENTIAL_AES_KEY_REF + AES_KEY_REF，否则后端按设计拒绝启动（fail-closed）
  - 必须设置 GITLAB_WEBHOOK_SECRET，否则 webhook 一律 403
EOF

# 只打包「文件」条目，不带目录条目（解压时 tar 会自动创建父目录）。
# 这样 tar.gz 与 Windows 版 zip 的条目集合可以逐条交叉核对（目录条目会让差集非空）。
PACK_LIST="$(mktemp)"
( cd "$OUT_DIR" && find "$SRC_NAME" -type f -print0 | LC_ALL=C sort -z > "$PACK_LIST" )
tar czf "${OUT_DIR}/${SRC_NAME}.tar.gz" -C "$OUT_DIR" --null -T "$PACK_LIST"
rm -f "$PACK_LIST"
rm -rf "$SRC_TMP"
echo "      ✓ ${SRC_NAME}.tar.gz  ($(human "${OUT_DIR}/${SRC_NAME}.tar.gz"))"

# 打包后断言（必须做）：必需项校验 + 输出文件数
FILE_COUNT=0
assert_package "${OUT_DIR}/${SRC_NAME}.tar.gz"

# 清理历史包，避免误发旧包
clean_old_packages "${SRC_NAME}.tar.gz"

# 兜底自检：清理逻辑绝不能把本次刚生成的包删掉（否则后续没法做 tar.gz/zip 交叉核对）
[ -f "${OUT_DIR}/${SRC_NAME}.tar.gz" ] \
    || { echo "[ERROR] 交付包校验失败：清理历史包时误删了本次生成的 ${SRC_NAME}.tar.gz"; exit 1; }

# ---------- 汇总 ----------
# 工作区体积需排除输出目录，否则会把刚生成的包自己算进去
# GNU du 支持 --exclude；macOS(BSD du) 不支持，回退为不排除（仅显示略大，不影响产物）
WAS="$(du -sh --exclude="./${OUT_DIR}" . 2>/dev/null | cut -f1)"
[ -z "$WAS" ] && WAS="$(du -sh . 2>/dev/null | cut -f1)"
NOW="$(du -ch "$OUT_DIR"/aird-src-* 2>/dev/null | tail -1 | cut -f1)"
# 只统计本脚本生成的源码包，不把目录里其他产物（如手工放入的 app.jar）算进来，避免体积数字误导
[ -z "$NOW" ] && NOW="$(du -sh "$OUT_DIR" 2>/dev/null | cut -f1)"

echo ""
echo "=============================================="
echo " 完成"
echo " 交付包目录 : ${OUT_ABS}"
for f in "${OUT_DIR}"/*.tar.gz; do
    [ -e "$f" ] && printf "   %-46s %s\n" "$(basename "$f")" "$(human "$f")"
done
echo " 工作区体积 : ${WAS}  →  交付包体积 : ${NOW}"
echo " 包内文件数 : ${FILE_COUNT}（须与 make-delivery.ps1 产出的 zip 完全一致）"
echo "=============================================="
echo ""
echo "提示：交付包内不含 .env 与任何真实凭据，接收方需按 .env.example 自行配置。"
