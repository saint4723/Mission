import { render } from 'preact';
import { App } from './app.jsx';
import { setSchemas, loadFiles, setBackend, notify, setActive } from './store.js';
import { detectServer, server } from './backend.js';
import { loadConn } from './github.js';
import { connectGitHub } from './ghconnect.jsx';
import './style.css';

// 빌드할 때 저장소의 스키마와 예시 파일을 함께 넣는다 (GitHub Pages에서 서버 없이 열기 위해)
const schemaMods = import.meta.glob('../../../spec/schema/*.schema.json', { eager: true, import: 'default' });
const yamlMods = import.meta.glob(
  ['../../../routes/*.yaml', '../../../examples/*.yaml', '../../../templates/*.yaml', '../../../odd/*.yaml', '../../../fleet/*.yaml', '../../../services/*.yaml', '../../../assignments/*.yaml', '../../../relay-hubs/*.yaml', '../../../lockers/*.yaml', '../../../infra/*.yaml', '../../../YAML/*/*.yaml'],
  { eager: true, query: '?raw', import: 'default' },
);
const rel = (p) => p.replace(/^(\.\.\/)+/, '');
const bundledSchemas = Object.fromEntries(Object.entries(schemaMods).map(([p, s]) => [p.split('/').pop(), s]));
const bundledFiles = Object.entries(yamlMods).map(([p, text]) => ({ path: rel(p), text }));

async function start() {
  render(<App />, document.getElementById('app'));
  const srv = await detectServer();
  if (srv) {
    try {
      setSchemas(await server.schemas());
      setBackend(srv);
      loadFiles(await server.list(), { replace: true });
      return;
    } catch (e) {
      notify(`로컬 서버에서 파일을 읽지 못해 예시 파일로 엽니다: ${e.message}`, 'error');
    }
  }
  setSchemas(bundledSchemas);
  setBackend({ type: 'bundled' });
  loadFiles(bundledFiles, { replace: true });
  // 이 브라우저에서 GitHub에 연결한 적이 있으면 저장소의 최신 파일로 연다
  const conn = loadConn();
  if (conn?.token) {
    try {
      await connectGitHub(conn);
      return;
    } catch (e) {
      notify(`GitHub에서 불러오지 못해 예시 파일로 엽니다: ${e.message}`, 'error');
    }
  }
  const first = bundledFiles.find((f) => /(^|\/)routes\//.test(f.path));
  if (first && location.hash !== '#blank') setActive(first.path);
}
start();
