// 에디터가 예전에 저장하던 최상위 relay-hubs/·lockers/의 파일이 플랫폼이 읽는 YAML/ 쪽과 다르면 알린다.
import { useState } from 'preact/hooks';
import { state, edit, notify } from './store.js';
import { unreadRelayFiles } from './rules.js';

const KEY = 'mission-editor.oldRelay'; // 더 묻지 않을 옛 파일: { 경로: 그때의 내용 }
const load = () => {
  try {
    return JSON.parse(localStorage.getItem(KEY) || '{}');
  } catch {
    return {};
  }
};
function settle(f) {
  try {
    localStorage.setItem(KEY, JSON.stringify({ ...load(), [f.path]: f.text }));
  } catch {}
}
const LIST = { RelayHubSet: 'hubs', LockerSet: 'lockers', InfraSet: 'units' };
const same = (a, b) => JSON.stringify(a) === JSON.stringify(b);

export function OldRelayFiles() {
  const [, redraw] = useState(0);
  const known = load();
  const rows = [];
  for (const [old, used] of unreadRelayFiles(state.files)) {
    if (known[old.path] === old.text) continue;
    const key = LIST[old.doc.kind];
    // 내용이 같을 때 본 옛 파일은 나중에 YAML/ 쪽을 고쳐 달라져도 묻지 않는다
    if (same(old.doc[key], used.doc[key])) settle(old);
    else rows.push({ old, used, key });
  }
  const done = (f) => (settle(f), redraw((n) => n + 1));
  return rows.map(({ old, used, key }) => {
    const items = old.doc[key] || [];
    const diff = items.filter((x) => !same(x, (used.doc[key] || []).find((y) => y.id === x.id)));
    return (
      <div class="merge-box">
        <span>
          <span class="mono">{old.path}</span>의 내용이 플랫폼이 읽는 <span class="mono">{used.path}</span>과 다릅니다{diff.length > 0 && ` (${diff.map((x) => x.name || x.id).join(', ')})`}. 예전에 이 에디터에서 고친 내용일 수 있습니다.
        </span>
        <button
          class="small accent"
          onClick={() => {
            edit((d) => (d[key] = structuredClone(items)), used.path);
            done(old);
            notify(`${old.path}의 내용을 가져왔습니다. ‘저장’을 눌러야 ${used.path}에 반영됩니다.`, 'ok');
          }}
        >
          그 내용 가져오기
        </button>
        <button class="small" onClick={() => done(old)}>
          지금 내용 그대로 쓰기
        </button>
      </div>
    );
  });
}
