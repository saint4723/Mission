import { render } from 'preact';
import { App } from './app.jsx';
import { ws, setSchemas, addFile, emit } from './store.js';
import './style.css';

// 빌드할 때 저장소의 스키마와 예시 파일을 함께 넣는다. 저장소 폴더를 열면 폴더의 파일로 바뀐다.
const schemaMods = import.meta.glob('../../../spec/schema/*.schema.json', { eager: true, import: 'default' });
const yamlMods = import.meta.glob(['../../../templates/*.yaml', '../../../examples/*.yaml', '../../../YAML/routes/*.yaml', '../../../routes/*.yaml', '../../../relay-hubs/*.yaml', '../../../lockers/*.yaml'], { eager: true, query: '?raw', import: 'default' });

const schemas = Object.fromEntries(Object.entries(schemaMods).map(([p, s]) => [p.split('/').pop(), s]));
setSchemas(schemas, '내장');
for (const [p, text] of Object.entries(yamlMods).sort(([a], [b]) => a.localeCompare(b))) {
  addFile(p.replace('../../../', ''), text, 'bundled', null, false);
}
ws.activeId = ws.files.find((f) => f.path.startsWith('templates/'))?.id ?? null;
emit();

render(<App />, document.getElementById('app'));
