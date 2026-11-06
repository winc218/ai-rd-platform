package com.bank.aird.service.claim;

import com.bank.aird.common.IdGenerator;
import com.bank.aird.entity.MrApprovalRecord;
import com.bank.aird.repository.MrApprovalRecordRepository;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.transaction.annotation.Transactional;

import static org.junit.jupiter.api.Assertions.assertThrows;

/**
 * approve 回查记录去重（P2-2）：{@code dedup_key} 唯一约束拦截双通道并发重复写。
 *
 * <p>同时验证 V12 迁移（{@code dedup_key} + {@code uk_mr_approval_dedup}）已生效。</p>
 */
@SpringBootTest
@Transactional
class MrApprovalRecordDedupTest {

    @Autowired
    private MrApprovalRecordRepository mrApprovalRecordRepository;

    @Autowired
    private IdGenerator idGenerator;

    @Test
    void duplicateDedupKeyRejectedByUniqueConstraint() {
        String key = "dedup-" + System.nanoTime();

        MrApprovalRecord first = new MrApprovalRecord();
        first.setId(idGenerator.nextId());
        first.setCodeGenTaskId(1L);
        first.setMrIid("1");
        first.setDedupKey(key);
        mrApprovalRecordRepository.saveAndFlush(first);

        MrApprovalRecord second = new MrApprovalRecord();
        second.setId(idGenerator.nextId());
        second.setCodeGenTaskId(1L);
        second.setMrIid("1");
        second.setDedupKey(key);

        assertThrows(DataIntegrityViolationException.class,
                () -> mrApprovalRecordRepository.saveAndFlush(second),
                "相同去重键应被唯一约束拒绝（防重复追加）");
    }
}
