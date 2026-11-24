package com.bank.aird.service.identity;

import com.bank.aird.common.BusinessException;
import org.springframework.stereotype.Component;

import javax.crypto.Cipher;
import javax.crypto.spec.GCMParameterSpec;
import javax.crypto.spec.SecretKeySpec;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.SecureRandom;
import java.util.Base64;

/**
 * 个人凭据加密服务（AES-256-GCM，对齐 07 §16.3.6）。
 *
 * <p>密文格式：{@code v1:Base64(iv(12) || ciphertext+tag)}；IV 每次随机（GCM 规范）。
 * 主密钥由 {@link LocalAesKeyProvider} 从环境变量解析；<b>没有密钥就直接抛错</b>，
 * 不使用任何内置默认密钥（见该类的 fail-closed 说明）。</p>
 *
 * <p><b>指纹</b>：SHA-256 前 8 位十六进制，用于脱敏展示（如 {@code ****a1b2}），<b>永不回显明文</b>。</p>
 */
@Component
public class CredentialCryptoService {

    private static final String CIPHER = "AES/GCM/NoPadding";
    private static final int IV_LENGTH = 12;
    private static final int TAG_BITS = 128;
    private static final String PREFIX = "v1:";

    private final LocalAesKeyProvider keyProvider;
    private final SecureRandom random = new SecureRandom();

    public CredentialCryptoService(LocalAesKeyProvider keyProvider) {
        this.keyProvider = keyProvider;
    }

    /** 加密（返回 {@code v1:Base64(iv||cipher)}）。 */
    public String encrypt(String plaintext) {
        if (plaintext == null) {
            throw new IllegalArgumentException("待加密明文不能为 null");
        }
        try {
            byte[] key = keyProvider.aesKey();
            byte[] iv = new byte[IV_LENGTH];
            random.nextBytes(iv);
            Cipher cipher = Cipher.getInstance(CIPHER);
            cipher.init(Cipher.ENCRYPT_MODE, new SecretKeySpec(key, "AES"), new GCMParameterSpec(TAG_BITS, iv));
            byte[] cipherBytes = cipher.doFinal(plaintext.getBytes(StandardCharsets.UTF_8));
            byte[] out = new byte[iv.length + cipherBytes.length];
            System.arraycopy(iv, 0, out, 0, iv.length);
            System.arraycopy(cipherBytes, 0, out, iv.length, cipherBytes.length);
            return PREFIX + Base64.getEncoder().encodeToString(out);
        } catch (RuntimeException e) {
            throw e;
        } catch (Exception e) {
            throw new IllegalStateException("凭据加密失败：" + e.getMessage(), e);
        }
    }

    /** 解密（输入 {@code v1:Base64(iv||cipher)}；返回明文，调用方用后即清）。 */
    public String decrypt(String encrypted) {
        if (encrypted == null || encrypted.isBlank()) {
            throw new IllegalArgumentException("密文不能为空");
        }
        try {
            String body = encrypted.startsWith(PREFIX) ? encrypted.substring(PREFIX.length()) : encrypted;
            byte[] all = Base64.getDecoder().decode(body);
            if (all.length <= IV_LENGTH) {
                // 库里存了一段不可能是本服务产出的密文（被截断/被改过）：这是数据损坏，
                // 不是"密钥不对"。给一句人话，别让 ArrayIndexOutOfBounds 冒到界面上。
                throw new BusinessException(500,
                        "凭据密文格式非法（长度 " + all.length + " 字节，至少应为 " + (IV_LENGTH + 1)
                                + " 字节）：该行密文可能已损坏或被截断，请重新绑定该凭据。");
            }
            byte[] iv = new byte[IV_LENGTH];
            System.arraycopy(all, 0, iv, 0, iv.length);
            byte[] cipherBytes = new byte[all.length - IV_LENGTH];
            System.arraycopy(all, IV_LENGTH, cipherBytes, 0, cipherBytes.length);
            Cipher cipher = Cipher.getInstance(CIPHER);
            cipher.init(Cipher.DECRYPT_MODE, new SecretKeySpec(keyProvider.aesKey(), "AES"),
                    new GCMParameterSpec(TAG_BITS, iv));
            return new String(cipher.doFinal(cipherBytes), StandardCharsets.UTF_8);
        } catch (RuntimeException e) {
            throw e;
        } catch (Exception e) {
            throw new IllegalStateException("凭据解密失败：" + e.getMessage(), e);
        }
    }

    /** 指纹（SHA-256 前 8 位十六进制）。 */
    public String fingerprint(String plaintext) {
        try {
            MessageDigest md = MessageDigest.getInstance("SHA-256");
            byte[] digest = md.digest((plaintext == null ? "" : plaintext).getBytes(StandardCharsets.UTF_8));
            StringBuilder sb = new StringBuilder();
            for (int i = 0; i < 4; i++) {
                sb.append(String.format("%02x", digest[i]));
            }
            return sb.toString();
        } catch (Exception e) {
            throw new IllegalStateException("指纹计算失败：" + e.getMessage(), e);
        }
    }

    /** 指纹脱敏展示（{@code ****} + 指纹后 4 位）。 */
    public String maskedFingerprint(String fingerprint) {
        if (fingerprint == null || fingerprint.isBlank()) {
            return "****";
        }
        String f = fingerprint.trim();
        if (f.length() <= 4) {
            return "****";
        }
        return "****" + f.substring(f.length() - 4);
    }
}
