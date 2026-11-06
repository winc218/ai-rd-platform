package com.bank.aird.service;

import com.bank.aird.common.IdGenerator;
import com.bank.aird.entity.ExportRecord;
import com.bank.aird.entity.Sprint;
import com.bank.aird.entity.UserStory;
import com.bank.aird.repository.ExportRecordRepository;
import com.bank.aird.repository.SprintRepository;
import com.bank.aird.repository.UserStoryRepository;
import org.apache.poi.ss.usermodel.CellStyle;
import org.apache.poi.ss.usermodel.Font;
import org.apache.poi.ss.usermodel.Row;
import org.apache.poi.ss.usermodel.Sheet;
import org.apache.poi.xssf.streaming.SXSSFWorkbook;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.io.ByteArrayOutputStream;
import java.util.List;
import java.util.Map;

/**
 * Excel 清单导出（POI SXSSF 流式，固定 9 列，第 9 列「指派人」= 故事牵头人三级回退）。
 * 供 CICD 平台导入（仅清单导出/导入衔接，不实时同步、不回写）。
 */
@Service
public class ExcelExportService {

    /** 固定 9 列（列顺序不可变）。 */
    public static final String[] HEADERS = {
            "故事名称", "功能描述", "用户范围及权限", "功能界面描述",
            "验收标准(AC)", "迭代名称", "任务模板ID", "故事点", "指派人"};

    private final UserStoryRepository userStoryRepository;
    private final SprintRepository sprintRepository;
    private final SpecExtractService specExtractService;
    private final AcService acService;
    private final UserStoryService userStoryService;
    private final ExportRecordRepository exportRecordRepository;
    private final IdGenerator idGenerator;

    public ExcelExportService(UserStoryRepository userStoryRepository,
                              SprintRepository sprintRepository,
                              SpecExtractService specExtractService,
                              AcService acService,
                              UserStoryService userStoryService,
                              ExportRecordRepository exportRecordRepository,
                              IdGenerator idGenerator) {
        this.userStoryRepository = userStoryRepository;
        this.sprintRepository = sprintRepository;
        this.specExtractService = specExtractService;
        this.acService = acService;
        this.userStoryService = userStoryService;
        this.exportRecordRepository = exportRecordRepository;
        this.idGenerator = idGenerator;
    }

    /** 按迭代导出（计划会确认后）。 */
    @Transactional
    public byte[] exportBySprint(Long sprintId, Long operatorId) {
        Sprint sprint = sprintRepository.findById(sprintId)
                .orElseThrow(() -> com.bank.aird.common.BusinessException.notFound("迭代不存在: " + sprintId));
        List<UserStory> stories = userStoryRepository.findBySprintId(sprintId);
        byte[] bytes = writeWorkbook(stories);
        writeExportRecord("SPRINT", sprintId, operatorId, stories.size());
        return bytes;
    }

    /** 按需求导出（可选 sprintId 过滤）。 */
    @Transactional
    public byte[] exportByRequirement(Long requirementId, Long sprintId, Long operatorId) {
        List<UserStory> stories = userStoryRepository.findByRequirementId(requirementId).stream()
                .filter(s -> sprintId == null || sprintId.equals(s.getSprintId()))
                .toList();
        byte[] bytes = writeWorkbook(stories);
        writeExportRecord("REQUIREMENT", requirementId, operatorId, stories.size());
        return bytes;
    }

    private byte[] writeWorkbook(List<UserStory> stories) {
        try (SXSSFWorkbook workbook = new SXSSFWorkbook(100);
             ByteArrayOutputStream out = new ByteArrayOutputStream()) {
            Sheet sheet = workbook.createSheet("用户故事清单");
            CellStyle headerStyle = workbook.createCellStyle();
            Font headerFont = workbook.createFont();
            headerFont.setBold(true);
            headerStyle.setFont(headerFont);
            Row header = sheet.createRow(0);
            for (int i = 0; i < HEADERS.length; i++) {
                header.createCell(i).setCellValue(HEADERS[i]);
                header.getCell(i).setCellStyle(headerStyle);
            }
            int rowNum = 1;
            for (UserStory story : stories) {
                Row row = sheet.createRow(rowNum++);
                Map<String, String> spec = specExtractService.extract(story.getRequirementId());
                // AC 多条合并（计划会澄清后的内容）
                String acText = acService.listByStory(story.getId()).stream()
                        .map(a -> a.getContent())
                        .reduce((a, b) -> a + "；" + b).orElse(story.getAcceptanceCriteria() == null ? "" : story.getAcceptanceCriteria());
                String sprintName = story.getSprintId() == null ? ""
                        : sprintRepository.findById(story.getSprintId()).map(Sprint::getName).orElse("");
                row.createCell(0).setCellValue(story.getTitle());
                row.createCell(1).setCellValue(spec.get("functionalDesc"));
                row.createCell(2).setCellValue(spec.get("userScope"));
                row.createCell(3).setCellValue(spec.get("uiDesc"));
                row.createCell(4).setCellValue(acText);
                row.createCell(5).setCellValue(sprintName);
                row.createCell(6).setCellValue(story.getTaskTemplateId() == null ? 0 : story.getTaskTemplateId());
                row.createCell(7).setCellValue(story.getStoryPoint() == null ? 0 : story.getStoryPoint());
                // 第 9 列「指派人」：故事牵头人 → 特性牵头人 → 「未指派」
                row.createCell(8).setCellValue(userStoryService.resolveLeaderName(story));
            }
            for (int i = 0; i < HEADERS.length; i++) {
                sheet.setColumnWidth(i, 24 * 256);
            }
            workbook.write(out);
            workbook.dispose();
            return out.toByteArray();
        } catch (Exception e) {
            throw new com.bank.aird.common.BusinessException(500, "Excel 导出失败：" + e.getMessage());
        }
    }

    private void writeExportRecord(String scopeType, Long scopeId, Long operatorId, int rowCount) {
        int version = exportRecordRepository
                .findTopByScopeTypeAndScopeIdOrderByVersionDesc(scopeType, scopeId)
                .map(r -> r.getVersion() + 1).orElse(1);
        ExportRecord record = new ExportRecord();
        record.setId(idGenerator.nextId());
        record.setScopeType(scopeType);
        record.setScopeId(scopeId);
        record.setVersion(version);
        record.setOperatorId(operatorId);
        record.setTriggerPhase("PLANNING_CONFIRMED");
        record.setRowCount(rowCount);
        exportRecordRepository.save(record);
    }

    /** 导出历史。 */
    public List<ExportRecord> history(String scopeType, Long scopeId) {
        return exportRecordRepository.findByScopeTypeAndScopeIdOrderByVersionDesc(scopeType, scopeId);
    }
}
