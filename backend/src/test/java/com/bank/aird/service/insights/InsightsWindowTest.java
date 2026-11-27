package com.bank.aird.service.insights;

import com.bank.aird.common.BusinessException;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * 时间窗边界与时区（AC11 + 设计 §8.4）。
 *
 * <p><b>为什么这些断言必须存在</b>：日界错 8 小时不会有任何报错，页面上也不会有任何异常迹象——
 * 只是"近 7 天新建 3 个"变成了 2 个。这类错只能靠把边界钉死在具体瞬时上才能发现。</p>
 *
 * <p>基准场景（与 AC11 一致）：今天 = <b>北京时间 2026-11-26</b>，windowDays = 7。</p>
 * <pre>
 *   fromInclusive = 2026-11-20 00:00 +08:00 = 2026-11-19T16:00:00Z
 *   toExclusive   = 2026-11-27 00:00 +08:00 = 2026-11-26T16:00:00Z
 * </pre>
 */
class InsightsWindowTest {

    /** 北京时间 2026-11-26 10:00（不是 UTC 的 11-26 10:00）。 */
    private static final Instant NOW = beijing("2026-11-26T10:00:00");

    private static Instant beijing(String localDateTime) {
        return OffsetDateTime.parse(localDateTime + "+08:00").toInstant();
    }

    @Test
    @DisplayName("AC11-①：北京时间 2026-11-26 00:00:00 命中（左闭）")
    void hitsAtStartOfToday() {
        InsightsWindow window = InsightsWindow.of(7, NOW);
        assertTrue(window.contains(beijing("2026-11-26T00:00:00")),
                "窗口必须包含今天零点；不含说明 from 用的是 UTC 日界（差 8 小时）");
    }

    @Test
    @DisplayName("AC11-②：北京时间 2026-11-26 23:59:59 命中（今天最后一秒仍在本期内）")
    void hitsAtEndOfToday() {
        InsightsWindow window = InsightsWindow.of(7, NOW);
        assertTrue(window.contains(beijing("2026-11-26T23:59:59")),
                "今天 23:59:59 必须命中：否则「近 7 天」实际只有 6 天多一点");
    }

    @Test
    @DisplayName("AC11-③：北京时间 2026-11-19 23:59:59 不命中（早于窗口下界一秒）")
    void missesOneSecondBeforeWindow() {
        InsightsWindow window = InsightsWindow.of(7, NOW);
        assertFalse(window.contains(beijing("2026-11-19T23:59:59")),
                "窗口下界是 11-20 00:00（含），11-19 23:59:59 必须在窗口外；"
                        + "若命中说明窗口取成了 D-N 而不是 D-(N-1)");
    }

    @Test
    @DisplayName("窗口边界：from=2026-11-19T16:00Z、to=2026-11-26T16:00Z（北京时间零点换算成 UTC）")
    void windowBoundsAreBeijingMidnightsInUtc() {
        InsightsWindow window = InsightsWindow.of(7, NOW);
        assertEquals(Instant.parse("2026-11-19T16:00:00Z"), window.fromInclusive(),
                "北京时间 11-20 00:00 == UTC 11-19 16:00");
        assertEquals(Instant.parse("2026-11-26T16:00:00Z"), window.toExclusive(),
                "北京时间 11-27 00:00 == UTC 11-26 16:00（左闭右开）");
        assertEquals("Asia/Shanghai", window.zoneLabel(), "时区标签由服务端给出，前端不硬编码");
        assertEquals(7, window.windowDays());
    }

    @Test
    @DisplayName("上一窗口与本期等长且紧邻：prevTo == from，长度相同（环比才可比）")
    void previousWindowIsAdjacentAndEqualLength() {
        for (int days : List.of(7, 30, 90)) {
            InsightsWindow window = InsightsWindow.of(days, NOW);
            assertEquals(window.fromInclusive(), window.prevToExclusive(),
                    days + " 天：上一窗口的终点必须正好是本期起点（紧邻，无重叠无空隙）");
            long currentLength = window.toExclusive().getEpochSecond() - window.fromInclusive().getEpochSecond();
            long previousLength = window.prevToExclusive().getEpochSecond()
                    - window.prevFromInclusive().getEpochSecond();
            assertEquals(currentLength, previousLength,
                    days + " 天：两个窗口必须等长，否则「较上期 +3」是 7 天比 8 天");
        }
    }

    @Test
    @DisplayName("窗口长度必须正好是 N 个自然日（含今天）")
    void windowLengthIsExactlyNDays() {
        assertEquals(7L * 86_400L,
                InsightsWindow.of(7, NOW).toExclusive().getEpochSecond()
                        - InsightsWindow.of(7, NOW).fromInclusive().getEpochSecond());
        assertEquals(30L * 86_400L,
                InsightsWindow.of(30, NOW).toExclusive().getEpochSecond()
                        - InsightsWindow.of(30, NOW).fromInclusive().getEpochSecond());
        assertEquals(90L * 86_400L,
                InsightsWindow.of(90, NOW).toExclusive().getEpochSecond()
                        - InsightsWindow.of(90, NOW).fromInclusive().getEpochSecond());
    }

    @Test
    @DisplayName("UTC 与北京跨日：UTC 11-25 17:00 属于北京 11-26，应落在窗口内")
    void utcInstantMapsToBeijingDay() {
        InsightsWindow window = InsightsWindow.of(7, NOW);
        // UTC 11-25 17:00 == 北京 11-26 01:00：按 UTC 算"昨天"，按北京算"今天"
        assertTrue(window.contains(Instant.parse("2026-11-25T17:00:00Z")),
                "这条正是 D-3（jdbc.time_zone 未配）的体检点：若它落到窗口外，说明有人按 UTC 切日界");
    }

    @Test
    @DisplayName("非法窗口天数：7 / 30 / 90 之外的值为 400（与 API 边界同一句文案）")
    void unsupportedWindowDaysRejected() {
        BusinessException ex = assertThrows(BusinessException.class,
                () -> InsightsWindow.of(15, NOW));
        assertEquals(400, ex.getCode());
        assertEquals("windowDays 仅支持 7 / 30 / 90", ex.getMessage());
    }

    @Test
    @DisplayName("fromMinusDays：回溯仍按北京零点对齐（Q-AUDIT 的 lookbackFrom）")
    void fromMinusDaysKeepsBeijingMidnight() {
        InsightsWindow window = InsightsWindow.of(7, NOW);
        // 本期 from = 北京 11-20 00:00，往前 90 天 = 北京 08-22 00:00 = UTC 08-21T16:00
        assertEquals(Instant.parse("2026-08-21T16:00:00Z"), window.fromMinusDays(90));
    }

    @Test
    @DisplayName("daysBetween：起点晚于截止时返回 0，不返回负数（数据异常不该变成负天数）")
    void daysBetweenClampsNegative() {
        assertEquals(2.0, InsightsWindow.daysBetween(beijing("2026-11-24T00:00:00"),
                beijing("2026-11-26T00:00:00")), 1e-9);
        assertEquals(0.0, InsightsWindow.daysBetween(beijing("2026-11-27T00:00:00"),
                beijing("2026-11-26T00:00:00")), 1e-9);
        assertEquals(0.0, InsightsWindow.daysBetween(null, NOW), 1e-9);
    }

    // ==================== 时区纪律 ====================

    @Test
    @DisplayName("时区：INSIGHTS_ZONE 必须是 Asia/Shanghai 常量")
    void zoneIsShanghaiConstant() {
        assertEquals("Asia/Shanghai", InsightsWindow.INSIGHTS_ZONE.getId(),
                "D3 定死：唯一时区出口，用 systemDefault 会让同一个 jar 在不同机器上给出不同日报");
    }

    /**
     * 源码级闸门：{@code service/insights} 包里任何文件都不得出现 {@code systemDefault} 调用。
     *
     * <p><b>本断言是时区纪律的唯一有效兜底。</b>行为断言（上面那 12 条边界）在 {@code TZ=+08}
     * 的机器上对 {@code ZoneId.systemDefault()} 与 {@code Asia/Shanghai} 给出<b>完全相同</b>的结果
     * ——QA 变异 V3 实测：把 {@code INSIGHTS_ZONE} 换成 {@code systemDefault()} 后，
     * 11 条边界断言全部通过，只有本断言变红。删掉它，这个纪律就只剩文档。</p>
     *
     * <p>这条与本仓另一条护栏正好互补：{@code InsightsSqlPortabilityTest} 那种"字符串匹配"通常
     * 证明不了运行时行为，但在这里，<b>被测对象恰恰就是"源码里写了什么"</b>，所以字符串闸门是唯一
     * 能穿透"开发机时区恰好等于目标时区"这层巧合的手段。</p>
     *
     * <p><b>为什么扫源码而不是反射</b>：反射能看到字段/方法，看不到"某处临时取了一下系统时区"。
     * 而后者正是最常见的写法（{@code LocalDate.now()} / {@code ZoneId.systemDefault()} 顺手就来）。</p>
     *
     * <p>注释会被剥掉再判——类注释里写了"禁止 systemDefault"这句纪律本身不该被判红。</p>
     */
    @Test
    @DisplayName("源码闸门：service/insights 全包不含 systemDefault 调用（时区纪律的唯一有效兜底）")
    void noSystemDefaultAnywhereInInsightsPackage() throws IOException {
        Path dir = Path.of("src", "main", "java", "com", "bank", "aird", "service", "insights");
        assertTrue(Files.isDirectory(dir), "找不到看板源码目录，工作目录可能是 " + Path.of("").toAbsolutePath());

        List<Path> files;
        try (var stream = Files.list(dir)) {
            files = stream.filter(p -> p.toString().endsWith(".java")).toList();
        }
        assertFalse(files.isEmpty(), "目录里没有 java 文件，路径可能没定对：" + dir);

        for (Path file : files) {
            String code = stripComments(Files.readString(file, StandardCharsets.UTF_8));
            assertFalse(code.contains("systemDefault"),
                    file.getFileName() + " 里出现了 systemDefault —— 看板日界只允许走 "
                            + "InsightsWindow.INSIGHTS_ZONE（D3）");
        }
    }

    /** 剥掉行注释与块注释（保留换行，便于报错定位）。 */
    private static String stripComments(String src) {
        StringBuilder out = new StringBuilder(src.length());
        int i = 0;
        int n = src.length();
        while (i < n) {
            char c = src.charAt(i);
            if (c == '/' && i + 1 < n && src.charAt(i + 1) == '/') {
                while (i < n && src.charAt(i) != '\n') {
                    i++;
                }
            } else if (c == '/' && i + 1 < n && src.charAt(i + 1) == '*') {
                i += 2;
                while (i + 1 < n && !(src.charAt(i) == '*' && src.charAt(i + 1) == '/')) {
                    if (src.charAt(i) == '\n') {
                        out.append('\n');
                    }
                    i++;
                }
                i = Math.min(n, i + 2);
            } else if (c == '"' || c == '\'') {
                char quote = c;
                i++;
                while (i < n) {
                    char d = src.charAt(i);
                    if (d == '\\' && i + 1 < n) {
                        i += 2;
                        continue;
                    }
                    i++;
                    if (d == quote) {
                        break;
                    }
                }
            } else {
                out.append(c);
                i++;
            }
        }
        return out.toString();
    }
}
