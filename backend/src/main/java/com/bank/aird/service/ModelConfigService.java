package com.bank.aird.service;

import com.bank.aird.common.BusinessException;
import com.bank.aird.common.IdGenerator;
import com.bank.aird.entity.ModelConfig;
import com.bank.aird.repository.ModelConfigRepository;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.util.List;

/**
 * AI 模型配置服务（OpenAI 兼容接口 base_url/api_key/model；默认走 Mock 模式）。
 */
@Service
public class ModelConfigService {

    private final ModelConfigRepository modelConfigRepository;
    private final IdGenerator idGenerator;

    public ModelConfigService(ModelConfigRepository modelConfigRepository, IdGenerator idGenerator) {
        this.modelConfigRepository = modelConfigRepository;
        this.idGenerator = idGenerator;
    }

    public List<ModelConfig> list() {
        return modelConfigRepository.findAll();
    }

    @Transactional
    public ModelConfig save(Long id, String name, String baseUrl, String apiKey,
                            String model, boolean defaultFlag, boolean active) {
        ModelConfig cfg = id == null ? new ModelConfig() : getOrThrow(id);
        if (id == null) {
            cfg.setId(idGenerator.nextId());
        }
        cfg.setName(name);
        cfg.setBaseUrl(baseUrl);
        if (apiKey != null && !apiKey.isBlank()) {
            // 演示环境简单可逆编码（生产应使用 KMS/AES-GCM）
            cfg.setApiKeyEnc(java.util.Base64.getEncoder().encodeToString(apiKey.getBytes()));
        }
        cfg.setModel(model);
        cfg.setActive(active);
        if (defaultFlag) {
            modelConfigRepository.findByDefaultFlagTrue().ifPresent(old -> {
                old.setDefaultFlag(false);
                modelConfigRepository.save(old);
            });
        }
        cfg.setDefaultFlag(defaultFlag);
        return modelConfigRepository.save(cfg);
    }

    @Transactional
    public void delete(Long id) {
        modelConfigRepository.delete(getOrThrow(id));
    }

    public ModelConfig getOrThrow(Long id) {
        return modelConfigRepository.findById(id)
                .orElseThrow(() -> BusinessException.notFound("模型配置不存在: " + id));
    }
}
