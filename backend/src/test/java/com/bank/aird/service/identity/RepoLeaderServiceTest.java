package com.bank.aird.service.identity;

import com.bank.aird.common.IdGenerator;
import com.bank.aird.entity.Repo;
import com.bank.aird.entity.RepoLeader;
import com.bank.aird.entity.User;
import com.bank.aird.enums.LeaderSource;
import com.bank.aird.enums.RepoType;
import com.bank.aird.repository.RepoLeaderRepository;
import com.bank.aird.repository.RepoRepository;
import com.bank.aird.repository.UserRepository;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.transaction.annotation.Transactional;

import java.math.BigDecimal;
import java.time.Instant;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * RepoLeaderService：3 级取值优先级（STORY &gt; REPO &gt; REQ）+ 人工指定覆盖 + 移除回退 + Repo.ownerId 默认。
 */
@SpringBootTest
@Transactional
class RepoLeaderServiceTest {

    @Autowired
    private RepoLeaderService repoLeaderService;
    @Autowired
    private RepoLeaderRepository repoLeaderRepository;
    @Autowired
    private RepoRepository repoRepository;
    @Autowired
    private UserRepository userRepository;
    @Autowired
    private IdGenerator idGenerator;

    private Repo repo(Long ownerId) {
        Repo r = new Repo();
        r.setId(idGenerator.nextId());
        r.setName("仓库" + idGenerator.nextId());
        r.setRepoKey("rk-" + idGenerator.nextId());
        r.setGitlabUrl("http://gitlab.intra/x.git");
        r.setResponsibility("职责");
        r.setType(RepoType.BACKEND);
        r.setOwnerId(ownerId);
        r.setCreatedAt(Instant.now());
        r.setUpdatedAt(Instant.now());
        return repoRepository.save(r);
    }

    private User user(String name) {
        User u = new User();
        u.setId(idGenerator.nextId());
        u.setUsername("u-" + idGenerator.nextId());
        u.setPasswordHash("x");
        u.setName(name);
        u.setRole("DEVELOPER");
        u.setActive(true);
        u.setCreatedAt(Instant.now());
        u.setUpdatedAt(Instant.now());
        return userRepository.save(u);
    }

    private RepoLeader leader(Long repoId, Long leaderId, LeaderSource source, boolean manual,
                              BigDecimal matchScore) {
        RepoLeader l = new RepoLeader();
        l.setId(idGenerator.nextId());
        l.setRepoId(repoId);
        l.setLeaderId(leaderId);
        l.setSource(source);
        l.setManualOverride(manual);
        l.setMatchScore(matchScore);
        l.setCreatedAt(Instant.now());
        l.setUpdatedAt(Instant.now());
        return repoLeaderRepository.save(l);
    }

    @Test
    void threeLevelPriorityStoryWins() {
        Repo repo = repo(null);
        User reqLeader = user("需求级");
        User repoLeader = user("仓库级");
        User storyLeader = user("故事级");
        leader(repo.getId(), reqLeader.getId(), LeaderSource.REQ, false, null);
        leader(repo.getId(), repoLeader.getId(), LeaderSource.REPO, false, null);
        leader(repo.getId(), storyLeader.getId(), LeaderSource.STORY, false, new BigDecimal("0.9"));

        RepoLeaderService.LeaderResolution r = repoLeaderService.resolve(repo.getId(), null);
        assertEquals(storyLeader.getId(), r.leaderId(), "STORY 优先于 REPO/REQ");
        assertEquals(LeaderSource.STORY, r.source());
    }

    @Test
    void repoLevelWinsOverReqWhenNoStory() {
        Repo repo = repo(null);
        User reqLeader = user("需求级");
        User repoLeader = user("仓库级");
        leader(repo.getId(), reqLeader.getId(), LeaderSource.REQ, false, null);
        leader(repo.getId(), repoLeader.getId(), LeaderSource.REPO, false, null);

        RepoLeaderService.LeaderResolution r = repoLeaderService.resolve(repo.getId(), null);
        assertEquals(repoLeader.getId(), r.leaderId(), "无 STORY 时 REPO 优先于 REQ");
        assertEquals(LeaderSource.REPO, r.source());
    }

    @Test
    void reqLevelAsFallback() {
        Repo repo = repo(null);
        User reqLeader = user("需求级");
        leader(repo.getId(), reqLeader.getId(), LeaderSource.REQ, false, null);

        RepoLeaderService.LeaderResolution r = repoLeaderService.resolve(repo.getId(), null);
        assertEquals(reqLeader.getId(), r.leaderId(), "仅 REQ 时兜底命中");
        assertEquals(LeaderSource.REQ, r.source());
    }

    @Test
    void storyPicksHighestMatchScore() {
        Repo repo = repo(null);
        User low = user("低分故事");
        User high = user("高分故事");
        leader(repo.getId(), low.getId(), LeaderSource.STORY, false, new BigDecimal("0.5"));
        leader(repo.getId(), high.getId(), LeaderSource.STORY, false, new BigDecimal("0.95"));

        RepoLeaderService.LeaderResolution r = repoLeaderService.resolve(repo.getId(), null);
        assertEquals(high.getId(), r.leaderId(), "多故事命中取 matchScore 最高者");
    }

    @Test
    void manualOverrideCoversAutoResolution() {
        Repo repo = repo(null);
        User storyLeader = user("故事级");
        User manual = user("人工指定");
        leader(repo.getId(), storyLeader.getId(), LeaderSource.STORY, false, new BigDecimal("0.99"));
        RepoLeader manualRow = leader(repo.getId(), manual.getId(), LeaderSource.REPO, true, null);

        RepoLeaderService.LeaderResolution r = repoLeaderService.resolve(repo.getId(), null);
        assertEquals(manual.getId(), r.leaderId(), "人工指定（manualOverride）直接覆盖自动解析");
        assertTrue(r.manualOverride());

        // 移除人工指定 → 回退到自动解析（STORY）
        repoLeaderService.remove(repo.getId(), manualRow.getId());
        RepoLeaderService.LeaderResolution after = repoLeaderService.resolve(repo.getId(), null);
        assertEquals(storyLeader.getId(), after.leaderId(), "移除人工指定后回退自动解析");
        assertFalse(after.manualOverride());
    }

    @Test
    void repoOwnerAsDefaultRepoLevel() {
        User owner = user("仓库负责人");
        Repo repo = repo(owner.getId());

        RepoLeaderService.LeaderResolution r = repoLeaderService.resolve(repo.getId(), null);
        assertEquals(owner.getId(), r.leaderId(), "无 RepoLeader 记录时默认取 Repo.ownerId（REPO 级）");
        assertEquals(LeaderSource.REPO, r.source());
        assertFalse(r.manualOverride());
    }

    @Test
    void noLeaderBlocks() {
        Repo repo = repo(null);
        assertThrows(IdentityUnresolvedException.class,
                () -> repoLeaderService.resolve(repo.getId(), null), "三级皆空 → 阻断");
    }

    @Test
    void assignThenResolve() {
        Repo repo = repo(null);
        User leaderUser = user("人工");
        RepoLeader row = repoLeaderService.assign(repo.getId(), leaderUser.getId(), null, null, 1L);
        assertTrue(row.getManualOverride());
        assertEquals(LeaderSource.REPO, row.getSource());
        RepoLeaderService.LeaderResolution r = repoLeaderService.resolve(repo.getId(), null);
        assertEquals(leaderUser.getId(), r.leaderId());
    }
}
