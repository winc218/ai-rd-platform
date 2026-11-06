package com.bank.aird.config;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.nio.charset.StandardCharsets;
import java.time.Instant;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * SigV4 签名器单测。
 *
 * <p>期望签名值由一份**独立实现**（Python 标准库 hashlib/hmac，算法相同、代码独立）计算后固化，
 * 用于交叉校验 Java 实现的正确性——避免"实现与自身测试同错"。</p>
 */
class SigV4SignerTest {

    private static final String AK = "AKIDEXAMPLE";
    private static final String SK = "wJalrXUtnFEMI/K7MDENG+bPxRfiCYEXAMPLEKEY";
    private static final String REGION = "cn-north-4";
    private static final String HOST = "mybucket.obs.cn-north-4.myhuaweicloud.com";
    private static final Instant NOW = Instant.parse("2026-10-17T02:00:00Z");

    @Test
    @DisplayName("空 payload 的 SHA-256 应为标准值")
    void emptyPayloadHash() {
        assertEquals("e3b0c44298fc1c149afbf4c8996fb92427ae41e4649b934ca495991b7852b855",
                SigV4Signer.sha256Hex(new byte[0]));
    }

    @Test
    @DisplayName("PUT 小文件：签名与独立实现一致")
    void putSignatureMatchesIndependentImplementation() {
        byte[] payload = "hello-obs".getBytes(StandardCharsets.UTF_8);
        SigV4Signer.Signed signed = SigV4Signer.sign(
                "PUT", HOST, "/repo-memory/test/file.bin", "", payload,
                AK, SK, REGION, "s3", NOW);

        assertEquals("8524158ed1dca0a75c2bfcd56f605ebbe44daa531e6a18a6e80ba386cefcebc7", signed.payloadHash());
        assertEquals("20261017T020000Z", signed.amzDate());
        assertEquals("AWS4-HMAC-SHA256 Credential=" + AK + "/20261017/" + REGION + "/s3/aws4_request"
                        + ", SignedHeaders=host;x-amz-content-sha256;x-amz-date"
                        + ", Signature=55bc753d8c51ab4752f087e625694731d432c20ccd8ed8874e32ed3dc299dcfd",
                signed.authorization());
    }

    @Test
    @DisplayName("GET 空 payload（含中文编码路径）：签名与独立实现一致")
    void getSignatureMatchesIndependentImplementation() {
        SigV4Signer.Signed signed = SigV4Signer.sign(
                "GET", HOST, "/%E4%B8%AD%E6%96%87/a.txt", "", new byte[0],
                AK, SK, REGION, "s3", NOW);

        assertTrue(signed.authorization().endsWith(
                "Signature=ddab315f7cda4989e40a1410a8e816e839f38d7082ade4c1c94ebe9994aaef77"));
    }

    @Test
    @DisplayName("URI 编码：保留斜杠、中文与空格正确百分号编码")
    void uriEncode() {
        assertEquals("/a/b/c.txt", SigV4Signer.uriEncode("/a/b/c.txt", false));
        assertEquals("%E4%B8%AD%E6%96%87/a.txt", SigV4Signer.uriEncode("中文/a.txt", false));
        assertEquals("%E4%B8%AD%E6%96%87%2Fa.txt", SigV4Signer.uriEncode("中文/a.txt", true));
        assertEquals("a%20b", SigV4Signer.uriEncode("a b", false));
        assertEquals("a~b_c-d.e", SigV4Signer.uriEncode("a~b_c-d.e", false));
    }

    @Test
    @DisplayName("相同输入签名确定；不同密钥签名不同")
    void deterministicAndKeySensitive() {
        byte[] payload = "x".getBytes(StandardCharsets.UTF_8);
        String a = SigV4Signer.sign("PUT", HOST, "/k", "", payload, AK, SK, REGION, "s3", NOW).authorization();
        String b = SigV4Signer.sign("PUT", HOST, "/k", "", payload, AK, SK, REGION, "s3", NOW).authorization();
        String c = SigV4Signer.sign("PUT", HOST, "/k", "", payload, AK, "other-secret", REGION, "s3", NOW).authorization();
        assertEquals(a, b);
        assertNotEquals(a, c);
    }

    @Test
    @DisplayName("规范请求结构：头部块后含空行、末尾为 payload 哈希")
    void canonicalRequestShape() {
        String cr = SigV4Signer.canonicalRequest("GET", "/a", "", HOST, "20261017T020000Z",
                "e3b0c44298fc1c149afbf4c8996fb92427ae41e4649b934ca495991b7852b855");
        String[] lines = cr.split("\n", -1);
        assertEquals("GET", lines[0]);
        assertEquals("/a", lines[1]);
        assertEquals("", lines[2]);
        assertEquals("host:" + HOST, lines[3]);
        assertEquals("x-amz-content-sha256:e3b0c44298fc1c149afbf4c8996fb92427ae41e4649b934ca495991b7852b855", lines[4]);
        assertEquals("x-amz-date:20261017T020000Z", lines[5]);
        assertEquals("", lines[6], "规范头部块之后应有一个空行");
        assertEquals("host;x-amz-content-sha256;x-amz-date", lines[7]);
        assertEquals("e3b0c44298fc1c149afbf4c8996fb92427ae41e4649b934ca495991b7852b855", lines[8]);
    }
}
