import { useEffect, useState } from 'react';
import { aiApi } from '../api/ai';
import type { AiExecutionVO } from '../api/ai';
import { resolveHumanConfirm, toParseLevel } from '../utils/specPreReview';

/**
 * 某需求某阶段最近一次 AI 留痕的「需人工确认」标记（解析链 L4/L5）。
 *
 * <p><b>为什么单独查</b>：产物 VO（评审 / 需规 / 测试报告）里没有 `needsHumanConfirm`，
 * 该标记只落在 `skill_execution_log`（经 `/ai/executions` 暴露）。硬塞进产物 VO 需要后端改契约，
 * 而这里读的是已有接口，零后端改动。</p>
 *
 * <p><b>取哪一条</b>：一个流程阶段可能映射多个 `SkillStageEnum`（如 ⑤ = CODE_GENERATE + CODE_REVIEW），
 * 逐个查后取 `id` 最大（最近）的一条。同一条留痕一旦有了明确结论就以它为准——
 * 与后端 `AiRunQueryService.needsHumanConfirm` 的倒序判定口径一致。</p>
 *
 * <p><b>失败即静默</b>：接口不可用时不显示标记（后端在确认动作处仍会 409 兜底），
 * 不能让"查不到"变成"页面报错"。</p>
 */
export interface HumanConfirmFlag {
  /** `true` 需人工确认；`false` 明确不需要；`null` 未知（未查到 / 接口不可用）。 */
  needsHumanConfirm: boolean | null;
  /** 解析级别 L1~L5（有值时才可用于文案）。 */
  parseLevel: number | null;
  /** 最近一条留痕本身（排障用，可空）。 */
  execution: AiExecutionVO | null;
}

/**
 * 查询某阶段最近一次留痕的需人工确认标记。
 *
 * @param requirementId 需求 id
 * @param stages       该流程阶段对应的 `SkillStageEnum` 名列表；空数组 = 不查询
 * @param refreshKey   变化时重查（生成完成后传 `dataEpoch` 之类）
 */
export function useHumanConfirmFlag(
  requirementId: number,
  stages: string[],
  refreshKey?: number | string,
): HumanConfirmFlag {
  const [state, setState] = useState<HumanConfirmFlag>({
    needsHumanConfirm: null,
    parseLevel: null,
    execution: null,
  });

  // stages 是数组，作为依赖会每次渲染都变；用 join 做稳定键
  const stageKey = stages.join(',');
  // 注：refreshKey 参与依赖（生成完成后重查），不直接读取，故用 void 显式表明意图
  void refreshKey;

  useEffect(() => {
    if (!requirementId || !stageKey) {
      setState({ needsHumanConfirm: null, parseLevel: null, execution: null });
      return undefined;
    }
    let alive = true;
    (async () => {
      try {
        const results = await Promise.all(stageKey.split(',').map((s) =>
          aiApi.executions({ requirementId, stage: s, page: 1, size: 1 })
            .then((resp) => resp.data?.data?.records?.[0] as AiExecutionVO | undefined)
            .catch(() => undefined)));
        if (!alive) {
          return;
        }
        const latest = results
          .filter((r): r is AiExecutionVO => !!r)
          .sort((a, b) => Number(b.id) - Number(a.id))[0];
        setState({
          // 不许写 `Boolean(latest.needsHumanConfirm)`：`Boolean(null)` 是 `false`，
          // 「不知道」到界面就变成「不需要」了。`resolveHumanConfirm` 按状态位归一成三态。
          needsHumanConfirm: resolveHumanConfirm(latest),
          // 必须走 `toParseLevel`（唯一出口）并带上 `parseLevelState`。
          // 原先写的是 `latest?.parseLevel ?? null`——那等于绕开这个出口自己判一遍：
          // 后端明确说 UNKNOWN 时，取值 3 仍会原样透出，界面上就是「L3」。
          parseLevel: toParseLevel(latest?.parseLevel, latest?.parseLevelState),
          execution: latest || null,
        });
      } catch {
        if (alive) {
          setState({ needsHumanConfirm: null, parseLevel: null, execution: null });
        }
      }
    })();
    return () => { alive = false; };
  }, [requirementId, stageKey, refreshKey]);

  return state;
}

/** 各流程阶段对应的 `SkillStageEnum`（与后端 `SkillStageEnum` 对齐）。 */
export const SKILL_STAGES_OF_FLOW: Record<string, string[]> = {
  REQUIREMENT_REVIEW: ['REQUIREMENT_REVIEW'],
  SPEC_GENERATE: ['SPEC_GENERATE'],
  SPEC_REVIEW: ['SPEC_REVIEW'],
  FEATURE_STORY: ['FEATURE_STORY_GENERATE'],
  CODE_GEN_REVIEW: ['CODE_GENERATE', 'CODE_REVIEW'],
  UNIT_TEST_VERIFY: ['UNIT_TEST_GENERATE', 'UNIT_TEST_VERIFY'],
  API_CASE_TEST: ['API_CASE_GENERATE', 'API_TEST'],
  TEST_REPORT: ['TEST_REPORT'],
};
