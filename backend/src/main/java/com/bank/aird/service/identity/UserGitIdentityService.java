package com.bank.aird.service.identity;

import com.bank.aird.common.BusinessException;
import com.bank.aird.config.GitIdentityConfig;
import com.bank.aird.dto.identity.GitIdentityConfigUpdateRequest;
import com.bank.aird.dto.identity.GitIdentityConfigVO;
import com.bank.aird.dto.identity.GitIdentityImportResultVO;
import com.bank.aird.dto.identity.GitIdentityUpdateRequest;
import com.bank.aird.dto.identity.GitIdentityVO;
import com.bank.aird.entity.User;
import com.bank.aird.repository.UserRepository;
import com.bank.aird.service.AuditLogService;
import org.apache.poi.ss.usermodel.Cell;
import org.apache.poi.ss.usermodel.Row;
import org.apache.poi.ss.usermodel.Sheet;
import org.apache.poi.ss.usermodel.Workbook;
import org.apache.poi.ss.usermodel.WorkbookFactory;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.multipart.MultipartFile;

import java.io.BufferedReader;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/**
 * 用户 Git 身份维护服务（对齐 07 §21.1 接口 45~48 / PRD §4L.3）。
 *
 * <p>读取 / 更新（实时域校验 + 变更留痕）/ 批量导入（逐行校验）/ 域白黑名单配置。</p>
 */
@Service
public class UserGitIdentityService {

    private final UserRepository userRepository;
    private final GitIdentityValidator validator;
    private final GitIdentityConfig gitIdentityConfig;
    private final AuditLogService auditLogService;

    public UserGitIdentityService(UserRepository userRepository,
                                  GitIdentityValidator validator,
                                  GitIdentityConfig gitIdentityConfig,
                                  AuditLogService auditLogService) {
        this.userRepository = userRepository;
        this.validator = validator;
        this.gitIdentityConfig = gitIdentityConfig;
        this.auditLogService = auditLogService;
    }

    /** 读取用户 Git 身份（接口 45）。 */
    public GitIdentityVO get(Long userId) {
        return GitIdentityVO.of(getOrThrow(userId), validator);
    }

    /** 更新用户 Git 身份（接口 46）：实时域校验 + 变更留痕（V6）。 */
    @Transactional
    public GitIdentityVO update(Long userId, GitIdentityUpdateRequest req, Long operatorId) {
        if (req == null) {
            throw new BusinessException(400, "请求体不能为空");
        }
        User user = getOrThrow(userId);
        String beforeName = user.getGitName();
        String beforeEmail = user.getGitEmail();
        String beforeRef = user.getGitAccountRef();

        if (req.gitName() != null && !req.gitName().isBlank()) {
            user.setGitName(req.gitName().trim());
        }
        if (req.gitAccountRef() != null) {
            user.setGitAccountRef(req.gitAccountRef().isBlank() ? null : req.gitAccountRef().trim());
        }
        if (req.gitEmail() != null && !req.gitEmail().isBlank()) {
            String email = validator.normalize(req.gitEmail());
            // 域闸（黑名单 + 白名单）：只在开关开启时执行（v1.3 默认关闭，见 GitIdentityConfig）。
            // 关掉它们不等于放权：下面「全局唯一」照旧拦，它是防串号，与域无关。
            if (validator.isDomainCheckEnforced()) {
                if (validator.isBlockedDomain(email)) {
                    throw new BusinessException(400, "禁止使用个人邮箱域：" + validator.domainOf(email));
                }
                if (!validator.isDomainAllowed(email)) {
                    throw new BusinessException(400, "邮箱域不在白名单：" + validator.domainOf(email)
                            + "（允许：" + gitIdentityConfig.allowedDomainList() + "）");
                }
            }
            // 全局唯一（V4）：与域无关，任何开关下都必须校验
            validator.assertEmailUnique(email, userId);
            user.setGitEmail(email);
            // 域校验通过 → 置 gitEmailVerified=true（V1）
            user.setGitEmailVerified(true);
        }
        user.setUpdatedAt(Instant.now());
        userRepository.save(user);

        auditLogService.log(null, operatorId, "SYSTEM", "USER_GIT_IDENTITY_UPDATE", null, null,
                Map.of("userId", userId,
                        "before", nullToEmpty(beforeName) + "/" + nullToEmpty(beforeEmail) + "/" + nullToEmpty(beforeRef),
                        "after", nullToEmpty(user.getGitName()) + "/" + nullToEmpty(user.getGitEmail())
                                + "/" + nullToEmpty(user.getGitAccountRef())));
        return GitIdentityVO.of(user, validator);
    }

    /** 批量导入（接口 47）：CSV / XLSX，逐行校验域，返回成功/失败行。 */
    @Transactional
    public GitIdentityImportResultVO importFile(MultipartFile file, Long operatorId) {
        if (file == null || file.isEmpty()) {
            throw new BusinessException(400, "导入文件不能为空");
        }
        String filename = file.getOriginalFilename() == null ? "" : file.getOriginalFilename().toLowerCase(Locale.ROOT);
        List<GitIdentityImportResultVO.Row> results = new ArrayList<>();
        int rowNo = 0;
        try {
            if (filename.endsWith(".xlsx") || filename.endsWith(".xls")) {
                rowNo = importExcel(file, operatorId, results);
            } else {
                rowNo = importCsv(file, operatorId, results);
            }
        } catch (BusinessException e) {
            throw e;
        } catch (Exception e) {
            throw new BusinessException(400, "导入文件解析失败：" + e.getMessage());
        }
        long success = results.stream().filter(GitIdentityImportResultVO.Row::success).count();
        return new GitIdentityImportResultVO(rowNo, (int) success, rowNo - (int) success, results);
    }

    private int importExcel(MultipartFile file, Long operatorId,
                            List<GitIdentityImportResultVO.Row> results) throws Exception {
        int count = 0;
        try (Workbook wb = WorkbookFactory.create(file.getInputStream())) {
            Sheet sheet = wb.getSheetAt(0);
            for (int i = 0; i <= sheet.getLastRowNum(); i++) {
                Row row = sheet.getRow(i);
                if (row == null) {
                    continue;
                }
                String username = cell(row, 0);
                String gitName = cell(row, 1);
                String gitEmail = cell(row, 2);
                String gitAccountRef = cell(row, 3);
                if (i == 0 && isHeader(username)) {
                    continue;
                }
                if (username == null || username.isBlank()) {
                    continue;
                }
                count++;
                results.add(applyRow(count, username, gitName, gitEmail, gitAccountRef, operatorId));
            }
        }
        return count;
    }

    private int importCsv(MultipartFile file, Long operatorId,
                          List<GitIdentityImportResultVO.Row> results) throws Exception {
        int count = 0;
        try (BufferedReader reader = new BufferedReader(
                new InputStreamReader(file.getInputStream(), StandardCharsets.UTF_8))) {
            String line;
            boolean first = true;
            while ((line = reader.readLine()) != null) {
                if (line.isBlank()) {
                    continue;
                }
                String[] parts = line.split(",", -1);
                String username = parts.length > 0 ? parts[0].trim() : "";
                if (first && isHeader(username)) {
                    first = false;
                    continue;
                }
                first = false;
                if (username.isBlank()) {
                    continue;
                }
                String gitName = parts.length > 1 ? parts[1].trim() : null;
                String gitEmail = parts.length > 2 ? parts[2].trim() : null;
                String gitAccountRef = parts.length > 3 ? parts[3].trim() : null;
                count++;
                results.add(applyRow(count, username, gitName, gitEmail, gitAccountRef, operatorId));
            }
        }
        return count;
    }

    private GitIdentityImportResultVO.Row applyRow(int rowNo, String username, String gitName,
                                                   String gitEmail, String gitAccountRef, Long operatorId) {
        User user = userRepository.findByUsername(username).orElse(null);
        if (user == null) {
            return new GitIdentityImportResultVO.Row(rowNo, username, false, "账号不存在");
        }
        String email = validator.normalize(gitEmail);
        if (email == null || email.isBlank()) {
            return new GitIdentityImportResultVO.Row(rowNo, username, false, "邮箱为空");
        }
        // 与手工保存同一口径：域闸只在开关开启时执行，否则「界面能存、导入存不进」会自相矛盾
        if (validator.isDomainCheckEnforced()) {
            if (validator.isBlockedDomain(email)) {
                return new GitIdentityImportResultVO.Row(rowNo, username, false,
                        "禁止个人邮箱域：" + validator.domainOf(email));
            }
            if (!validator.isDomainAllowed(email)) {
                return new GitIdentityImportResultVO.Row(rowNo, username, false,
                        "邮箱域不在白名单：" + validator.domainOf(email));
            }
        }
        try {
            validator.assertEmailUnique(email, user.getId());
        } catch (BusinessException e) {
            return new GitIdentityImportResultVO.Row(rowNo, username, false, e.getMessage());
        }
        user.setGitName(gitName == null || gitName.isBlank() ? user.getGitName() : gitName);
        user.setGitEmail(email);
        user.setGitEmailVerified(true);
        if (gitAccountRef != null && !gitAccountRef.isBlank()) {
            user.setGitAccountRef(gitAccountRef);
        }
        user.setUpdatedAt(Instant.now());
        userRepository.save(user);
        auditLogService.log(null, operatorId, "SYSTEM", "USER_GIT_IDENTITY_IMPORT", null, null,
                Map.of("userId", user.getId(), "gitEmail", email));
        return new GitIdentityImportResultVO.Row(rowNo, username, true, "导入成功");
    }

    private String cell(Row row, int idx) {
        Cell c = row.getCell(idx);
        return c == null ? null : switch (c.getCellType()) {
            case STRING -> c.getStringCellValue();
            case NUMERIC -> String.valueOf((long) c.getNumericCellValue());
            case BOOLEAN -> String.valueOf(c.getBooleanCellValue());
            default -> null;
        };
    }

    private boolean isHeader(String first) {
        return first == null || first.contains("username") || first.contains("账号") || first.contains("用户名");
    }

    /** 读取邮箱域配置（接口 48 GET）。 */
    public GitIdentityConfigVO getConfig() {
        return GitIdentityConfigVO.of(gitIdentityConfig);
    }

    /** 更新邮箱域配置（接口 48 PUT）。 */
    @Transactional
    public GitIdentityConfigVO updateConfig(GitIdentityConfigUpdateRequest req) {
        if (req == null) {
            throw new BusinessException(400, "请求体不能为空");
        }
        if (req.allowedDomains() != null && !req.allowedDomains().isEmpty()) {
            gitIdentityConfig.setAllowedDomains(String.join(",", normalizeDomains(req.allowedDomains())));
        }
        if (req.blockedDomains() != null && !req.blockedDomains().isEmpty()) {
            gitIdentityConfig.setBlockedDomains(String.join(",", normalizeDomains(req.blockedDomains())));
        }
        return GitIdentityConfigVO.of(gitIdentityConfig);
    }

    private List<String> normalizeDomains(List<String> domains) {
        List<String> list = new ArrayList<>();
        for (String d : domains) {
            if (d == null) {
                continue;
            }
            String v = d.trim().toLowerCase(Locale.ROOT);
            if (v.startsWith("@")) {
                v = v.substring(1);
            }
            if (!v.isEmpty()) {
                list.add(v);
            }
        }
        return list;
    }

    private User getOrThrow(Long userId) {
        return userRepository.findById(userId)
                .orElseThrow(() -> BusinessException.notFound("用户不存在: " + userId));
    }

    private String nullToEmpty(String s) {
        return s == null ? "" : s;
    }
}
