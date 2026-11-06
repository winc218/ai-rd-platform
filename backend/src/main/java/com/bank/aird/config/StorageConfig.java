package com.bank.aird.config;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

/**
 * 存储服务装配。
 *
 * <p>三种类型（{@code app.storage.type}）：</p>
 * <ul>
 *   <li>{@code local}（默认）：本地磁盘，零依赖，开箱即跑；</li>
 *   <li>{@code obs}：华为 OBS（原生 SDK {@code esdk-obs-java}，与行内一致）；</li>
 *   <li>{@code s3}：标准 S3 兼容端点（MinIO/Ceph 等，OkHttp + SigV4，零 SDK 依赖）。</li>
 * </ul>
 */
@Configuration
public class StorageConfig {

    @Bean(destroyMethod = "close")
    @ConditionalOnProperty(name = "app.storage.type", havingValue = "obs")
    public StorageService obsStorageService(
            @Value("${app.storage.obs.endpoint:}") String endpoint,
            @Value("${app.storage.obs.access-key:}") String accessKey,
            @Value("${app.storage.obs.secret-key:}") String secretKey,
            @Value("${app.storage.obs.bucket:}") String bucket,
            @Value("${app.storage.obs.base-path:}") String basePath) {
        return new ObsStorageService(endpoint, accessKey, secretKey, bucket, basePath);
    }

    @Bean
    @ConditionalOnProperty(name = "app.storage.type", havingValue = "s3")
    public StorageService s3StorageService(
            @Value("${app.storage.s3.endpoint:}") String endpoint,
            @Value("${app.storage.s3.access-key:}") String accessKey,
            @Value("${app.storage.s3.secret-key:}") String secretKey,
            @Value("${app.storage.s3.bucket:}") String bucket,
            @Value("${app.storage.s3.region:us-east-1}") String region,
            @Value("${app.storage.s3.base-path:}") String basePath,
            @Value("${app.storage.s3.path-style:true}") boolean pathStyle) {
        return new S3StorageService(endpoint, accessKey, secretKey, bucket, region, basePath, pathStyle);
    }

    @Bean
    @ConditionalOnProperty(name = "app.storage.type", havingValue = "local", matchIfMissing = true)
    public StorageService localStorageService(@Value("${app.storage.local-dir:./data/files}") String localDir) {
        return new LocalStorageService(localDir);
    }
}
