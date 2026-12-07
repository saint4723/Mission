// 태스크가 어느 종류의 에이전트로 수행되는지 (같은 에이전트 연결을 따라가 navigate.* 능력으로 판단)
export function agentKind(task, tasks) {
  const seen = new Set();
  let t = task;
  while (t && !seen.has(t.id)) {
    seen.add(t.id);
    const req = t.requires || [];
    if (req.includes('navigate.road')) return 'pbv';
    if (req.includes('navigate.sidewalk')) return 'robot';
    t = tasks.find((x) => x.id === t.assign?.sameAgentAs);
  }
  return 'other';
}
export const AGENT_LABEL = { pbv: 'PBV(도로)', robot: '배송로봇(보도)', other: '기타' };
