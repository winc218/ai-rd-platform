package com.bank.aird.service.codegen;

import com.bank.aird.common.IdGenerator;
import com.bank.aird.entity.CodeGenTask;
import com.bank.aird.entity.Requirement;
import com.bank.aird.entity.UserStory;
import com.bank.aird.enums.CodeGenMode;
import com.bank.aird.enums.CodeGenStatus;
import com.bank.aird.enums.RequirementStatus;
import com.bank.aird.enums.SourceEnum;
import com.bank.aird.repository.CodeGenTaskRepository;
import com.bank.aird.repository.RequirementRepository;
import com.bank.aird.repository.UserStoryRepository;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.time.Instant;
import java.util.List;

/**
 * P0-2 判据的共用夹具：造"某任务已经有若干落库产物"的现场。
 *
 * <h3>为什么单独抽一个夹具类</h3>
 * <p>四类用例（Merge / Service / Boundary / Export）都要这个现场，而现场的<b>形状</b>本身就是判据的一部分：
 * 三条路径、内容互不相同、{@code created_at} 明确、{@code change_hint} 不同。让每个类各写一遍，
 * 第一个人的 {@code CONTENT_B} 与第二个人的不一样时，{@code sha256} 断言看起来还在，实际比的已经不是同一件事。</p>
 *
 * <h3>为什么 {@code sha256Hex} 在这里自己实现</h3>
 * <p>判据要求"用<b>独立计算</b>的 SHA-256 比，不复用被测类"。复用 {@link GeneratedFileStore#sha256(String)}
 * 等于让被测实现自己证明自己：它算错了，两边一起错，断言照样绿。所以这里另写一份。</p>
 *
 * <h3>注意：本类刻意放在 {@code com.bank.aird.service.codegen} 包内</h3>
 * <p>{@link PlatformGenCoordinator.GenArtifact} 是<b>包私有</b> record（它就不该是公共契约），
 * 放在 {@code support} 包里会连编译都过不去。跨包的两类（{@code ai} 下的两个）因此不用本夹具，
 * 改为直接构造 {@code CodeGenFile} 实体落库——那两类的判据本来也不关心"生成链路怎么写的"。</p>
 */
final class FileRetryFixtures {

    /** 一个"任务 + 需求 + 产物"的现场。 */
    record Seeded(Long taskId, Long requirementId, Long repoId) {
    }

    private final IdGenerator idGenerator;
    private final RequirementRepository requirementRepository;
    private final UserStoryRepository userStoryRepository;
    private final CodeGenTaskRepository codeGenTaskRepository;
    private final GeneratedFileStore fileStore;

    FileRetryFixtures(IdGenerator idGenerator,
                      RequirementRepository requirementRepository,
                      UserStoryRepository userStoryRepository,
                      CodeGenTaskRepository codeGenTaskRepository,
                      GeneratedFileStore fileStore) {
        this.idGenerator = idGenerator;
        this.requirementRepository = requirementRepository;
        this.userStoryRepository = userStoryRepository;
        this.codeGenTaskRepository = codeGenTaskRepository;
        this.fileStore = fileStore;
    }

    /** 造一个需求（{@code planId} 留空：文件名级重做不需要计划）。 */
    Requirement requirement(String tag) {
        Requirement r = new Requirement();
        r.setId(idGenerator.nextId());
        r.setCode("REQ-FILERETRY-" + tag + "-" + r.getId());
        r.setTitle("按文件重做需求 " + tag);
        r.setStatus(RequirementStatus.FEATURE_STORY_CONFIRMED);
        r.setCreatedAt(Instant.now());
        r.setUpdatedAt(Instant.now());
        return requirementRepository.save(r);
    }

    /** 给需求挂一条故事（{@code retryFiles} 取它进 prompt 上下文，不参与任何判定）。 */
    UserStory story(Requirement requirement, String title) {
        UserStory s = new UserStory();
        s.setId(idGenerator.nextId());
        s.setCode("STORY-" + requirement.getId() + "-"
                + (userStoryRepository.findByRequirementId(requirement.getId()).size() + 1));
        s.setRequirementId(requirement.getId());
        s.setTitle(title);
        s.setDescription(title + "的描述");
        s.setStoryPoint(3);
        s.setStoryPointSource("AI_ESTIMATED");
        s.setPriority(3);
        s.setSource(SourceEnum.AI_GENERATED);
        s.setVersion(1);
        s.setActive(true);
        s.setCreatedAt(Instant.now());
        s.setUpdatedAt(Instant.now());
        return userStoryRepository.save(s);
    }

    /** 造一个任务 + 一批产物（{@code files} 为空 → 只造任务行，产物表空着）。 */
    Seeded task(String tag, CodeGenStatus status, List<PlatformGenCoordinator.GenArtifact> files) {
        return task(null, tag, status, 0, files);
    }

    Seeded task(String tag, CodeGenStatus status, int fileRetryRound,
                List<PlatformGenCoordinator.GenArtifact> files) {
        return task(null, tag, status, fileRetryRound, files);
    }

    Seeded task(Long repoId, String tag, CodeGenStatus status, int fileRetryRound,
                List<PlatformGenCoordinator.GenArtifact> files) {
        Requirement requirement = requirement(tag);
        story(requirement, "按文件重做的故事");

        CodeGenTask task = new CodeGenTask();
        task.setId(idGenerator.nextId());
        task.setRequirementId(requirement.getId());
        task.setMode(CodeGenMode.PLATFORM);
        task.setStatus(status);
        task.setRepoId(repoId);
        task.setBranchName("feature/file-retry-" + tag);
        task.setGitlabVerified(false);
        task.setRetryRound(0);
        task.setFileRetryRound(fileRetryRound);
        task.setCreatedAt(Instant.now());
        task.setUpdatedAt(Instant.now());
        codeGenTaskRepository.save(task);

        if (files != null && !files.isEmpty()) {
            fileStore.saveForTask(task.getId(), files);
        }
        return new Seeded(task.getId(), requirement.getId(), repoId);
    }

    /** 造一条产物（{@code changeType} 用生成链路的原词：CREATE / MODIFY / DELETE）。 */
    static PlatformGenCoordinator.GenArtifact artifact(String path, String content, String changeType) {
        return new PlatformGenCoordinator.GenArtifact(path, classNameOf(path), content, false, changeType);
    }

    private static String classNameOf(String path) {
        int slash = path.lastIndexOf('/');
        String name = slash >= 0 ? path.substring(slash + 1) : path;
        int dot = name.lastIndexOf('.');
        return dot > 0 ? name.substring(0, dot) : name;
    }

    /**
     * <b>独立实现</b>的 SHA-256（小写十六进制）。
     *
     * <p>不复用 {@link GeneratedFileStore#sha256(String)}：那条判据的价值全在"两边各算一次再比"，
     * 复用之后"sha256 没跟着 content 更新"这个最常见的缺陷会两边一起错、断言照样绿。</p>
     */
    static String sha256Hex(String text) {
        try {
            MessageDigest md = MessageDigest.getInstance("SHA-256");
            byte[] digest = md.digest(text.getBytes(StandardCharsets.UTF_8));
            StringBuilder sb = new StringBuilder(digest.length * 2);
            for (byte b : digest) {
                sb.append(String.format("%02x", b));
            }
            return sb.toString();
        } catch (Exception e) {
            throw new IllegalStateException(e);
        }
    }
}
