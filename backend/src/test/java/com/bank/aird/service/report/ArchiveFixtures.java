package com.bank.aird.service.report;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.zip.ZipEntry;
import java.util.zip.ZipOutputStream;

/**
 * 测试用的 zip 构造器。
 *
 * <p>造真实 zip 而不是「路径 → 内容」的表：树对账要走完整的解包 + sha256，
 * 中间少一层真实数据，测出来的「通过」就不算通过。</p>
 */
final class ArchiveFixtures {

    private ArchiveFixtures() {
    }

    /**
     * 打一个带顶层目录的 zip（GitLab archive / GitHub zipball 的真实形状）。
     *
     * @param topDir 顶层目录（如 {@code proj-abc123}）；空则不加
     * @param files  相对仓库根的路径 → 内容
     * @return zip 字节
     */
    static byte[] zip(String topDir, Map<String, byte[]> files) {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        String prefix = topDir == null || topDir.isBlank() ? "" : topDir + "/";
        try (ZipOutputStream zos = new ZipOutputStream(out)) {
            if (!prefix.isEmpty()) {
                zos.putNextEntry(new ZipEntry(prefix));
                zos.closeEntry();
            }
            for (Map.Entry<String, byte[]> e : files.entrySet()) {
                zos.putNextEntry(new ZipEntry(prefix + e.getKey()));
                zos.write(e.getValue());
                zos.closeEntry();
            }
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
        return out.toByteArray();
    }

    /** 便捷：一对 key/value 组成的有序 map。 */
    static Map<String, byte[]> files(String path, byte[] content) {
        Map<String, byte[]> m = new LinkedHashMap<>();
        m.put(path, content);
        return m;
    }

    /** 便捷：往 map 里再塞一个。 */
    static Map<String, byte[]> and(Map<String, byte[]> base, String path, byte[] content) {
        base.put(path, content);
        return base;
    }
}
