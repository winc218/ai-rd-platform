package com.bank.aird.service.report;

import org.springframework.stereotype.Component;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.function.Predicate;
import java.util.zip.ZipEntry;
import java.util.zip.ZipInputStream;

/**
 * 仓库归档的<b>定向读取器</b>：只把命中的 entry 物化成字节，其余一律不读。
 *
 * <h3>为什么不复用 {@code RepoIndexService#unzip}</h3>
 * <p>那个实现是给「把整棵源码树读进内存建索引」用的，所以它对每个 entry 都
 * {@code zis.readAllBytes()}。本类的场景完全不同：我们要的是<b>两三个已知路径下的文件</b>，
 * 面对的可能是一个 200MB 的归档。沿用「每 entry 全读」会在接收报告这个同步请求里
 * 把整个仓库展开一遍——既慢又可能直接把堆撑爆，而真正需要的内容只有几十 KB。</p>
 *
 * <p>区别不只是性能：它决定了「5 万个条目的 zip」这种输入是<b>结构性地</b>不会 OOM，
 * 还是「正常情况不会，特殊情况会」。{@link Scan#entriesMaterialized()} 把这个区别变成
 * 可断言的数字——测试用它可以证明「没有对每个 entry 都 readAllBytes」。</p>
 *
 * <h3>三道上限（缺一个都能被打穿）</h3>
 * <ol>
 *   <li><b>单文件上限</b>：超过就跳过并记进 {@link Scan#oversized()}，不继续往内存里堆；</li>
 *   <li><b>条目总数上限</b>：防 zip 炸弹/畸形归档把 while 循环拖死；</li>
 *   <li><b>非命中不读</b>：不发财的 entry 连字节都不碰（{@code getNextEntry} 自带 skip 语义）。</li>
 * </ol>
 */
@Component
public class RepoArchiveReader {

    /** 单文件上限：与报告接收的单文件上限同口径（20MB）。 */
    public static final long DEFAULT_MAX_FILE_BYTES = 20L * 1024 * 1024;

    /** 条目总数上限：正常仓库远低于此数；超过即视为异常输入，停止读取而不是硬扛。 */
    public static final int DEFAULT_MAX_ENTRIES = 200_000;

    /** 「同名文件出现在别处」最多记多少个路径（够说明问题，又不会把说明撑爆）。 */
    public static final int MAX_ELSEWHERE_PATHS = 20;

    private static final int BUFFER = 8192;

    /**
     * 一次扫描的结果。
     *
     * @param matched             约定目录下命中且物化成功的文件（路径 → 字节，保持归档内顺序）
     * @param elsewhere           同名文件（按文件名判定）出现在<b>别的路径</b>下的位置，最多
     *                            {@value #MAX_ELSEWHERE_PATHS} 条；用来区分「没按约定路径提交」与「根本没提交」
     * @param entriesSeen         遍历到的 entry 数（含目录与未命中项）
     * @param entriesMaterialized 真正读成字节的 entry 数（<b>关键指标</b>）
     * @param bytesMaterialized   真正读成字节的总量
     * @param oversized           命中但因为超过单文件上限而被跳过的路径
     */
    public record Scan(Map<String, byte[]> matched,
                       List<String> elsewhere,
                       int entriesSeen,
                       int entriesMaterialized,
                       long bytesMaterialized,
                       List<String> oversized) {

        /** 约定目录下有没有任何命中的文件。 */
        public boolean hasMatched() {
            return !matched.isEmpty();
        }

        /** 有没有同名文件落在约定目录之外。 */
        public boolean hasElsewhere() {
            return !elsewhere.isEmpty();
        }
    }

    /**
     * 归档解不开 / 不可信时抛出。
     *
     * <p>单独一类异常，是为了让调用方能把它落成「<b>未取得</b>」而不是「不存在」——
     * 这两句话对用户意味着完全不同的下一步。</p>
     */
    public static class ArchiveReadException extends RuntimeException {

        private static final long serialVersionUID = 1L;

        public ArchiveReadException(String message) {
            super(message);
        }
    }

    /**
     * 按默认上限扫描。
     *
     * @param archive    归档字节
     * @param dirPrefix  约定目录（相对仓库根，如 {@code .aird/reports/unit-test}）
     * @param nameFilter 文件名过滤器（如 {@code jacoco.xml} / {@code TEST-*.xml}）
     * @return 扫描结果
     */
    public Scan read(byte[] archive, String dirPrefix, Predicate<String> nameFilter) {
        return read(archive, dirPrefix, nameFilter, DEFAULT_MAX_FILE_BYTES);
    }

    /**
     * 扫描归档，只物化「在 {@code dirPrefix} 下且文件名命中 {@code nameFilter}」的 entry。
     *
     * @param archive      归档字节
     * @param dirPrefix    约定目录（相对仓库根）；blank 视为「整棵树都算约定目录之内」
     * @param nameFilter   文件名过滤器
     * @param maxFileBytes 单文件上限（字节）
     * @return 扫描结果（永不为 null）
     * @throws ArchiveReadException 归档为空、条目数超限、或解包报错
     */
    public Scan read(byte[] archive, String dirPrefix, Predicate<String> nameFilter, long maxFileBytes) {
        if (archive == null || archive.length == 0) {
            throw new ArchiveReadException("归档内容为空");
        }
        String dir = normalizeDir(dirPrefix);
        String dirSlash = dir.isEmpty() ? "" : dir + "/";
        long cap = maxFileBytes > 0 ? maxFileBytes : DEFAULT_MAX_FILE_BYTES;

        Map<String, byte[]> matched = new LinkedHashMap<>();
        List<String> elsewhere = new ArrayList<>();
        List<String> oversized = new ArrayList<>();
        int seen = 0;
        int materialized = 0;
        long materializedBytes = 0;

        try (ZipInputStream zis = new ZipInputStream(new ByteArrayInputStream(archive))) {
            ZipEntry entry;
            while ((entry = zis.getNextEntry()) != null) {
                seen++;
                if (seen > DEFAULT_MAX_ENTRIES) {
                    throw new ArchiveReadException("归档条目数超过上限 " + DEFAULT_MAX_ENTRIES + "，已停止读取");
                }
                if (entry.isDirectory()) {
                    continue;
                }
                String raw = entry.getName() == null ? "" : entry.getName().replace('\\', '/');
                String stripped = stripTopDir(raw);
                // 归档一般带一层 <project>-<sha>/ 前缀（GitLab archive / GitHub zipball 都是），
                // 但也有不带前缀的归档（自建 CI 打的包）。两个候选里取「更像约定目录」的那个：
                // 优先 stripped（正常情况），否则退回 raw。
                String rel = stripped.startsWith(dirSlash) ? stripped
                        : (dirSlash.isEmpty() || raw.startsWith(dirSlash) ? raw : stripped);
                String base = baseName(rel);
                if (!nameFilter.test(base)) {
                    // 未命中的 entry 一律不读字节：这是本类与 unzip 的分水岭。
                    continue;
                }
                if (!dirSlash.isEmpty() && !rel.startsWith(dirSlash)) {
                    if (elsewhere.size() < MAX_ELSEWHERE_PATHS) {
                        elsewhere.add(rel);
                    }
                    continue;
                }
                byte[] content = readEntry(zis, cap, rel, oversized);
                if (content == null) {
                    continue;
                }
                if (matched.putIfAbsent(rel, content) == null) {
                    materialized++;
                    materializedBytes += content.length;
                }
            }
        } catch (ArchiveReadException e) {
            throw e;
        } catch (IOException | RuntimeException e) {
            throw new ArchiveReadException("归档解包失败：" + e.getMessage());
        }
        if (seen == 0) {
            // 一个 zip 的条目数不可能为 0。`ZipInputStream` 遇到非 zip 内容时**不抛错**，
            // 只是 getNextEntry() 返回 null——不拦这一步，一份"不是 zip 的字节"会被上层读成
            // 「树读到了，里面没有这个文件」。那是把「读不到」写成「没有」。
            throw new ArchiveReadException("归档不含任何条目（可能不是 zip，或内容已被截断）");
        }
        return new Scan(matched, elsewhere, seen, materialized, materializedBytes, oversized);
    }

    /**
     * 读一个 entry 的字节，超过上限就放弃。
     *
     * @param zis      归档流（当前指针在该 entry 上）
     * @param maxBytes 上限
     * @param path     路径（用于记录超限）
     * @param oversized 超限收集器
     * @return 字节；超限返回 null（<b>不</b>返回半截内容——半截内容算出的 sha256 是没有意义的）
     */
    private byte[] readEntry(ZipInputStream zis, long maxBytes, String path, List<String> oversized)
            throws IOException {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        byte[] buf = new byte[BUFFER];
        long total = 0;
        int n;
        while ((n = zis.read(buf)) > 0) {
            total += n;
            if (total > maxBytes) {
                oversized.add(path);
                return null;
            }
            out.write(buf, 0, n);
        }
        return out.toByteArray();
    }

    /** 约定目录规整：去首尾斜杠、去 {@code ./}；blank 返回空串。 */
    static String normalizeDir(String dirPrefix) {
        if (dirPrefix == null) {
            return "";
        }
        String d = dirPrefix.trim().replace('\\', '/');
        while (d.startsWith("./")) {
            d = d.substring(2);
        }
        while (d.startsWith("/")) {
            d = d.substring(1);
        }
        while (d.endsWith("/")) {
            d = d.substring(0, d.length() - 1);
        }
        return d;
    }

    /** 去掉归档顶层目录（{@code proj-sha/src/A.java} → {@code src/A.java}）；没有斜杠时原样返回。 */
    static String stripTopDir(String name) {
        String n = name == null ? "" : name.replace('\\', '/');
        int idx = n.indexOf('/');
        return idx < 0 ? n : n.substring(idx + 1);
    }

    /** 路径的最后一段。 */
    static String baseName(String path) {
        String n = path == null ? "" : path.replace('\\', '/');
        int idx = n.lastIndexOf('/');
        return idx >= 0 ? n.substring(idx + 1) : n;
    }
}
