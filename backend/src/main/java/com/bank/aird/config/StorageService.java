package com.bank.aird.config;

/**
 * 文件存储抽象：本地磁盘兜底 / 华为 OBS（S3 兼容）。
 */
public interface StorageService {

    /**
     * 存储文件内容并返回可访问的定位标识（本地为相对路径，OBS 为对象键）。
     */
    String store(byte[] bytes, String objectKey);

    /**
     * 读取文件内容。
     */
    byte[] load(String objectKey);

    /**
     * 删除文件。
     */
    void delete(String objectKey);
}
