package com.bank.aird.service.identity;

/**
 * AES 主密钥提供者（可插拔，对齐 07 §16.3.6 / §11「凭据加密复用 JDK JCE，不引入外部加密库」）。
 *
 * <p>实现：{@link LocalAesKeyProvider}（本地密钥，开发/Mock 默认）与 {@link KmsAesKeyProvider}
 * （KMS 托管，待接入）。密钥<b>不得硬编码在代码中</b>——本地模式密钥经环境变量 / 配置注入。</p>
 */
public interface AesKeyProvider {

    /** 获取 AES 密钥（16/24/32 字节）。密钥缺失或不可用时抛异常。 */
    byte[] aesKey();

    /** 提供者模式标识（LOCAL / KMS）。 */
    String mode();
}
