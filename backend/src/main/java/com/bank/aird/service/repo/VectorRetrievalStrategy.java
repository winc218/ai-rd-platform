package com.bank.aird.service.repo;

import com.bank.aird.config.RepoRetrievalConfig;
import com.bank.aird.config.StorageService;
import com.bank.aird.entity.RepoMemoryChunk;
import com.bank.aird.enums.EmbeddingMode;
import com.bank.aird.repository.RepoMemoryChunkRepository;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;

import java.nio.ByteBuffer;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

/**
 * 向量检索策略（有 embedding 时的最佳路径，对齐 07 §6.4 / §6.5）。
 *
 * <p>向量本体存 OBS（库中只存 {@code vectorRef}）；相似度在应用内存中计算（无需引入向量库）。
 * <b>#36 现网无 embedding → 本策略保留实现与配置、默认不启用</b>（后续接入 embedding 时仅需配置
 * {@code base-url}/{@code model} 并切 {@code mode=auto|vector}，代码零改动）。</p>
 *
 * <p>无外部 embedding 服务时，{@link #embed(String)} 采用确定性的哈希词袋嵌入，保证策略可编译、可单测。</p>
 */
@Component
public class VectorRetrievalStrategy implements RepoRetrievalStrategy {

    private static final Logger log = LoggerFactory.getLogger(VectorRetrievalStrategy.class);

    /** 嵌入维度（哈希词袋）。 */
    public static final int DIM = 64;

    private final RepoMemoryChunkRepository chunkRepository;
    private final StorageService storageService;
    private final RepoRetrievalConfig retrievalConfig;

    public VectorRetrievalStrategy(RepoMemoryChunkRepository chunkRepository,
                                   StorageService storageService,
                                   RepoRetrievalConfig retrievalConfig) {
        this.chunkRepository = chunkRepository;
        this.storageService = storageService;
        this.retrievalConfig = retrievalConfig;
    }

    @Override
    public EmbeddingMode mode() {
        return EmbeddingMode.VECTOR;
    }

    @Override
    public List<RetrievalHit> retrieve(Long repoId, String modulePath, String query, int topK) {
        if (repoId == null) {
            return List.of();
        }
        int limit = topK > 0 ? topK : retrievalConfig.getTopK();
        float[] queryVector = embed(query);
        List<RetrievalHit> hits = new ArrayList<>();
        for (RepoMemoryChunk c : chunkRepository.findByRepoId(repoId)) {
            if (modulePath != null && !modulePath.isBlank() && c.getModulePath() != null
                    && !c.getModulePath().startsWith(modulePath.trim())) {
                continue;
            }
            if (c.getVectorRef() == null || c.getVectorRef().isBlank()) {
                continue;
            }
            float[] vector;
            try {
                vector = decodeVector(storageService.load(c.getVectorRef()));
            } catch (Exception e) {
                log.warn("向量载入失败，跳过片段 {}：{}", c.getVectorRef(), e.getMessage());
                continue;
            }
            double score = cosine(queryVector, vector);
            if (score <= 0) {
                continue;
            }
            hits.add(new RetrievalHit(repoId, c.getModulePath(), c.getFilePath(), c.getSymbolName(),
                    c.getSummary(), score, "向量相似度 " + String.format(Locale.ROOT, "%.4f", score)));
        }
        hits.sort((a, b) -> Double.compare(b.score(), a.score()));
        return hits.size() > limit ? new ArrayList<>(hits.subList(0, limit)) : hits;
    }

    // ---------- 嵌入与向量编解码（供索引期写入 OBS 复用） ----------

    /**
     * 确定性哈希词袋嵌入（无外部 embedding 服务时的本地实现）。
     *
     * @return L2 归一化后的定长向量
     */
    public static float[] embed(String text) {
        float[] v = new float[DIM];
        if (text == null || text.isBlank()) {
            return v;
        }
        String lower = text.toLowerCase(Locale.ROOT);
        StringBuilder run = new StringBuilder();
        for (int i = 0; i <= lower.length(); i++) {
            char ch = i < lower.length() ? lower.charAt(i) : ' ';
            boolean word = Character.isLetterOrDigit(ch) || (ch >= 0x4E00 && ch <= 0x9FFF);
            if (word) {
                run.append(ch);
            } else if (run.length() > 0) {
                accumulate(v, run.toString());
                run.setLength(0);
            }
        }
        return l2Normalize(v);
    }

    private static void accumulate(float[] v, String token) {
        int idx = Math.floorMod(token.hashCode(), DIM);
        v[idx] += 1.0f;
        // 支持中文单字 2-gram 提升区分度
        for (int i = 0; i + 1 < token.length(); i++) {
            int g = Math.floorMod((token.substring(i, i + 2)).hashCode(), DIM);
            v[g] += 0.5f;
        }
    }

    private static float[] l2Normalize(float[] v) {
        double norm = 0;
        for (float x : v) {
            norm += (double) x * x;
        }
        norm = Math.sqrt(norm);
        if (norm == 0) {
            return v;
        }
        for (int i = 0; i < v.length; i++) {
            v[i] = (float) (v[i] / norm);
        }
        return v;
    }

    /** 向量编码为字节（写入 OBS）。 */
    public static byte[] encodeVector(float[] v) {
        ByteBuffer buf = ByteBuffer.allocate(v.length * 4);
        for (float x : v) {
            buf.putFloat(x);
        }
        return buf.array();
    }

    /** 字节解码为向量（从 OBS 读取）。 */
    public static float[] decodeVector(byte[] bytes) {
        if (bytes == null || bytes.length < 4) {
            return new float[0];
        }
        ByteBuffer buf = ByteBuffer.wrap(bytes);
        float[] v = new float[bytes.length / 4];
        for (int i = 0; i < v.length; i++) {
            v[i] = buf.getFloat();
        }
        return v;
    }

    private static double cosine(float[] a, float[] b) {
        if (a.length == 0 || b.length == 0 || a.length != b.length) {
            return 0;
        }
        double dot = 0;
        double na = 0;
        double nb = 0;
        for (int i = 0; i < a.length; i++) {
            dot += (double) a[i] * b[i];
            na += (double) a[i] * a[i];
            nb += (double) b[i] * b[i];
        }
        if (na == 0 || nb == 0) {
            return 0;
        }
        return dot / (Math.sqrt(na) * Math.sqrt(nb));
    }
}
