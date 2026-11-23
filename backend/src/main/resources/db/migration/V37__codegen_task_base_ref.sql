-- 回查的基线语义：记下「这条分支是从哪儿切出来的」
--
-- 病：回查的 passed 原来是 branchExists && commitExists && **该 commit 的 diff 文件数 > 0**，
-- 而失败文案写的是「与基线无文件差异」。两者不是一件事：
--   · commit 的 diff = 这一个提交改了什么；
--   · 相对基线 = 这条分支相对 main（或它切出来的那个点）有没有交付内容。
-- 后果是**在默认分支上随便一个提交也能通过回查**——昨晚那条「绿色回查」就是直接跑在 main 上的，
-- 它证明的是「这个 commit 改了 6 个文件」，不是「这条分支有交付」。
--
-- base_ref：任务创建时仓库的默认分支名（如 main），仅用于文案与排障，判定用下面的 sha。
-- base_sha：创建任务时 base_ref 的 HEAD。回查改成 compare(base_sha, head) 的文件数。
--
-- 两列都可空，且**取不到时允许为空**：
--   取基线要向 GitLab/GitHub 发一次请求，它失败不该让「创建代码生成任务」整个失败
--   （那是把一个网络抖动升级成业务阻断）。空值的含义是「本任务未记录基线」，
--   回查时退化到「按该提交的变更文件数判定」，并且**必须在 reason 里写明这一点**——
--   退化不是等价，不能让它读起来像「相对基线比较过」。
--   空值也有历史含义：V37 之前的任务确实没有基线可查，回填一个当前 HEAD 等于编造当时的事实。
--
-- 为什么不用 clob/text：分支名与 sha 都是有界的（sha 固定 40/64 位，分支名 Git 侧 128 足够），
-- 与既有 branch_name varchar(128)/commit_sha varchar(64) 同宽。

ALTER TABLE code_gen_task ADD COLUMN base_ref VARCHAR(128);
ALTER TABLE code_gen_task ADD COLUMN base_sha VARCHAR(64);
