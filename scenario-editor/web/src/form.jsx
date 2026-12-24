// 작은 입력 부품들
import { useState, useEffect } from 'preact/hooks';

export function Field({ label, hint, children, wide, issues }) {
  return (
    <label class={`field${wide ? ' wide' : ''}${issues && issues.length ? ' bad' : ''}`}>
      <span class="lbl">{label}</span>
      {children}
      {hint && <span class="hint">{hint}</span>}
      {issues && issues.map((i) => <span class="err">{i.msg}</span>)}
    </label>
  );
}

// 입력 중에는 로컬 값으로 두고, 칸을 벗어나거나 Enter를 누르면 반영한다 (한글 조합 중 끊김 방지)
// onChange가 false를 돌려주면 받지 않은 값이므로 원래 값으로 되돌린다
export function Text({ value, onChange, placeholder, pattern, mono }) {
  const [v, setV] = useState(value ?? '');
  useEffect(() => setV(value ?? ''), [value]);
  const commit = () => v !== (value ?? '') && onChange(v) === false && setV(value ?? '');
  return (
    <input
      class={mono ? 'mono' : ''}
      value={v}
      placeholder={placeholder}
      pattern={pattern}
      onInput={(e) => setV(e.currentTarget.value)}
      onBlur={commit}
      onKeyDown={(e) => e.key === 'Enter' && commit()}
    />
  );
}

export function Num({ value, onChange, min, max, step, integer, placeholder, allowEmpty }) {
  const [v, setV] = useState(value ?? '');
  useEffect(() => setV(value ?? ''), [value]);
  const commit = () => {
    if (v === '' || v === null) {
      if (allowEmpty && value !== undefined) onChange(undefined);
      else setV(value ?? '');
      return;
    }
    let n = Number(v);
    if (Number.isNaN(n)) return setV(value ?? '');
    if (integer) n = Math.round(n);
    if (n !== value) onChange(n);
  };
  return (
    <input
      type="number"
      value={v}
      min={min}
      max={max}
      step={step || (integer ? 1 : 'any')}
      placeholder={placeholder}
      onInput={(e) => setV(e.currentTarget.value)}
      onBlur={commit}
      onKeyDown={(e) => e.key === 'Enter' && commit()}
    />
  );
}

export function Select({ value, onChange, options, placeholder }) {
  // options: [[값, 표시]] 또는 [값]
  const opts = options.map((o) => (Array.isArray(o) ? o : [o, o]));
  const known = opts.some(([v]) => v === value);
  return (
    <select value={value ?? ''} onChange={(e) => onChange(e.currentTarget.value)}>
      {(placeholder || !known) && <option value="">{!known && value ? `${value} (없음)` : placeholder || '선택'}</option>}
      {opts.map(([v, l]) => (
        <option value={v}>{l}</option>
      ))}
    </select>
  );
}

// 여러 개 고르기 (요일, 크기, 능력 등). options: [[값, 표시]]
export function Chips({ value = [], onChange, options, disabled }) {
  const opts = options.map((o) => (Array.isArray(o) ? o : [o, o]));
  const extra = value.filter((v) => !opts.some(([o]) => o === v)).map((v) => [v, v]);
  return (
    <div class="chips">
      {[...opts, ...extra].map(([v, l]) => {
        const on = value.includes(v);
        return (
          <button
            type="button"
            class={`chip${on ? ' on' : ''}`}
            disabled={disabled}
            onClick={() => onChange(on ? value.filter((x) => x !== v) : [...value, v].sort((a, b) => opts.findIndex(([o]) => o === a) - opts.findIndex(([o]) => o === b)))}
          >
            {l}
          </button>
        );
      })}
    </div>
  );
}

export function Time({ value, onChange }) {
  return <input type="time" value={value || ''} step="300" onChange={(e) => e.currentTarget.value && onChange(e.currentTarget.value)} />;
}

// 경로 앞부분이 같은 검증 결과
export function issuesAt(issues, ...path) {
  return (issues || []).filter((i) => path.every((p, k) => i.path[k] === p));
}

export function setOrDelete(obj, key, v) {
  if (v === undefined || v === '' || (Array.isArray(v) && !v.length)) delete obj[key];
  else obj[key] = v;
}

// 누르면 켜지고 꺼지는 카드 (차량 할당의 차량 카드와 같은 모양). radio면 하나만 고르는 목록의 둥근 표시
export function PickCard({ on, warned, onClick, title, tag, radio, children }) {
  return (
    <button type="button" class={`vehicle${on ? ' on' : ''}${warned ? ' warned' : ''}${radio ? ' radio' : ''}`} aria-pressed={on} onClick={onClick}>
      <span class="check" aria-hidden="true">
        {on ? '✓' : ''}
      </span>
      <span class="v-main">
        <b>
          {title}
          {tag && <span class="v-tag">{tag}</span>}
        </b>
        {children}
      </span>
    </button>
  );
}
