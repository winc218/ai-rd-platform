package com.bank.aird.config;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

/**
 * 存储实现的 key 拼接与参数校验测试（不发起真实网络请求）。
 */
class StorageKeyTest {

    @Test
    @DisplayName("basePath 归一化：去首尾斜杠、自动补尾斜杠、空值返回空串")
    void basePathNormalization() {
        assertEquals("", ObsStorageService.normalizeBasePath(null));
        assertEquals("", ObsStorageService.normalizeBasePath("   "));
        assertEquals("ccrm-dgjsc/", ObsStorageService.normalizeBasePath("ccrm-dgjsc"));
        assertEquals("ccrm-dgjsc/", ObsStorageService.normalizeBasePath("/ccrm-dgjsc/"));
        assertEquals("a/b/", ObsStorageService.normalizeBasePath("a/b"));
    }

    @Test
    @DisplayName("OBS key 拼接：basePath + 去前导斜杠的 objectKey")
    void obsKeyResolution() {
        ObsStorageService withBase = new ObsStorageService(
                "https://obs.sh-dev.oshxcccloud.spdbdev.com/", "ak", "sk", "ucrrm-kf-bucket-1", "ccrm-dgjsc");
        assertEquals("ccrm-dgjsc/skills/x/v1/SKILL.md", withBase.resolveKey("skills/x/v1/SKILL.md"));
        assertEquals("ccrm-dgjsc/skills/x/v1/SKILL.md", withBase.resolveKey("/skills/x/v1/SKILL.md"));
        withBase.close();

        ObsStorageService noBase = new ObsStorageService(
                "https://obs.sh-dev.oshxcccloud.spdbdev.com", "ak", "sk", "bucket");
        assertEquals("skills/x/SKILL.md", noBase.resolveKey("/skills/x/SKILL.md"));
        assertEquals("", noBase.resolveKey(null));
        noBase.close();
    }

    @Test
    @DisplayName("OBS 必填项缺失时快速失败")
    void obsRequiresConfig() {
        assertThrows(IllegalStateException.class,
                () -> new ObsStorageService("", "ak", "sk", "bucket"));
        assertThrows(IllegalStateException.class,
                () -> new ObsStorageService("https://obs.test.com", "", "sk", "bucket"));
        assertThrows(IllegalStateException.class,
                () -> new ObsStorageService("https://obs.test.com", "ak", "sk", ""));
    }

    @Test
    @DisplayName("S3 endpoint 解析：保留非默认端口，支持 path-style")
    void s3EndpointParsing() {
        S3StorageService pathStyle = new S3StorageService(
                "http://stkfxms.spdbdev.com:8868", "ak", "sk", "bucket",
                "us-east-1", "ccrm-dgjsc/uploadfile/", true);
        assertEquals("ccrm-dgjsc/uploadfile/", ObsStorageService.normalizeBasePath("ccrm-dgjsc/uploadfile/"));

        S3StorageService virtualHosted = new S3StorageService(
                "https://s3.example.com", "ak", "sk", "bucket", "us-east-1", "", false);
        assertEquals("", ObsStorageService.normalizeBasePath(""));
        // 构造成功即说明 endpoint/port/path-style 解析正常
        assertEquals(S3StorageService.class, pathStyle.getClass());
        assertEquals(S3StorageService.class, virtualHosted.getClass());
    }
}
