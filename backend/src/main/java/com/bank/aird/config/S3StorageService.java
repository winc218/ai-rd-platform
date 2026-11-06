package com.bank.aird.config;

import com.bank.aird.common.BusinessException;
import okhttp3.HttpUrl;
import okhttp3.MediaType;
import okhttp3.OkHttpClient;
import okhttp3.Request;
import okhttp3.RequestBody;
import okhttp3.Response;
import okhttp3.ResponseBody;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.io.IOException;
import java.time.Duration;
import java.time.Instant;

/**
 * S3 协议兼容存储实现（MinIO / Ceph RGW 等），基于 OkHttp + {@link SigV4Signer}。
 *
 * <p>零第三方 SDK 依赖。适用于行内提供的 S3 兼容端点（如 {@code http://stkfxms.spdbdev.com:8868}）。</p>
 *
 * <p>地址采用 virtual-hosted 风格：{@code {scheme}://{bucket}.{endpointHost}/{objectKey}}。</p>
 */
public class S3StorageService implements StorageService {

    private static final Logger log = LoggerFactory.getLogger(S3StorageService.class);
    private static final MediaType OCTET_STREAM = MediaType.parse("application/octet-stream");

    private final OkHttpClient http;
    private final String endpointHost;
    private final String scheme;
    private final String bucket;
    private final String accessKey;
    private final String secretKey;
    private final String region;
    private final String basePath;
    private final boolean pathStyle;

    public S3StorageService(String endpoint, String accessKey, String secretKey,
                            String bucket, String region, String basePath, boolean pathStyle) {
        if (isBlank(endpoint) || isBlank(accessKey) || isBlank(bucket)) {
            throw new IllegalStateException("S3 存储配置不完整：需提供 endpoint/access-key/bucket");
        }
        this.bucket = bucket.trim();
        this.accessKey = accessKey.trim();
        this.secretKey = secretKey == null ? "" : secretKey.trim();
        this.region = isBlank(region) ? "us-east-1" : region.trim();
        this.basePath = normalizeBasePath(basePath);
        this.pathStyle = pathStyle;

        String ep = endpoint.trim();
        if (ep.endsWith("/")) {
            ep = ep.substring(0, ep.length() - 1);
        }
        HttpUrl parsed = HttpUrl.parse(ep.startsWith("http") ? ep : "https://" + ep);
        if (parsed == null) {
            throw new IllegalStateException("S3 endpoint 非法：" + endpoint);
        }
        this.scheme = parsed.scheme();
        this.endpointHost = parsed.port() == HttpUrl.defaultPort(parsed.scheme())
                ? parsed.host()
                : parsed.host() + ":" + parsed.port();

        this.http = new OkHttpClient.Builder()
                .connectTimeout(Duration.ofSeconds(10))
                .writeTimeout(Duration.ofSeconds(120))
                .readTimeout(Duration.ofSeconds(120))
                .build();

        log.info("S3 兼容存储已启用：bucket={}, endpoint={}, region={}, pathStyle={}, basePath={}",
                this.bucket, this.endpointHost, this.region, this.pathStyle,
                this.basePath.isEmpty() ? "(无)" : this.basePath);
    }

    @Override
    public String store(byte[] bytes, String objectKey) {
        byte[] payload = bytes == null ? new byte[0] : bytes;
        Response resp = null;
        try {
            resp = http.newCall(newSignedRequest("PUT", objectKey, payload)).execute();
            if (!resp.isSuccessful()) {
                log.error("S3 写入失败: key={}, status={}, body={}", objectKey, resp.code(), snippet(resp));
                throw new BusinessException(500, "对象存储写入失败");
            }
            return objectKey;
        } catch (BusinessException e) {
            throw e;
        } catch (Exception e) {
            log.error("S3 写入异常: {}", objectKey, e);
            throw new BusinessException(500, "对象存储写入失败");
        } finally {
            closeQuietly(resp);
        }
    }

    @Override
    public byte[] load(String objectKey) {
        Response resp = null;
        try {
            resp = http.newCall(newSignedRequest("GET", objectKey, new byte[0])).execute();
            if (!resp.isSuccessful()) {
                log.error("S3 读取失败: key={}, status={}, body={}", objectKey, resp.code(), snippet(resp));
                throw new BusinessException(500, "对象存储读取失败");
            }
            ResponseBody body = resp.body();
            return body == null ? new byte[0] : body.bytes();
        } catch (BusinessException e) {
            throw e;
        } catch (Exception e) {
            log.error("S3 读取异常: {}", objectKey, e);
            throw new BusinessException(500, "对象存储读取失败");
        } finally {
            closeQuietly(resp);
        }
    }

    @Override
    public void delete(String objectKey) {
        Response resp = null;
        try {
            resp = http.newCall(newSignedRequest("DELETE", objectKey, new byte[0])).execute();
            if (!resp.isSuccessful() && resp.code() != 404) {
                log.warn("S3 删除未成功: key={}, status={}", objectKey, resp.code());
            }
        } catch (Exception e) {
            log.warn("S3 删除失败: {}", objectKey, e);
        } finally {
            closeQuietly(resp);
        }
    }

    private Request newSignedRequest(String method, String objectKey, byte[] payload) {
        String key = resolveKey(objectKey);
        String encodedKey = SigV4Signer.uriEncode(key, false);
        String host;
        String encodedPath;
        if (pathStyle) {
            // 内网 MinIO/Ceph 常见形态：http://host:port/{bucket}/{key}（无需 bucket 泛域名解析）
            host = endpointHost;
            encodedPath = "/" + SigV4Signer.uriEncode(bucket, false) + "/" + encodedKey;
        } else {
            host = bucket + "." + endpointHost;
            encodedPath = "/" + encodedKey;
        }
        String url = scheme + "://" + host + encodedPath;

        SigV4Signer.Signed signed = SigV4Signer.sign(
                method, host, encodedPath, "", payload,
                accessKey, secretKey, region, "s3", Instant.now());

        Request.Builder builder = new Request.Builder()
                .url(url)
                .header("x-amz-date", signed.amzDate())
                .header("x-amz-content-sha256", signed.payloadHash())
                .header("Authorization", signed.authorization());

        switch (method) {
            case "PUT" -> builder.put(RequestBody.create(payload, OCTET_STREAM));
            case "DELETE" -> builder.delete();
            default -> builder.get();
        }
        return builder.build();
    }

    private String resolveKey(String objectKey) {
        String key = objectKey == null ? "" : objectKey;
        if (key.startsWith("/")) {
            key = key.substring(1);
        }
        return basePath.isEmpty() ? key : basePath + key;
    }

    private static String normalizeBasePath(String basePath) {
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

    private static String snippet(Response resp) {
        try {
            ResponseBody body = resp.body();
            if (body == null) {
                return "";
            }
            String s = body.string();
            return s.length() > 300 ? s.substring(0, 300) : s;
        } catch (IOException e) {
            return "";
        }
    }

    private static void closeQuietly(Response resp) {
        if (resp != null && resp.body() != null) {
            resp.body().close();
        }
    }

    private static boolean isBlank(String s) {
        return s == null || s.isBlank();
    }
}
