package com.bank.aird.config;

import org.h2.store.fs.FilePath;
import org.junit.jupiter.api.Assumptions;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Files;
import java.nio.file.Path;
import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.ResultSet;
import java.sql.Statement;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * 钉住 {@link H2WritablePathBootstrap} 的行为。
 *
 * <p>存在理由：为了修「已存在的库被判只读」，{@code application.yml} 的前缀从 {@code file:}
 * 改成了 {@code wr:}，两条既有断言随之从「必须 file:」放宽到「file: 或 wr:」。
 * <b>放宽断言必须同时补上新行为的正向判据</b>，否则就是"改测试让代码变绿"。</p>
 *
 * <p>本类只证明四件事：</p>
 * <ol>
 *   <li>{@code wr:} 下落到了包装类，而 {@code file:} 仍是原生实现（没有污染全局）；</li>
 *   <li>包装类的 {@code canWrite()} 与环境无关，恒为 {@code true}；</li>
 *   <li><b>端到端</b>：{@code wr:} 建的库，关闭后重开仍能写入并读回（数据真的留住了）；</li>
 *   <li>本机探测确实失效——这一条带 {@code assume}：探测正常的机器上会跳过，
 *       因为那种环境里"原生也返回 true"，差异不存在，硬断会假红。</li>
 * </ol>
 */
class H2WritablePathBootstrapTest {

    @BeforeAll
    static void register() {
        // 测试不走 AirdApplication.main，所以这里手动注册一次（幂等）
        H2WritablePathBootstrap.register();
    }

    @Test
    @DisplayName("wr: 命中包装类，file: 仍是原生实现——兼容层不污染其它前缀")
    void schemeRouting() {
        FilePath wr = new H2WritablePathBootstrap.WritableFilePath().getPath("wr:C:/tmp/x");
        assertEquals(H2WritablePathBootstrap.WritableFilePath.class, wr.getClass(),
                "wr: 必须路由到包装类");

        FilePath nativeFile = FilePath.get("file:C:/tmp/x");
        assertNotEquals(H2WritablePathBootstrap.WritableFilePath.class, nativeFile.getClass(),
                "file: 不能被包装类接管（否则影响面会扩大到所有 H2 文件库）");
    }

    @Test
    @DisplayName("canWrite 恒 true，与运行环境无关")
    void canWriteIsAlwaysTrue(@TempDir Path dir) {
        String abs = dir.toAbsolutePath().toString().replace('\\', '/');
        FilePath wr = new H2WritablePathBootstrap.WritableFilePath().getPath("wr:" + abs + "/whatever");
        assertTrue(wr.canWrite(), "兼容层的唯一职责就是不再让探测决定可写性");
    }

    @Test
    @DisplayName("端到端：wr: 建的库，重开后仍能写入（数据留得住）")
    void fileDatabaseIsWritableAfterReopen(@TempDir Path dir) throws Exception {
        String abs = dir.toAbsolutePath().toString().replace('\\', '/');
        String url = "jdbc:h2:wr:" + abs + "/persist;MODE=MySQL;DATABASE_TO_LOWER=TRUE";

        try (Connection c = DriverManager.getConnection(url, "sa", "")) {
            Statement s = c.createStatement();
            s.execute("create table if not exists t(a int, b varchar(32))");
            s.execute("insert into t values(1,'first-run')");
        }

        // 第二次连接 = H2 眼里的"重开已存在的库"，正是原本会被判只读的时刻
        try (Connection c = DriverManager.getConnection(url, "sa", "")) {
            Statement s = c.createStatement();
            s.execute("insert into t values(2,'after-reopen')");
            try (ResultSet rs = s.executeQuery("select count(*) from t")) {
                rs.next();
                assertEquals(2, rs.getInt(1), "第一次写入的数据必须还在（否则等于每次重启清空）");
            }
            try (ResultSet rs = s.executeQuery("select count(*) from t where b='first-run'")) {
                rs.next();
                assertEquals(1, rs.getInt(1), "重开后第一次写的那一行必须仍能查到");
            }
        }

        assertTrue(Files.exists(dir.resolve("persist.mv.db")), "库文件必须真的落盘");
    }

    @Test
    @DisplayName("本机探测确实失效时，原生实现与兼容层的判断必须不同")
    void nativeImplementationDisagreesOnlyWhenProbeIsBroken(@TempDir Path dir) throws Exception {
        Path probe = dir.resolve("probe.txt");
        Files.writeString(probe, "x");
        Assumptions.assumeFalse(Files.isWritable(probe),
                "本机 Files.isWritable 正常，兼容层没有必要——跳过差异证明（不是失败）");

        String abs = probe.toAbsolutePath().toString().replace('\\', '/');
        FilePath nativeFile = FilePath.get("file:" + abs);
        assertFalse(nativeFile.canWrite(),
                "探测失效的机器上，原生实现必须返回 false —— 这正是「库被判只读」的来源");
        assertTrue(new H2WritablePathBootstrap.WritableFilePath().getPath("wr:" + abs).canWrite());
    }
}
