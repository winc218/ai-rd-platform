package com.bank.aird.service;

import com.bank.aird.entity.CodeSequence;
import com.bank.aird.repository.CodeSequenceRepository;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

/**
 * 全局唯一编号生成器：需求 REQ-{planCode}-{seq}、特性 F-{requirementCode}-{seq}、
 * 用户故事 US-{requirementCode}-{seq}（seq 为 3 位补零自增）。
 *
 * <p>实现：DB 序列表 + 事务内自增（Redis 不可用时的标准兜底，H2/GoldenDB 均适用）。</p>
 */
@Service
public class CodeGenerator {

    private final CodeSequenceRepository sequenceRepository;

    public CodeGenerator(CodeSequenceRepository sequenceRepository) {
        this.sequenceRepository = sequenceRepository;
    }

    /** 需求编号。 */
    @Transactional(propagation = Propagation.REQUIRED)
    public String nextRequirementCode(String planCode) {
        long seq = incr("code:seq:req:" + planCode);
        return "REQ-" + planCode + "-" + pad(seq);
    }

    /** 特性编号。 */
    @Transactional(propagation = Propagation.REQUIRED)
    public String nextFeatureCode(String requirementCode) {
        long seq = incr("code:seq:feat:" + requirementCode);
        return "F-" + requirementCode + "-" + pad(seq);
    }

    /** 用户故事编号。 */
    @Transactional(propagation = Propagation.REQUIRED)
    public String nextStoryCode(String requirementCode) {
        long seq = incr("code:seq:story:" + requirementCode);
        return "US-" + requirementCode + "-" + pad(seq);
    }

    /** 投产计划编号 REL-{year}-{seq}。 */
    @Transactional(propagation = Propagation.REQUIRED)
    public String nextReleaseCode(int year) {
        long seq = incr("code:seq:release:" + year);
        return "REL-" + year + "-" + pad(seq);
    }

    /** 迭代编号 SPR-{year}-{seq}。 */
    @Transactional(propagation = Propagation.REQUIRED)
    public String nextSprintCode(int year) {
        long seq = incr("code:seq:sprint:" + year);
        return "SPR-" + year + "-" + pad(seq);
    }

    /** 通用序列自增（供测试与演示数据使用）。 */
    @Transactional(propagation = Propagation.REQUIRED)
    public long incr(String key) {
        CodeSequence cs = sequenceRepository.findById(key).orElseGet(() -> {
            CodeSequence created = new CodeSequence();
            created.setSeqKey(key);
            created.setSeqValue(0L);
            return created;
        });
        cs.setSeqValue(cs.getSeqValue() + 1);
        sequenceRepository.save(cs);
        return cs.getSeqValue();
    }

    private String pad(long seq) {
        return String.format("%03d", seq);
    }
}
