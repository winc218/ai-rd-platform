package com.bank.aird.service.repo;

import com.bank.aird.config.RepoRetrievalConfig;
import com.bank.aird.entity.RepoMemoryChunk;
import com.bank.aird.entity.RepoModule;
import com.bank.aird.enums.EmbeddingMode;
import com.bank.aird.repository.RepoMemoryChunkRepository;
import com.bank.aird.repository.RepoModuleRepository;
import org.springframework.stereotype.Component;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;

/**
 * 关键词检索策略（#36 现网主路径，对齐 07 §6.4 / §6.5）。
 *
 * <p>无 embedding 时的降级检索：{@code chunk.keywords} 匹配 + {@code module_path}/{@code file_path} 命中 +
 * 包前缀（{@code packagePrefix}）前缀匹配 + 摘要（{@code summary}）参与打分 → TopK。</p>
 *
 * <p><b>降级保证</b>：本策略不依赖任何外部服务，永远可用、不抛错。</p>
 */
@Component
public class KeywordRetrievalStrategy implements RepoRetrievalStrategy {

    /** 关键词命中权重。 */
    private static final double W_KEYWORD = 3.0;
    /** 符号名命中权重。 */
    private static final double W_SYMBOL = 3.0;
    /** 模块/文件路径命中权重。 */
    private static final double W_PATH = 2.0;
    /** 摘要命中权重。 */
    private static final double W_SUMMARY = 1.0;
    /** 模块范围前缀匹配加成。 */
    private static final double B_SCOPE = 2.0;
    /** 包前缀匹配加成。 */
    private static final double B_PACKAGE = 2.0;

    private final RepoMemoryChunkRepository chunkRepository;
    private final RepoModuleRepository moduleRepository;
    private final RepoRetrievalConfig retrievalConfig;

    public KeywordRetrievalStrategy(RepoMemoryChunkRepository chunkRepository,
                                    RepoModuleRepository moduleRepository,
                                    RepoRetrievalConfig retrievalConfig) {
        this.chunkRepository = chunkRepository;
        this.moduleRepository = moduleRepository;
        this.retrievalConfig = retrievalConfig;
    }

    @Override
    public EmbeddingMode mode() {
        return EmbeddingMode.KEYWORD;
    }

    @Override
    public List<RetrievalHit> retrieve(Long repoId, String modulePath, String query, int topK) {
        if (repoId == null) {
            return List.of();
        }
        int limit = topK > 0 ? topK : retrievalConfig.getTopK();
        Set<String> tokens = tokenize(query);
        List<RepoMemoryChunk> all = chunkRepository.findByRepoId(repoId);
        if (all.isEmpty()) {
            return List.of();
        }
        // 模块范围优先：先按档案锁定的模块路径收敛范围（缩小范围、提升命中率）
        List<RepoMemoryChunk> candidates = scopeFilter(all, modulePath);
        // 模块路径 → 包前缀 映射（packagePrefix 前缀匹配）
        Map<String, String> packagePrefixOf = packagePrefixIndex(repoId);

        List<RetrievalHit> hits = new ArrayList<>();
        for (RepoMemoryChunk c : candidates) {
            Scored scored = score(c, tokens, modulePath, packagePrefixOf.get(c.getModulePath()));
            if (scored.score() <= 0) {
                continue;
            }
            hits.add(new RetrievalHit(repoId, c.getModulePath(), c.getFilePath(), c.getSymbolName(),
                    c.getSummary(), scored.score(), scored.reason()));
        }
        hits.sort((a, b) -> Double.compare(b.score(), a.score()));
        return hits.size() > limit ? new ArrayList<>(hits.subList(0, limit)) : hits;
    }

    // ---------- 内部 ----------

    private record Scored(double score, String reason) {
    }

    private List<RepoMemoryChunk> scopeFilter(List<RepoMemoryChunk> all, String modulePath) {
        if (modulePath == null || modulePath.isBlank()) {
            return all;
        }
        String scope = modulePath.trim();
        List<RepoMemoryChunk> scoped = new ArrayList<>();
        for (RepoMemoryChunk c : all) {
            String mp = c.getModulePath();
            if (mp != null && (mp.equals(scope) || mp.startsWith(scope))) {
                scoped.add(c);
            }
        }
        return scoped.isEmpty() ? all : scoped;
    }

    private Map<String, String> packagePrefixIndex(Long repoId) {
        Map<String, String> map = new HashMap<>();
        for (RepoModule m : moduleRepository.findByRepoIdOrderBySortAsc(repoId)) {
            if (m.getModulePath() != null && m.getPackagePrefix() != null) {
                map.put(m.getModulePath(), m.getPackagePrefix().trim().toLowerCase(Locale.ROOT));
            }
        }
        return map;
    }

    private Scored score(RepoMemoryChunk c, Set<String> tokens, String modulePath, String packagePrefix) {
        double score = 0;
        StringBuilder reason = new StringBuilder();
        Set<String> keywords = splitTokens(c.getKeywords());
        Set<String> symbol = tokenizeWords(c.getSymbolName());
        Set<String> path = tokenize(c.getFilePath() == null ? "" : c.getFilePath().replace('/', ' '));
        Set<String> summary = tokenizeWords(c.getSummary());

        int kwHit = countHit(tokens, keywords);
        int symHit = countHit(tokens, symbol);
        int pathHit = countHit(tokens, path);
        int sumHit = countHit(tokens, summary);
        score += kwHit * W_KEYWORD + symHit * W_SYMBOL + pathHit * W_PATH + sumHit * W_SUMMARY;
        if (kwHit > 0) reason.append("命中关键词 ").append(kwHit).append(" 个；");
        if (symHit > 0) reason.append("命中符号名；");
        if (pathHit > 0) reason.append("命中路径；");
        if (sumHit > 0) reason.append("摘要参与打分；");

        // 模块范围前缀匹配加成
        if (modulePath != null && !modulePath.isBlank() && c.getModulePath() != null
                && c.getModulePath().startsWith(modulePath.trim())) {
            score += B_SCOPE;
            reason.append("模块范围匹配；");
        }
        // 包前缀匹配加成（query 命中 packagePrefix）
        if (packagePrefix != null && !packagePrefix.isBlank()) {
            for (String t : tokens) {
                if (!t.isBlank() && packagePrefix.contains(t)) {
                    score += B_PACKAGE;
                    reason.append("包前缀匹配（").append(packagePrefix).append("）；");
                    break;
                }
            }
        }
        if (tokens.isEmpty()) {
            // 无查询词时按符号/摘要存在度给出基线分，保证仍可返回候选
            score = c.getSymbolName() == null ? 0 : 0.1;
            reason.append("无查询词，按片段存在度返回；");
        }
        if (score > 0 && reason.length() == 0) {
            reason.append("关键词匹配；");
        }
        return new Scored(score, reason.toString());
    }

    private int countHit(Set<String> query, Set<String> hay) {
        if (query.isEmpty() || hay.isEmpty()) {
            return 0;
        }
        int n = 0;
        for (String t : query) {
            if (hay.contains(t)) {
                n++;
            }
        }
        return n;
    }

    private Set<String> splitTokens(String text) {
        Set<String> set = new HashSet<>();
        if (text == null || text.isBlank()) {
            return set;
        }
        for (String part : text.split("[\\s,，;；|]+")) {
            if (!part.isBlank()) {
                set.add(part.toLowerCase(Locale.ROOT));
            }
        }
        return set;
    }

    /** 仅英文/数字词切分（符号名、摘要）。 */
    private Set<String> tokenizeWords(String text) {
        Set<String> set = new HashSet<>();
        if (text == null || text.isBlank()) {
            return set;
        }
        for (String w : text.toLowerCase(Locale.ROOT).split("[^a-z0-9]+")) {
            if (w.length() >= 2) {
                set.add(w);
            }
        }
        return set;
    }

    /** 中文 2-gram + 英文/数字词切分（查询、路径）。 */
    private Set<String> tokenize(String text) {
        Set<String> set = new HashSet<>();
        if (text == null || text.isBlank()) {
            return set;
        }
        String lower = text.toLowerCase(Locale.ROOT);
        StringBuilder run = new StringBuilder();
        boolean runCjk = false;
        for (int i = 0; i < lower.length(); i++) {
            char ch = lower.charAt(i);
            boolean cjk = ch >= 0x4E00 && ch <= 0x9FFF;
            boolean word = Character.isLetterOrDigit(ch);
            if (cjk) {
                if (run.length() > 0 && !runCjk) {
                    addLatin(run, set);
                    run.setLength(0);
                }
                run.append(ch);
                runCjk = true;
            } else if (word) {
                if (run.length() > 0 && runCjk) {
                    addCjk(run, set);
                    run.setLength(0);
                }
                run.append(ch);
                runCjk = false;
            } else {
                if (run.length() > 0) {
                    if (runCjk) addCjk(run, set);
                    else addLatin(run, set);
                    run.setLength(0);
                }
            }
        }
        if (run.length() > 0) {
            if (runCjk) addCjk(run, set);
            else addLatin(run, set);
        }
        return set;
    }

    private void addCjk(StringBuilder run, Set<String> set) {
        String s = run.toString();
        for (int i = 0; i + 1 < s.length(); i++) {
            set.add(s.substring(i, i + 2));
        }
        if (s.length() == 1) {
            set.add(s);
        }
    }

    private void addLatin(StringBuilder run, Set<String> set) {
        String s = run.toString();
        if (s.length() >= 2) {
            set.add(s);
        }
    }
}
