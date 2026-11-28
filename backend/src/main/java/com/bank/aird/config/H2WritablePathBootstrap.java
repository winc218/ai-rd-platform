package com.bank.aird.config;

import org.h2.store.fs.FilePath;
import org.h2.store.fs.FilePathWrapper;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;

/**
 * H2 文件库的「可写性探测失效」兼容层。
 *
 * <h2>它解决的是什么问题</h2>
 *
 * <p>H2 2.x 打开一个<b>已经存在</b>的库文件时，会先问 {@code FilePathDisk.canWrite()}，
 * 而它的实现只有一句：{@code Files.isWritable(Paths.get(name))}（javap 反编译
 * {@code org.h2.store.fs.disk.FilePathDisk} 可复现）。</p>
 *
 * <p><b>在某些 Windows 环境里，这个 API 对明明能写的目录也返回 {@code false}</b>。实测本机：
 * {@code Files.writeString} / {@code open(READ,WRITE)} / {@code tryLock} / {@code mmap} 全部成功，
 * {@code new File(p).canWrite()} 也是 {@code true}，唯独 {@code Files.isWritable} 恒为 {@code false}；
 * 把目录 ACL 清成只剩当前用户完全控制、乃至把进程提出工具沙箱，结果都不变。</p>
 *
 * <p>于是 H2 把库判成 {@code readOnly}，症状是<b>「第一次建库能写，重启后一切写入都报
 * The database is read only」</b>——新建时文件还不存在，H2 走创建分支不问 {@code canWrite}；
 * 重开时才问，一问就错。</p>
 *
 * <h2>它做了什么</h2>
 *
 * <p>注册一个自定义 H2 文件系统前缀 {@code wr:}，<b>只有 {@link FilePathWrapper#canWrite()}
 * 返回 {@code true}，其余全部委托给 H2 原生的 {@code FilePathDisk}</b>（路径解析、流、锁、映射
 * 一行没改）。配合 {@code application.yml} 里的 {@code jdbc:h2:wr:${app.data.dir}/aird}，
 * H2 就不再因为一次错误的探测而整库降级为只读。</p>
 *
 * <h2>它不影响什么</h2>
 *
 * <ul>
 *   <li><b>MySQL 部署</b>：{@code application-mysql.yml} 覆盖了 {@code spring.datasource.url}，
 *       完全不走 {@code wr:}，也不加载本类的任何逻辑（H2 类虽在 classpath，但不参与）。</li>
 *   <li><b>测试</b>：{@code src/test/resources/application-test.yml} 用 {@code jdbc:h2:mem:}，
 *       内存库没有文件可探测，本类不参与。</li>
 *   <li><b>正常环境</b>：{@code canWrite()} 本来就会返回 {@code true}，这里只是跳过一次探测，
 *       行为与原来一致。</li>
 * </ul>
 *
 * <h2>它的边界（必须写清，否则会被当成全域保证）</h2>
 *
 * <ul>
 *   <li>它<b>不能</b>让真正只读的介质变可写。那种情况下 H2 不再提前报
 *       {@code The database is read only}，而是在真正写入时抛 IO 异常——
 *       <b>错误更晚，但也更真实</b>（前者是探测的猜测，后者是写入的事实）。</li>
 *   <li>它<b>只</b>对 {@code jdbc:h2:wr:...} 生效。若哪天有人把 URL 改回 {@code jdbc:h2:file:...}，
 *       本类不参与，症状会原样复现。</li>
 *   <li>注册必须发生在<b>第一次 H2 连接之前</b>，所以调用点在 {@link AirdApplication#main} 的首行，
 *       而不是某个 {@code @Component}（Bean 初始化晚于数据源）。</li>
 * </ul>
 *
 * @see <a href="https://h2database.com/html/features.html">H2 FilePath / 文件系统抽象</a>
 */
public final class H2WritablePathBootstrap {

    /** 自定义前缀。URL 里写作 {@code jdbc:h2:wr:<path>}。 */
    public static final String SCHEME = "wr";

    private static final Logger log = LoggerFactory.getLogger(H2WritablePathBootstrap.class);

    private H2WritablePathBootstrap() {
    }

    /**
     * 注册 {@code wr:} 前缀，并做一次「探测是否失效」的自检（只影响日志，不影响行为）。
     *
     * <p>幂等：重复调用只是覆盖同一个 scheme 键。</p>
     */
    public static void register() {
        FilePath.register(new WritableFilePath());
        log.info("H2 文件系统前缀已注册：{}:（数据源 URL 若为 jdbc:h2:{}:... 则生效）", SCHEME, SCHEME);
        probeWritabilityApi();
    }

    /**
     * 自检：本机的 {@code Files.isWritable} 到底可不可信。
     *
     * <p>只写日志。之所以要打这一行，是因为「库被判只读」现场最难回答的问题是
     * <b>「到底是介质只读，还是探测坏了」</b>——有这行日志，一眼可判。</p>
     */
    private static void probeWritabilityApi() {
        Path probe = Paths.get(System.getProperty("java.io.tmpdir", "."))
                .resolve(".aird-writable-probe-" + System.nanoTime());
        try {
            Files.writeString(probe, "1");
            boolean apiSaysWritable = Files.isWritable(probe);
            if (apiSaysWritable) {
                log.debug("可写性探测正常（Files.isWritable=true），本兼容层对当前环境无实际作用");
            } else {
                log.warn("检测到本机 Files.isWritable 对可写文件返回 false —— "
                        + "H2 会据此把已存在的库判成只读。已通过 {}: 前缀跳过该探测。", SCHEME);
            }
        } catch (IOException | RuntimeException e) {
            log.warn("可写性自检未完成（{}）；若后续出现「The database is read only」，"
                    + "请先确认介质真实可写，再检查数据源 URL 是否使用了 {}: 前缀。", e.toString(), SCHEME);
        } finally {
            try {
                Files.deleteIfExists(probe);
            } catch (IOException ignore) {
                // 自检残留文件不影响业务
            }
        }
    }

    /**
     * 除 {@code canWrite()} 外全部委托原生实现的前缀包装。
     *
     * <p>只覆写三处：scheme 名、前缀、{@code canWrite}。其它方法（size/exists/moveTo/
     * newDirectoryStream/...）都由 {@link FilePathWrapper} 转发给 base。</p>
     */
    public static final class WritableFilePath extends FilePathWrapper {

        @Override
        public String getScheme() {
            // 不带冒号：H2 的 FilePath.get 用 path.substring(0, indexOf(':')) 作键
            return SCHEME;
        }

        @Override
        protected String getPrefix() {
            return SCHEME + ":";
        }

        @Override
        public FilePathWrapper getPath(String path) {
            // 剥掉 "wr:" 后交给 H2 的原生查找（通常落到 FilePathDisk）
            return new WritableFilePath().wrap(FilePath.get(path.substring(SCHEME.length() + 1)));
        }

        /**
         * 唯一的目的：不再依赖 {@code Files.isWritable}。
         *
         * <p>返回 {@code true} 不等于"保证能写"——它只是不再用一次不可靠的探测去
         * 替真实写入下结论；能不能写，由随后的真实 IO 说了算。</p>
         */
        @Override
        public boolean canWrite() {
            return true;
        }
    }
}
