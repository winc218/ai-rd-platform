package com.bank.aird.config;

import com.bank.aird.common.BusinessException;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;

/**
 * 本地磁盘存储实现（默认兜底）。
 */
public class LocalStorageService implements StorageService {

    private static final Logger log = LoggerFactory.getLogger(LocalStorageService.class);

    private final Path baseDir;

    public LocalStorageService(String baseDir) {
        this.baseDir = Paths.get(baseDir).toAbsolutePath().normalize();
        try {
            Files.createDirectories(this.baseDir);
        } catch (IOException e) {
            throw new IllegalStateException("无法创建本地存储目录：" + baseDir, e);
        }
    }

    @Override
    public String store(byte[] bytes, String objectKey) {
        try {
            Path target = resolveSafe(objectKey);
            Files.createDirectories(target.getParent());
            Files.write(target, bytes);
            return objectKey;
        } catch (IOException e) {
            log.error("本地文件写入失败: {}", objectKey, e);
            throw new BusinessException(500, "文件存储失败");
        }
    }

    @Override
    public byte[] load(String objectKey) {
        try {
            Path target = resolveSafe(objectKey);
            if (!Files.exists(target)) {
                throw BusinessException.notFound("文件不存在");
            }
            return Files.readAllBytes(target);
        } catch (IOException e) {
            log.error("本地文件读取失败: {}", objectKey, e);
            throw new BusinessException(500, "文件读取失败");
        }
    }

    @Override
    public void delete(String objectKey) {
        try {
            Files.deleteIfExists(resolveSafe(objectKey));
        } catch (IOException e) {
            log.warn("本地文件删除失败: {}", objectKey, e);
        }
    }

    private Path resolveSafe(String objectKey) {
        Path target = baseDir.resolve(objectKey).normalize();
        if (!target.startsWith(baseDir)) {
            throw new BusinessException(400, "非法文件路径");
        }
        return target;
    }
}
