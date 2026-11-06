package com.bank.aird.config;

import com.bank.aird.common.BusinessException;
import com.obs.services.ObsClient;
import com.obs.services.model.ObsObject;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.InputStream;

/**
 * 华为 OBS 存储实现（华为原生 SDK：{@code com.huaweicloud:esdk-obs-java}）。
 *
 * <p>与行内工程保持一致（行内同样使用 esdk-obs-java 3.24.9 对接 OBS）。</p>
 * <p><b>注意</b>：OBS 私有云使用 OBS 自有签名协议，<b>不能用 AWS SigV4 直接访问</b>，故必须走原生 SDK。
 * 若对接的是标准 S3 兼容端点（MinIO/Ceph），请改用 {@link S3StorageService}。</p>
 *
 * <p>支持可选 {@code base-path}：所有对象键统一落在该前缀下（对齐行内桶内目录约定，如 {@code ccrm-dgjsc/}）。</p>
 */
public class ObsStorageService implements StorageService, AutoCloseable {

    private static final Logger log = LoggerFactory.getLogger(ObsStorageService.class);

    private final ObsClient client;
    private final String bucket;
    private final String basePath;

    public ObsStorageService(String endpoint, String accessKey, String secretKey, String bucket) {
        this(endpoint, accessKey, secretKey, bucket, null);
    }

    public ObsStorageService(String endpoint, String accessKey, String secretKey, String bucket, String basePath) {
        if (isBlank(endpoint) || isBlank(accessKey) || isBlank(bucket)) {
            throw new IllegalStateException("OBS 存储配置不完整：需提供 endpoint/access-key/bucket");
        }
        this.bucket = bucket.trim();
        this.basePath = normalizeBasePath(basePath);
        String ep = normalizeEndpoint(endpoint);
        this.client = new ObsClient(
                accessKey.trim(),
                secretKey == null ? "" : secretKey.trim(),
                ep);
        log.info("OBS 存储已启用：bucket={}, endpoint={}, basePath={}",
                this.bucket, ep, this.basePath.isEmpty() ? "(无)" : this.basePath);
    }

    @Override
    public String store(byte[] bytes, String objectKey) {
        byte[] payload = bytes == null ? new byte[0] : bytes;
        String key = resolveKey(objectKey);
        try (ByteArrayInputStream in = new ByteArrayInputStream(payload)) {
            client.putObject(bucket, key, in);
            return objectKey;
        } catch (Exception e) {
            log.error("OBS 写入失败: bucket={}, key={}", bucket, key, e);
            throw new BusinessException(500, "对象存储写入失败");
        }
    }

    @Override
    public byte[] load(String objectKey) {
        String key = resolveKey(objectKey);
        try {
            ObsObject obj = client.getObject(bucket, key);
            try (InputStream in = obj.getObjectContent();
                 ByteArrayOutputStream out = new ByteArrayOutputStream()) {
                byte[] buf = new byte[8192];
                int n;
                while ((n = in.read(buf)) > 0) {
                    out.write(buf, 0, n);
                }
                return out.toByteArray();
            }
        } catch (Exception e) {
            log.error("OBS 读取失败: bucket={}, key={}", bucket, key, e);
            throw new BusinessException(500, "对象存储读取失败");
        }
    }

    @Override
    public void delete(String objectKey) {
        String key = resolveKey(objectKey);
        try {
            client.deleteObject(bucket, key);
        } catch (Exception e) {
            log.warn("OBS 删除失败: bucket={}, key={}", bucket, key, e);
        }
    }

    @Override
    public void close() {
        try {
            client.close();
        } catch (Exception e) {
            log.warn("OBS 客户端关闭异常", e);
        }
    }

    String resolveKey(String objectKey) {
        String key = objectKey == null ? "" : objectKey;
        if (key.startsWith("/")) {
            key = key.substring(1);
        }
        return basePath.isEmpty() ? key : basePath + key;
    }

    private static String normalizeEndpoint(String endpoint) {
        String ep = endpoint.trim();
        while (ep.endsWith("/")) {
            ep = ep.substring(0, ep.length() - 1);
        }
        return ep;
    }

    static String normalizeBasePath(String basePath) {
        if (basePath == null || basePath.isBlank()) {
            return "";
        }
        String p = basePath.trim();
        while (p.startsWith("/")) {
            p = p.substring(1);
        }
        if (!p.isEmpty() && !p.endsWith("/")) {
            p = p + "/";
        }
        return p;
    }

    private static boolean isBlank(String s) {
        return s == null || s.isBlank();
    }
}
