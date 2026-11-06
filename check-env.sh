#!/usr/bin/env bash
# ==============================================================================
# 运行环境自检（Linux / macOS）
# ------------------------------------------------------------------------------
# 用途：在启动本项目前，一次性确认 JDK / Maven / Node / 端口 / 产物 是否就绪。
#       重点校验「mvn 实际使用的 JDK」——它与 java -version 不一致是最常见的坑。
# 用法：./check-env.sh
# 退出码：0=可以运行；1=有阻断项（FAIL）
# ==============================================================================
set -u

OK=0; WARN=0; FAIL=0
ok()   { echo "  [OK]   $1"; OK=$((OK+1)); }
warn() { echo "  [WARN] $1"; WARN=$((WARN+1)); }
fail() { echo "  [FAIL] $1"; FAIL=$((FAIL+1)); }

SCRIPT_DIR="$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)"
cd "$SCRIPT_DIR" 2>/dev/null || true

# 取 Java 主版本号（兼容 1.8.0_xxx 这种老格式）
java_major() {
  local v
  v="$("$@" -version 2>&1 | awk -F'"' '/version/{print $2; exit}')"
  [ -z "$v" ] && return 1
  local major minor
  major="$(echo "$v" | cut -d. -f1)"
  minor="$(echo "$v" | cut -d. -f2)"
  if [ "$major" = "1" ]; then echo "$minor"; else echo "$major"; fi
}

echo "=============================================================="
echo " 运行环境自检 · ai-rd-platform"
echo " 操作系统：$(uname -srm)"
echo "=============================================================="

# ---------------- 1. JDK ----------------
echo ""
echo "【1】JDK（必须 17 或 21）"
if command -v java >/dev/null 2>&1; then
  JDK_MAJOR="$(java_major java)"
  JAVA_RAW="$(java -version 2>&1 | head -1)"
  if [ -n "${JDK_MAJOR:-}" ] && [ "$JDK_MAJOR" -ge 17 ] 2>/dev/null; then
    ok "java -version → $JAVA_RAW（主版本 $JDK_MAJOR）"
  else
    fail "java 主版本为 ${JDK_MAJOR:-未知}，低于 17。项目按 Java 17 编译，8/11 会报「无效的目标发行版: -release」"
    echo "         修复：安装 JDK 17 或 21，并设置 export JAVA_HOME=/path/to/jdk-17 && export PATH=\$JAVA_HOME/bin:\$PATH"
  fi
else
  fail "未找到 java 命令（PATH 中没有）"
fi

if [ -n "${JAVA_HOME:-}" ]; then
  if [ -x "$JAVA_HOME/bin/java" ]; then
    JH_MAJOR="$(java_major "$JAVA_HOME/bin/java")"
    ok "JAVA_HOME=$JAVA_HOME（其中 java 主版本 $JH_MAJOR）"
    if [ -n "${JDK_MAJOR:-}" ] && [ "$JH_MAJOR" != "$JDK_MAJOR" ]; then
      warn "JAVA_HOME 指向的 JDK（$JH_MAJOR）与 PATH 中 java（$JDK_MAJOR）不是同一个，容易混淆"
    fi
  else
    warn "JAVA_HOME 已设置但 \$JAVA_HOME/bin/java 不存在：$JAVA_HOME"
  fi
else
  warn "JAVA_HOME 未设置（若 mvn 能正常工作可忽略，但 IDE/脚本常依赖它）"
fi

# ---------------- 2. Maven ----------------
echo ""
echo "【2】Maven（必须 3.6+，且其使用的 JDK 必须 ≥17）"
if command -v mvn >/dev/null 2>&1; then
  MVN_VER="$(mvn -v 2>/dev/null | head -1 | sed -E 's/Apache Maven ([0-9.]+).*/\1/')"
  ok "Maven 版本 $MVN_VER"

  # 关键：mvn 实际生效的 JDK 未必等于 java -version 的 JDK（受 ~/.mavenrc、IDE 内置 Maven 影响）
  MVN_JDK="$(mvn -v 2>/dev/null | grep -iE 'Java version|Java 版本' | sed -E 's/.*: *([0-9]+).*/\1/' | head -1)"
  if [ -n "${MVN_JDK:-}" ]; then
    if [ "$MVN_JDK" -ge 17 ] 2>/dev/null; then
      ok "mvn 实际使用 JDK $MVN_JDK（这是编译真正生效的版本）"
    else
      fail "mvn 实际使用 JDK $MVN_JDK —— 即使 java -version 是 17+，mvn 仍会用这个版本编译，导致失败"
      echo "         修复：确认 JAVA_HOME 指向 JDK 17/21；检查 ~/.mavenrc 是否写死了旧 JDK；IDE 内需单独设置 Maven 的 JDK"
    fi
  else
    warn "无法解析 mvn 使用的 JDK 版本，请手动执行 mvn -v 查看「Java version」一行"
  fi
else
  fail "未找到 mvn 命令"
fi

# ---------------- 3. Node / npm（只在需要构建前端时用） ----------------
echo ""
echo "【3】Node / npm（仅构建前端需要；只跑现成 jar 可跳过）"
if command -v node >/dev/null 2>&1; then
  NODE_VER="$(node -v 2>/dev/null | sed 's/^v//')"
  NODE_MAJOR="$(echo "$NODE_VER" | cut -d. -f1)"
  if [ "$NODE_MAJOR" -ge 18 ] 2>/dev/null; then
    ok "node v$NODE_VER"
  else
    warn "node v$NODE_VER 低于 18，Vite 5 可能无法构建"
  fi
else
  warn "未找到 node（若只用现成 jar 不需要；若要构建前端需装 Node 18+）"
fi

if command -v npm >/dev/null 2>&1; then
  ok "npm $(npm -v 2>/dev/null)"
  # npm 私服连通性（仅提示，不阻断）
  REG="$(npm config get registry 2>/dev/null)"
  echo "         registry: $REG"
else
  [ "$(command -v node >/dev/null 2>&1 && echo yes)" = "yes" ] && warn "有 node 但未找到 npm"
fi

# ---------------- 4. 端口占用 ----------------
echo ""
echo "【4】端口占用（8080=应用，5173=前端开发服务器）"
check_port() {
  local port="$1" name="$2" used=0
  if command -v ss >/dev/null 2>&1; then
    ss -ltn 2>/dev/null | awk '{print $4}' | grep -qE "[:.]${port}$" && used=1
  elif command -v lsof >/dev/null 2>&1; then
    lsof -nP -iTCP:"$port" -sTCP:LISTEN >/dev/null 2>&1 && used=1
  else
    (echo >/dev/tcp/127.0.0.1/"$port") >/dev/null 2>&1 && used=1
  fi
  if [ "$used" = "1" ]; then
    warn "端口 $port（$name）已被占用，启动会失败。查占用进程：lsof -nP -i:$port 或 ss -ltnp | grep :$port"
  else
    ok "端口 $port（$name）空闲"
  fi
}
check_port 8080 "应用"
check_port 5173 "前端 dev"

# ---------------- 5. 项目产物 ----------------
echo ""
echo "【5】项目产物"
if [ -f "backend/pom.xml" ]; then ok "backend/pom.xml 存在"; else fail "当前目录不像项目根（缺 backend/pom.xml）"; fi

if [ -f "frontend/dist/index.html" ]; then
  ok "frontend/dist 已构建（$(find frontend/dist -type f | wc -l | tr -d ' ') 个文件）"
else
  warn "frontend/dist 缺失 —— 直接 mvn 打包后访问 8080 会 404/白屏。先执行：cd frontend && npm ci --include=dev && npm run build"
fi

JAR="$(ls backend/target/ai-rd-platform-*.jar 2>/dev/null | grep -v original | head -1)"
if [ -n "$JAR" ]; then
  ok "已打包：$JAR（$(du -h "$JAR" | cut -f1)）"
else
  warn "尚未打包（backend/target 下无 jar），需执行 mvn clean package 或 ./build-all.sh"
fi

if [ -d "frontend/node_modules" ]; then
  ok "frontend/node_modules 已安装"
else
  warn "frontend/node_modules 缺失，构建前端前需 npm install"
fi

# ---------------- 6. 磁盘空间 ----------------
echo ""
echo "【6】磁盘可用空间"
AVAIL_KB="$(df -Pk . 2>/dev/null | awk 'NR==2{print $4}')"
if [ -n "${AVAIL_KB:-}" ]; then
  AVAIL_GB=$((AVAIL_KB / 1024 / 1024))
  if [ "$AVAIL_GB" -ge 2 ]; then
    ok "当前分区可用约 ${AVAIL_GB}GB（构建需 ~1.5GB：node_modules 211M + target 103M + jar 94M）"
  else
    warn "当前分区可用仅 ${AVAIL_GB}GB，构建可能因空间不足失败"
  fi
fi

# ---------------- 汇总 ----------------
echo ""
echo "=============================================================="
echo " 结果：OK $OK 项 / WARN $WARN 项 / FAIL $FAIL 项"
if [ "$FAIL" -gt 0 ]; then
  echo " 结论：❌ 存在阻断项，请先按上面 [FAIL] 的提示修复"
  echo "=============================================================="
  exit 1
elif [ "$WARN" -gt 0 ]; then
  echo " 结论：⚠️  可运行，但建议处理上面的 [WARN]"
  echo "=============================================================="
  exit 0
else
  echo " 结论：✅ 环境就绪"
  echo "=============================================================="
  exit 0
fi
