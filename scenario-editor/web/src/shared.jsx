// 다른 파일과 겹치는 id를 나란히 보여 주고 어느 쪽을 남길지 고르게 한다. 고른 것도 저장하기 전에는 파일에 쓰지 않는다.
import { state, edit, setActive, notify } from './store.js';
import { SHARED } from './rules.js';
import { titleOf } from './kinds.js';
import { oddText } from './odd.jsx';

const nameOf = (f) => titleOf(f.doc, f.path);

function describe(key, x) {
  if (key !== 'agents') return x.name || '';
  return [x.name, x.type === 'pbv' ? `정원 ${x.passengerCapacity ?? '?'}명` : x.cargo && `${x.cargo.maxWeightKg}kg`, x.home, oddText(x.odd)].filter(Boolean).join(' · ');
}

// 이미 쓰는 번호를 피해 끝 번호를 올린다: PBV-01 → PBV-04, depot-city-hall → depot-city-hall-2
function freshId(key, id, taken) {
  const [, head, num] = /^(.*?-)(\d+)$/.exec(id) || [null, `${id}-`, '1'];
  let n = Number(num) + 1;
  const make = () => head + String(n).padStart(num.length, '0');
  while (taken.has(make())) n++;
  return make();
}

function drop(path, key, ids) {
  setActive(path); // Ctrl+Z로 되돌릴 수 있게
  edit((d) => (d[key] = d[key].filter((x) => !ids.includes(x.id))), path);
  notify(`${path}에서 ${ids.join(', ')}을(를) 뺐습니다. ‘저장’을 눌러야 파일에 반영됩니다.`, 'ok');
}

function renumber(path, key, ids) {
  const taken = new Set(state.files.flatMap((f) => (SHARED[f.doc?.kind] || []).flatMap(([k]) => (k === key ? (f.doc[k] || []).map((x) => x.id) : []))));
  const map = new Map();
  for (const id of ids) {
    const next = freshId(key, id, taken);
    taken.add(next);
    map.set(id, next);
  }
  setActive(path);
  edit((d) => {
    for (const x of d[key]) if (map.has(x.id)) x.id = map.get(x.id);
    if (key === 'sites') for (const a of d.agents || []) if (map.has(a.home)) a.home = map.get(a.home);
  }, path);
  notify(`${[...map].map(([a, b]) => `${a} → ${b}`).join(', ')}로 바꿨습니다. ‘저장’을 눌러야 파일에 반영됩니다.`, 'ok');
}

export function SharedIds({ file, onOpen }) {
  const groups = new Map();
  for (const { shared: s } of file.issues) {
    if (!s) continue;
    const k = `${s.key}|${s.other}`;
    if (!groups.has(k)) groups.set(k, { key: s.key, other: state.files.find((f) => f.path === s.other), ids: [] });
    const g = groups.get(k);
    if (!g.ids.includes(s.id)) g.ids.push(s.id);
  }
  return [...groups.values()].map(({ key, other, ids }) => {
    const word = SHARED[file.doc.kind].find(([k]) => k === key)[1];
    const at = (f, id) => (f.doc[key] || []).find((x) => x.id === id);
    // 중계거점과 보관함 파일은 비울 수 없다
    const canDrop = (f) => ['agents', 'sites', 'zones'].includes(key) || f.doc[key].some((x) => !ids.includes(x.id));
    return (
      <div class="err-box shared">
        <b>
          {word} id {ids.join(', ')}이(가) 파일 두 개에 모두 있습니다. 한쪽만 남기거나 번호를 바꿔야 플랫폼이 읽을 수 있습니다.
        </b>
        <table class="tbl">
          <thead>
            <tr>
              <th>id</th>
              <th>
                지금 파일: {nameOf(file)} <span class="mono">{file.path}</span>
              </th>
              <th>
                다른 파일: {nameOf(other)} <span class="mono">{other.path}</span>
              </th>
            </tr>
          </thead>
          <tbody>
            {ids.map((id) => (
              <tr>
                <td class="mono">{id}</td>
                <td>{describe(key, at(file, id))}</td>
                <td>{describe(key, at(other, id))}</td>
              </tr>
            ))}
          </tbody>
        </table>
        <div class="btn-row">
          {canDrop(other) && <button onClick={() => drop(other.path, key, ids)}>지금 파일의 것만 남기기</button>}
          {canDrop(file) && <button onClick={() => drop(file.path, key, ids)}>다른 파일의 것만 남기기</button>}
          <button onClick={() => renumber(file.path, key, ids)} title="배정표는 원래 번호를 그대로 가리킵니다">
            둘 다 남기고 지금 파일의 번호 바꾸기
          </button>
          {onOpen && <button onClick={() => onOpen(other.path)}>다른 파일 열기</button>}
        </div>
      </div>
    );
  });
}
