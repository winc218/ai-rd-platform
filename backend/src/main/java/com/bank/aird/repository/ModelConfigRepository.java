package com.bank.aird.repository;

import com.bank.aird.entity.ModelConfig;
import org.springframework.data.jpa.repository.JpaRepository;

import java.util.List;
import java.util.Optional;

public interface ModelConfigRepository extends JpaRepository<ModelConfig, Long> {
    Optional<ModelConfig> findByDefaultFlagTrue();

    /**
     * 多值查询（<b>AI 模式裁决专用</b>）。
     *
     * <p>为什么不用 {@link #findByDefaultFlagTrue()}：它返回 {@code Optional}，库里一旦有两条
     * {@code default_flag=true}，Spring Data 直接抛 {@code IncorrectResultSizeDataAccessException}
     * —— 不是"取第一条"，而是整个请求 500。<b>配置页 500</b> 属于不可接受故障，所以模式裁决走多值
     * 查询并按 id 倒序取首行。</p>
     */
    List<ModelConfig> findAllByDefaultFlagTrueOrderByIdDesc();
}
