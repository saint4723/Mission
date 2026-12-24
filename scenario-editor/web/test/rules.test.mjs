// 브라우저 검증기(src/validate.js, src/rules.js)가 tools/validate.py와 같은 판정을 내는지 확인한다.
// 저장소 파일은 모두 통과, tests/invalid/는 모두 실패해야 하고, python이 있으면 파일마다 통과/실패를 비교한다.
import { readFileSync, readdirSync, existsSync } from 'node:fs';
import { join, dirname } from 'node:path';
import { fileURLToPath } from 'node:url';
import { spawnSync } from 'node:child_process';
import { parseYaml } from '../src/yamlio.js';
import { createValidator, buildContext } from '../src/validate.js';
import { sharedIds } from '../src/rules.js';
import { FOLDERS } from '../src/kinds.js';

const ROOT = join(dirname(fileURLToPath(import.meta.url)), '..', '..', '..');
const ls = (d) => (existsSync(join(ROOT, d)) ? readdirSync(join(ROOT, d)).filter((f) => /\.ya?ml$/.test(f)).sort().map((f) => `${d}/${f}`) : []);
const load = (p) => parseYaml(readFileSync(join(ROOT, p), 'utf8'));

const schemas = Object.fromEntries(
  readdirSync(join(ROOT, 'spec/schema')).filter((f) => f.endsWith('.schema.json')).map((f) => [f, JSON.parse(readFileSync(join(ROOT, 'spec/schema', f), 'utf8'))]),
);
const { validate } = createValidator(schemas);
const good = FOLDERS.flatMap(ls);
const ctx = buildContext(good.map((p) => ({ doc: load(p).doc })));
const bad = ls('tests/invalid');

let fail = 0;
const results = {};
for (const p of [...good, ...bad]) {
  const { doc, errors } = load(p);
  const errs = errors.length ? errors.map((msg) => ({ path: [], msg })) : validate(doc, ctx);
  results[p] = errs;
  const expectOk = !p.startsWith('tests/');
  const ok = expectOk ? errs.length === 0 : errs.length > 0;
  console.log(`${ok ? 'ok  ' : 'FAIL'} ${p}${expectOk ? '' : ' (실패해야 함)'}`);
  for (const e of errs) console.log(`       - ${e.path.join('.') || '(root)'}: ${e.msg}`);
  if (!ok) fail++;
}

const py = spawnSync('python3', ['-c', 'import yaml, jsonschema'], { cwd: ROOT });
if (py.status === 0) {
  for (const p of [...good, ...bad]) {
    const r = spawnSync('python3', ['tools/validate.py', p], { cwd: ROOT, encoding: 'utf8' });
    const pyOk = r.status === 0;
    const jsOk = results[p].length === 0;
    if (pyOk !== jsOk) {
      console.log(`FAIL ${p}: validate.py ${pyOk ? '통과' : '실패'}, 브라우저 ${jsOk ? '통과' : '실패'}`);
      fail++;
    }
  }
  console.log('validate.py와 파일별 판정 비교 완료');
} else console.log('python3·jsonschema가 없어 validate.py 비교는 건너뜀');

// 다른 파일과 겹치는 id: 두 파일 모두에 알리고, 문서 id까지 같은 파일(플랫폼이 읽지 않음)은 넘어간다
const fleet = (path, id, ...agents) => ({ path, doc: { kind: 'Fleet', metadata: { id }, sites: [], agents: agents.map((a) => ({ id: a })) } });
const dup = sharedIds([fleet('YAML/fleet/a.yaml', 'a', 'PBV-01', 'PBV-02'), fleet('YAML/fleet/b.yaml', 'b', 'DR-01', 'PBV-01'), fleet('fleet/a.yaml', 'a', 'PBV-02')]);
const got = JSON.stringify([...dup].map(([p, l]) => [p, l.map((x) => [x.path.join('.'), x.shared.other])]));
const want = JSON.stringify([['YAML/fleet/a.yaml', [['agents.0.id', 'YAML/fleet/b.yaml']]], ['YAML/fleet/b.yaml', [['agents.1.id', 'YAML/fleet/a.yaml']]]]);
console.log(`${got === want ? 'ok  ' : 'FAIL'} 파일끼리 겹치는 id`);
if (got !== want) (console.log(`       ${got}`), fail++);
if (sharedIds(good.map((p) => ({ path: p, doc: load(p).doc }))).size) (console.log('FAIL 저장소 파일끼리 id가 겹침'), fail++);

if (fail) {
  console.log(`${fail}건 실패`);
  process.exit(1);
}
