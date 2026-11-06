package com.bank.aird.service;

import com.bank.aird.entity.Requirement;
import com.bank.aird.entity.UserStory;
import com.bank.aird.enums.RequirementStatus;
import com.bank.aird.repository.RequirementRepository;
import com.bank.aird.repository.UserRepository;
import com.bank.aird.repository.UserStoryRepository;
import org.apache.poi.xssf.usermodel.XSSFWorkbook;
import org.apache.poi.ss.usermodel.Row;
import org.apache.poi.ss.usermodel.Sheet;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.transaction.annotation.Transactional;

import java.io.ByteArrayInputStream;
import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

/**
 * Excel 导出（验收点 8）：固定 9 列（含「指派人」列），POI 生成文件可解析下载。
 */
@SpringBootTest
@Transactional
class ExcelExportServiceTest {

    @Autowired
    private ExcelExportService excelExportService;
    @Autowired
    private RequirementRepository requirementRepository;
    @Autowired
    private UserStoryRepository userStoryRepository;
    @Autowired
    private UserRepository userRepository;

    private Requirement requirementWithStories() {
        return requirementRepository.findAll().stream()
                .filter(r -> r.getStatus() == RequirementStatus.COMPLETED)
                .filter(r -> !userStoryRepository.findByRequirementId(r.getId()).isEmpty())
                .findFirst()
                .orElseThrow(() -> new IllegalStateException("演示数据缺少带故事的已完成需求"));
    }

    @Test
    void exportGeneratesNineColumnsWithAssignee() throws Exception {
        Requirement req = requirementWithStories();
        Long operatorId = userRepository.findByUsername("reqm").orElseThrow().getId();
        byte[] bytes = excelExportService.exportByRequirement(req.getId(), null, operatorId);
        assertTrue(bytes.length > 0, "导出文件不应为空");

        try (XSSFWorkbook workbook = new XSSFWorkbook(new ByteArrayInputStream(bytes))) {
            Sheet sheet = workbook.getSheetAt(0);
            Row header = sheet.getRow(0);
            // 固定 9 列且顺序不可变
            assertEquals(9, header.getLastCellNum(), "Excel 应为 9 列");
            for (int i = 0; i < ExcelExportService.HEADERS.length; i++) {
                assertEquals(ExcelExportService.HEADERS[i], header.getCell(i).getStringCellValue(),
                        "第 " + (i + 1) + " 列标题不符");
            }
            assertEquals("指派人", header.getCell(8).getStringCellValue(), "第 9 列应为「指派人」");
            // 数据行数 = 该需求故事数；指派人列非空（三级回退兜底「未指派」）
            List<UserStory> stories = userStoryRepository.findByRequirementId(req.getId());
            assertEquals(stories.size(), sheet.getLastRowNum(), "数据行数应与故事数一致");
            Row firstData = sheet.getRow(1);
            assertNotNull(firstData.getCell(8));
            assertFalse(firstData.getCell(8).getStringCellValue().isBlank(), "指派人列不应为空");
            // AC 列（第 5 列）非空
            assertFalse(firstData.getCell(4).getStringCellValue().isBlank(), "验收标准列不应为空");
        }
    }
}
