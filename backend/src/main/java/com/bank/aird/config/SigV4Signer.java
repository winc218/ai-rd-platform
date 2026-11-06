package com.bank.aird.config;

import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.time.Instant;
import java.time.ZoneOffset;
import java.time.format.DateTimeFormatter;

/**
 * AWS Signature V4 签名器（华为 OBS 的 S3 兼容接口使用）。
 *
 * <p>纯函数实现、零第三方依赖：仅用 JDK 的 SHA-256 / HmacSHA256。
 * 之所以不引入 AWS SDK，是因为行内 Maven 私服可能不具备
 * {@code software.amazon.awssdk:bom}，而 OBS 的 S3 兼容接口只需标准 SigV4 即可访问。</p>
 *
 * <p>签名范围内固定包含 {@code host}、{@code x-amz-content-sha256}、{@code x-amz-date} 三个头
 * （S3 协议要求携带 payload 哈希头）。</p>
 */
final class SigV4Signer {

    private static final DateTimeFormatter AMZ_DATE =
            DateTimeFormatter.ofPattern("yyyyMMdd'T'HHmmss'Z'").withZone(ZoneOffset.UTC);
    private static final DateTimeFormatter DATE_STAMP =
            DateTimeFormatter.ofPattern("yyyyMMdd").withZone(ZoneOffset.UTC);

    private static final String ALGORITHM = "AWS4-HMAC-SHA256";
    private static final String EMPTY_PAYLOAD_SHA256 =
            "e3b0c44298fc1c149afbf4c8996fb92427ae41e4649b934ca495991b7852b855";

    private SigV4Signer() {
    }

    /** 签名结果：供调用方装配到 HTTP 请求头。 */
    record Signed(String authorization, String amzDate, String payloadHash) {
    }

    /**
     * 对请求签名。
     *
     * @param method       HTTP 方法（GET/PUT/DELETE）
     * @param host         请求 Host（含端口则须与实际请求一致，如 {@code bucket.obs.cn-north-4.myhuaweicloud.com}）
     * @param canonicalUri 已 URL 编码的路径（以 / 开头，不含查询串）
     * @param query        规范化查询串（无则为空串）
     * @param payload      请求体（GET/DELETE 传空数组）
     */
    static Signed sign(String method,
                       String host,
                       String canonicalUri,
                       String query,
                       byte[] payload,
                       String accessKey,
                       String secretKey,
                       String region,
                       String service,
                       Instant now) {
        String amzDate = AMZ_DATE.format(now);
        String dateStamp = DATE_STAMP.format(now);
        String payloadHash = payload == null || payload.length == 0
                ? EMPTY_PAYLOAD_SHA256
                : sha256Hex(payload);

        String canonicalHeaders = "host:" + host + "\n"
                + "x-amz-content-sha256:" + payloadHash + "\n"
                + "x-amz-date:" + amzDate + "\n";
        String signedHeaders = "host;x-amz-content-sha256;x-amz-date";

        String canonicalRequest = method + "\n"
                + canonicalUri + "\n"
                + (query == null ? "" : query) + "\n"
                + canonicalHeaders + "\n"
                + signedHeaders + "\n"
                + payloadHash;

        String scope = dateStamp + "/" + region + "/" + service + "/aws4_request";
        String stringToSign = ALGORITHM + "\n"
                + amzDate + "\n"
                + scope + "\n"
                + sha256Hex(canonicalRequest.getBytes(StandardCharsets.UTF_8));

        byte[] signingKey = signatureKey(secretKey, dateStamp, region, service);
        String signature = hex(hmacSha256(signingKey, stringToSign));

        String authorization = ALGORITHM
                + " Credential=" + accessKey + "/" + scope
                + ", SignedHeaders=" + signedHeaders
                + ", Signature=" + signature;

        return new Signed(authorization, amzDate, payloadHash);
    }

    /** 构造规范请求（包可见，便于单测断言）。 */
    static String canonicalRequest(String method, String canonicalUri, String query,
                                   String host, String amzDate, String payloadHash) {
        String canonicalHeaders = "host:" + host + "\n"
                + "x-amz-content-sha256:" + payloadHash + "\n"
                + "x-amz-date:" + amzDate + "\n";
        String signedHeaders = "host;x-amz-content-sha256;x-amz-date";
        return method + "\n" + canonicalUri + "\n" + (query == null ? "" : query) + "\n"
                + canonicalHeaders + "\n" + signedHeaders + "\n" + payloadHash;
    }

    /** URI 编码：保留非保留字符与路径分隔符（encodeSlash=false 时）。 */
    static String uriEncode(String input, boolean encodeSlash) {
        if (input == null) {
            return "";
        }
        StringBuilder sb = new StringBuilder(input.length() + 16);
        for (byte raw : input.getBytes(StandardCharsets.UTF_8)) {
            int c = raw & 0xFF;
            boolean unreserved = (c >= 'A' && c <= 'Z')
                    || (c >= 'a' && c <= 'z')
                    || (c >= '0' && c <= '9')
                    || c == '-' || c == '_' || c == '.' || c == '~';
            if (unreserved) {
                sb.append((char) c);
            } else if (c == '/' && !encodeSlash) {
                sb.append('/');
            } else {
                sb.append('%').append(String.format("%02X", c));
            }
        }
        return sb.toString();
    }

    static String sha256Hex(byte[] data) {
        try {
            MessageDigest md = MessageDigest.getInstance("SHA-256");
            return hex(md.digest(data));
        } catch (Exception e) {
            throw new IllegalStateException("SHA-256 不可用", e);
        }
    }

    private static byte[] signatureKey(String secretKey, String dateStamp, String region, String service) {
        byte[] kDate = hmacSha256(("AWS4" + secretKey).getBytes(StandardCharsets.UTF_8), dateStamp);
        byte[] kRegion = hmacSha256(kDate, region);
        byte[] kService = hmacSha256(kRegion, service);
        return hmacSha256(kService, "aws4_request");
    }

    private static byte[] hmacSha256(byte[] key, String data) {
        try {
            Mac mac = Mac.getInstance("HmacSHA256");
            mac.init(new SecretKeySpec(key, "HmacSHA256"));
            return mac.doFinal(data.getBytes(StandardCharsets.UTF_8));
        } catch (Exception e) {
            throw new IllegalStateException("HmacSHA256 不可用", e);
        }
    }

    private static String hex(byte[] bytes) {
        StringBuilder sb = new StringBuilder(bytes.length * 2);
        for (byte b : bytes) {
            sb.append(Character.forDigit((b >> 4) & 0xF, 16));
            sb.append(Character.forDigit(b & 0xF, 16));
        }
        return sb.toString();
    }
}
