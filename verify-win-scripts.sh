#!/usr/bin/env bash
# ==============================================================================
# verify-win-scripts.sh —— Windows 入口脚本静态校验（在 Linux 侧运行，供复核用）
# ------------------------------------------------------------------------------
# 校验项（对应本次 Windows 平台 Bug 的根治要求）：
#   [A] 换行符：每个 .bat / .ps1 / .cmd 必须 CRLF 全覆盖（不得存在以 LF 结尾的行）
#   [B] 编码：  .ps1 必须带 UTF-8 BOM（EF BB BF），否则 PowerShell 5.1 按 GBK 解码
#               → 中文注释/字符串乱码，甚至报 Unexpected token
#   [C] 编码：  .bat 必须「无」BOM，否则首行变成 "﻿@echo off"，cmd 报
#               「'' 不是内部或外部命令」
#   [D] 中文安全：.bat 的 chcp 65001 之前的行必须全部是纯 ASCII
#                且 @echo off 必须是第一行、chcp 必须在它之后
#   [E] 质量门：.ps1 用 pwsh（PS7 解析器）做语法解析，$errs.Count 必须为 0
#               （若环境无 pwsh 则标记 SKIP，不视为失败）
#
# 用法：
#   ./verify-win-scripts.sh          # 校验本目录
#   ./verify-win-scripts.sh /path    # 校验指定目录
# 退出码：0=全部 PASS；1=存在 FAIL；2=用法/环境错误
# ==============================================================================
set -u

SCRIPT_DIR=$(cd "$(dirname "${BASH_SOURCE[0]:-$0}")" && pwd)
TARGET_DIR=${1:-$SCRIPT_DIR}
cd "$TARGET_DIR" 2>/dev/null || { printf '错误：目录不存在 %s\n' "$TARGET_DIR" >&2; exit 2; }

# 字节级比较统一用 C 语言环境，避免多字节字符干扰 awk/tr 的判断
export LC_ALL=C

PASS_CNT=0
FAIL_CNT=0

say_pass() { PASS_CNT=$((PASS_CNT + 1)); printf '    PASS  %s\n' "$*"; }
say_fail() { FAIL_CNT=$((FAIL_CNT + 1)); printf '    FAIL  %s\n' "$*"; }
say_skip() { printf '    SKIP  %s\n' "$*"; }
say_info() { printf '          %s\n' "$*"; }

# ------------------------------------------------------------------------------
# 0. 清单：必需存在的入口脚本
# ------------------------------------------------------------------------------
printf '================================================================\n'
printf ' Windows 入口脚本校验 · %s\n' "$TARGET_DIR"
printf '================================================================\n\n'

printf '[0] 必需文件清单\n'
REQUIRED="check-env.bat check-env.ps1 build-all.bat make-delivery.bat make-delivery.ps1 sync.bat sync.ps1"
for f in $REQUIRED; do
    if [ -f "$f" ]; then say_pass "存在 $f"; else say_fail "缺失 $f"; fi
done
printf '\n'

# ------------------------------------------------------------------------------
# 收集待校验脚本：排除构建产物与交付包目录（避免把旧副本算进来）
# ------------------------------------------------------------------------------
FILES=$(find . \
    -path ./node_modules -prune -o \
    -path ./.git -prune -o \
    -path ./_delivery -prune -o \
    -path ./_archive -prune -o \
    -path '*/.git' -prune -o \
    -path '*/node_modules' -prune -o \
    -path '*/target' -prune -o \
    -path '*/dist' -prune -o \
    -type f \( -name '*.bat' -o -name '*.ps1' -o -name '*.cmd' \) -print | sort)

if [ -z "$FILES" ]; then
    printf '[!] 未找到任何 .bat/.ps1/.cmd 文件\n'
    exit 1
fi

# ------------------------------------------------------------------------------
# 逐个文件校验
# ------------------------------------------------------------------------------
for FILE in $FILES; do
    printf '[%s]\n' "$FILE"

    EXT=${FILE##*.}
    case "$EXT" in
        ps1|psm1|psd1) KIND=ps ;;
        *)             KIND=bat ;;
    esac

    # ---- [A] 换行符 CRLF 全覆盖 ----
    TOTAL_LINES=$(awk 'END { print NR + 0 }' "$FILE")
    BAD_LF=$(awk '{ if (substr($0, length($0), 1) != "\r") n++ } END { print n + 0 }' "$FILE")
    if [ "$TOTAL_LINES" -eq 0 ]; then
        say_fail "[A] 文件为空"
    elif [ "$BAD_LF" -eq 0 ]; then
        say_pass "[A] 换行符：CRLF 全覆盖（$TOTAL_LINES 行）"
    else
        say_fail "[A] 换行符：$BAD_LF/$TOTAL_LINES 行的换行不以 CR 结尾（纯 LF）"
        awk '{ if (substr($0, length($0), 1) != "\r") { printf "          -> 第 %d 行缺 CR\n", NR; c++; if (c >= 5) { print "          -> ……（最多列 5 行）"; exit } } }' "$FILE"
    fi

    # ---- 文件头三字节（BOM 判定用）----
    HEAD3=$(od -An -tx1 -N3 "$FILE" | tr -d ' \n')

    if [ "$KIND" = "ps" ]; then
        # ---- [B] .ps1 必须 UTF-8 with BOM ----
        if [ "$HEAD3" = "efbbbf" ]; then
            say_pass "[B] 编码：UTF-8 with BOM（EF BB BF）"
        else
            say_fail "[B] 编码：缺少 UTF-8 BOM（实际头三字节 $HEAD3），Windows PowerShell 5.1 会按 GBK 解码导致中文乱码/语法错误"
        fi
        # ---- 附加：UTF-8 合法性（有 iconv 才查）----
        if command -v iconv >/dev/null 2>&1; then
            if iconv -f UTF-8 -t UTF-8 "$FILE" >/dev/null 2>&1; then
                say_pass "[B+] 文件内容为合法 UTF-8 字节序列"
            else
                say_fail "[B+] 文件内容不是合法 UTF-8（存在非法字节序列）"
            fi
        else
            say_skip "[B+] 无 iconv，跳过 UTF-8 合法性检查"
        fi
    else
        # ---- [C] .bat 绝对不能有 BOM ----
        if [ "$HEAD3" = "efbbbf" ]; then
            say_fail "[C] 编码：.bat 含 UTF-8 BOM，首行会变成 \"﻿@echo off\"，cmd 报「'' 不是内部或外部命令」"
        else
            say_pass "[C] 编码：无 BOM（首字节 $(printf '%s' "$HEAD3" | cut -c1-2)，正确）"
        fi

        # ---- [D-1] 第一行必须是 @echo off ----
        FIRST_LINE=$(head -n 1 "$FILE" | tr -d '\r\n')
        if [ "$FIRST_LINE" = "@echo off" ]; then
            say_pass "[D-1] 第一行为 \"@echo off\""
        else
            say_fail "[D-1] 第一行不是 \"@echo off\"（实际：$FIRST_LINE）"
        fi

        # ---- [D-2] chcp 65001 位置 ----
        CHCP_LINE=$(awk '{ l = $0; sub(/\r$/, "", l); if (l ~ /^[ \t]*chcp[ \t]+65001/) { print NR; exit } }' "$FILE")
        if [ -z "$CHCP_LINE" ]; then
            say_fail "[D-2] 未找到 \"chcp 65001\" 行"
        else
            say_pass "[D-2] \"chcp 65001\" 位于第 $CHCP_LINE 行"
            BEFORE=$((CHCP_LINE - 1))
            if [ "$BEFORE" -gt 0 ]; then
                # ---- [D-3] chcp 之前的行必须全为 ASCII ----
                NON_ASCII_BYTES=$(head -n "$BEFORE" "$FILE" | tr -d '\000-\177' | wc -c | tr -d ' ')
                if [ "$NON_ASCII_BYTES" -eq 0 ]; then
                    say_pass "[D-3] chcp 之前的 $BEFORE 行全部为纯 ASCII"
                else
                    say_fail "[D-3] chcp 之前有 $NON_ASCII_BYTES 个非 ASCII 字节（cmd 会按 GBK 解析，中文注释/输出必须移到 chcp 之后）"
                    head -n "$BEFORE" "$FILE" | awk '{ l = $0; sub(/\r$/, "", l); if (l ~ /[^\t -~]/) printf "          -> 第 %d 行含非 ASCII：%s\n", NR, l }'
                fi
            else
                say_pass "[D-3] chcp 就是第一条实际执行的命令，无前置行"
            fi

            # ---- [D-4] @echo off 与 chcp 之间不得有其它可执行命令 ----
            GAP_CMDS=$(head -n "$BEFORE" "$FILE" | tail -n +2 | tr -d '\r' \
                | grep -v -E '^[[:space:]]*$' | grep -v -i -E '^[[:space:]]*rem([[:space:]]|$)' | wc -l | tr -d ' ')
            if [ "$GAP_CMDS" -eq 0 ]; then
                say_pass "[D-4] @echo off 与 chcp 之间只有空行/rem 注释（无可执行命令）"
            else
                say_fail "[D-4] @echo off 与 chcp 之间有 $GAP_CMDS 行非注释命令（chcp 必须是第一条实际执行的命令）"
                head -n "$BEFORE" "$FILE" | tail -n +2 | tr -d '\r' \
                    | grep -v -E '^[[:space:]]*$' | grep -v -i -E '^[[:space:]]*rem([[:space:]]|$)' \
                    | sed 's/^/          -> /'
            fi
        fi
    fi

    printf '\n'
done

# ------------------------------------------------------------------------------
# [E] .ps1 语法解析（pwsh = PowerShell 7 解析器，最接近 Windows 侧的真实语法检查）
# ------------------------------------------------------------------------------
printf '[E] .ps1 语法解析（pwsh）\n'
if command -v pwsh >/dev/null 2>&1; then
    for FILE in $FILES; do
        case "$FILE" in
            *.ps1|*.psm1|*.psd1) ;;
            *) continue ;;
        esac
        ABS=$(cd "$(dirname "$FILE")" && pwd)/$(basename "$FILE")
        OUT=$(pwsh -NoProfile -Command "
            \$errs = \$null
            [void][System.Management.Automation.Language.Parser]::ParseFile('$ABS', [ref]\$null, [ref]\$errs)
            if (\$errs.Count -eq 0) {
                Write-Output 'PARSE_OK'
            } else {
                Write-Output ('PARSE_ERR_COUNT=' + \$errs.Count)
                foreach (\$e in \$errs) {
                    Write-Output ('  line ' + \$e.Extent.StartLineNumber + ': ' + \$e.Message)
                }
            }
        " 2>&1)
        if printf '%s' "$OUT" | grep -q 'PARSE_OK'; then
            say_pass "[E] $FILE 解析通过（errors=0）"
        else
            say_fail "[E] $FILE 解析失败"
            printf '%s\n' "$OUT" | sed 's/^/          /'
        fi
    done
else
    say_skip "[E] 无 pwsh，跳过语法解析"
fi
printf '\n'

# ------------------------------------------------------------------------------
# 汇总
# ------------------------------------------------------------------------------
printf '================================================================\n'
printf ' 汇总：PASS %d 项 / FAIL %d 项\n' "$PASS_CNT" "$FAIL_CNT"
if [ "$FAIL_CNT" -eq 0 ]; then
    printf ' 结论：PASS —— Windows 入口脚本满足 CRLF / BOM / chcp 前置 ASCII 约束\n'
    printf '================================================================\n'
    exit 0
else
    printf ' 结论：FAIL —— 请修复上面标记为 FAIL 的项\n'
    printf '================================================================\n'
    exit 1
fi
