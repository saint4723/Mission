// 서술로 만들기 (PBV 노선형만). 로컬 서버가 Claude API로 노선과 운행 계획 초안을 만든다.
import { useState } from 'preact/hooks';
import { server } from './backend.js';
import { state, addDoc, notify, frameFor } from './store.js';
import { parseYaml } from './yamlio.js';

const EXAMPLE = '세종시청에서 출발해 세종호수공원, 정부세종청사 남측을 거쳐 국립세종도서관까지 가는 왕복 노선. 평일 오전 7시부터 15분 간격으로 12회 운행하고 PBV 3대를 투입. 차고지는 세종시청 주차장.';

export function GenerateDialog({ onClose }) {
  const [text, setText] = useState('');
  const [mapId, setMapId] = useState('demo-map');
  const [busy, setBusy] = useState(false);
  const [result, setResult] = useState(null);
  const [error, setError] = useState(null);

  const run = async () => {
    setBusy(true);
    setError(null);
    try {
      const o = frameFor(mapId).origin;
      const r = await server.generate({ description: text, mapId, originLat: o.lat, originLon: o.lon });
      const paths = [];
      for (const f of r.files || []) {
        const p = parseYaml(f.text);
        if (p.doc) paths.push(addDoc(p.doc, p.header));
      }
      setResult({ ...r, paths });
      notify(`초안 ${paths.length}개를 만들었습니다. 확인한 뒤 저장하세요.`, 'ok');
    } catch (e) {
      setError(e.message);
    } finally {
      setBusy(false);
    }
  };

  return (
    <div class="modal-bg" onClick={(e) => e.target === e.currentTarget && !busy && onClose()}>
      <div class="modal">
        <h3>서술로 만들기 · PBV 노선형</h3>
        <p class="muted">
          노선(정류장 순서)과 운행 계획(회차, 차량 수, 간격, 차고지)을 글로 적으면 초안을 만듭니다. 좌표는 추정값이니 지도에서 확인하고 옮기세요. DRT·배송로봇은 서비스 설정 화면에서 직접 정합니다.
        </p>
        <textarea rows={7} value={text} placeholder={EXAMPLE} onInput={(e) => setText(e.currentTarget.value)} disabled={busy} />
        <div class="row">
          <label>
            지도 id <input class="mono" value={mapId} onInput={(e) => setMapId(e.currentTarget.value)} disabled={busy} />
          </label>
          <span class="muted">원점 {frameFor(mapId).origin.lat.toFixed(4)}, {frameFor(mapId).origin.lon.toFixed(4)} · 모델 {state.backend?.model || 'Claude'}</span>
        </div>
        {error && <div class="err">{error}</div>}
        {result && (
          <div class="gen-result">
            <b>{result.summary}</b>
            {result.assumptions?.length > 0 && (
              <>
                <div>직접 정한 값·추정한 좌표:</div>
                <ul>
                  {result.assumptions.map((a) => (
                    <li>{a}</li>
                  ))}
                </ul>
              </>
            )}
            <div class="muted">만든 파일: {result.paths.join(', ')}</div>
          </div>
        )}
        <div class="row end">
          <button onClick={() => !text && setText(EXAMPLE)} disabled={busy || !!text}>
            예시 넣기
          </button>
          <span class="grow" />
          <button onClick={onClose} disabled={busy}>
            닫기
          </button>
          <button class="accent" onClick={run} disabled={busy || !text.trim()}>
            {busy ? '만드는 중… (1분 정도)' : '만들기'}
          </button>
        </div>
      </div>
    </div>
  );
}
