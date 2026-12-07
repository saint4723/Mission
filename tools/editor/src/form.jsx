// 스키마 기반 편집 폼. 스키마를 읽어 입력 칸을 만들고, 고치면 YAML Document를 바로 고친다.
import { useState, useEffect, useRef } from 'preact/hooks';
import { stringify, parse } from 'yaml';
import { scalarUnion, defaultFor, pathKey } from './schema.js';
import { setAt, insertItem, moveItem, renameKey } from './yamlio.js';
import { PARSE_OPTS } from './yamlio.js';

// ---------- 공통 입력 ----------
export function TextInput({ value, onCommit, commitOnBlur, placeholder, list, multiline, className, rows, mono, title, disabled }) {
  const shown = value === undefined || value === null ? '' : String(value);
  const [text, setText] = useState(shown);
  const focused = useRef(false);
  useEffect(() => {
    if (!focused.current) setText(shown);
  }, [shown]);
  const commit = (t) => onCommit(t);
  const common = {
    value: text,
    placeholder,
    title,
    disabled,
    class: `inp ${mono ? 'mono' : ''} ${className || ''}`,
    onFocus: () => (focused.current = true),
    onBlur: (e) => {
      focused.current = false;
      if (commitOnBlur && e.currentTarget.value !== shown) commit(e.currentTarget.value);
      else setText(shown === e.currentTarget.value ? shown : e.currentTarget.value);
    },
    onInput: (e) => {
      setText(e.currentTarget.value);
      if (!commitOnBlur) commit(e.currentTarget.value);
    },
    onKeyDown: (e) => {
      if (e.key === 'Enter' && !multiline && commitOnBlur) e.currentTarget.blur();
      if (e.key === 'Escape' && commitOnBlur) {
        setText(shown);
        setTimeout(() => e.target.blur());
      }
    },
  };
  if (multiline) return <textarea {...common} rows={rows || Math.min(8, Math.max(2, text.split('\n').length))} />;
  return <input type="text" list={list} {...common} />;
}

export function Select({ value, options, onChange, allowEmpty, emptyLabel, className }) {
  const known = options.some((o) => (o.value ?? o) === value);
  return (
    <select class={`inp ${className || ''}`} value={value ?? ''} onChange={(e) => onChange(e.currentTarget.value === '' ? undefined : e.currentTarget.value)}>
      {(allowEmpty || value === undefined) && <option value="">{emptyLabel || '(선택)'}</option>}
      {!known && value !== undefined && value !== '' && <option value={value}>{String(value)} (목록에 없음)</option>}
      {options.map((o) => (
        <option value={o.value ?? o}>{o.label ?? o}</option>
      ))}
    </select>
  );
}

const NUM = /^-?\d+(\.\d+)?([eE][-+]?\d+)?$/;
export function coerce(text, kinds) {
  if (text === '') return '';
  if ((kinds.includes('integer') || kinds.includes('number')) && NUM.test(text.trim())) return Number(text.trim());
  if (kinds.includes('boolean') && (text === 'true' || text === 'false')) return text === 'true';
  return text;
}

export function Errors({ fx, path }) {
  const list = fx.errors.get(pathKey(path));
  if (!list) return null;
  return (
    <div class="ferr">
      {list.map((m) => (
        <div>⚠ {m}</div>
      ))}
    </div>
  );
}

export function Help({ text }) {
  if (!text) return null;
  return (
    <span class="help" title={text}>
      ?
    </span>
  );
}

function Row({ fx, path, label, required, desc, children, onRemove, wide }) {
  const bad = fx.errors.has(pathKey(path));
  return (
    <div class={`row ${bad ? 'bad' : ''} ${wide ? 'wide' : ''}`} data-path={pathKey(path)}>
      <label class="lbl">
        {label}
        {required && <span class="req">*</span>}
        <Help text={desc} />
      </label>
      <div class="ctl">
        {children}
        <Errors fx={fx} path={path} />
      </div>
      {onRemove ? (
        <button class="ib" title="이 항목 지우기" onClick={onRemove}>
          ✕
        </button>
      ) : (
        <span class="ib-space" />
      )}
    </div>
  );
}

// 경로 맞추기: 'tasks.*.after' 같은 패턴
export function match(path, pattern) {
  const p = pattern.split('.');
  if (p.length !== path.length) return false;
  return p.every((s, i) => s === '*' || s === String(path[i]));
}

// ---------- 값 하나 (스키마에 따라 위젯 선택) ----------
export function Field(props) {
  const { fx, path, value } = props;
  const { schema, base } = fx.resolve(props.schema || {}, props.base);
  const hint = fx.hint(path, schema, value);
  const p = { ...props, schema, base, hint };
  if (hint && hint.render) return hint.render(p);
  if (schema.properties && (schema.properties.mapId && schema.properties.x)) return <LocationField {...p} />;
  if (schema.type === 'object' || schema.properties || schema.additionalProperties) {
    if (schema.properties) return <ObjectField {...p} />;
    if (schema.additionalProperties && typeof schema.additionalProperties === 'object') return <MapField {...p} />;
    return <YamlField {...p} />;
  }
  if (schema.type === 'array') return <ArrayField {...p} />;
  return <ScalarField {...p} />;
}

export function ScalarField({ fx, path, value, schema, base, label, required, onRemove, hint, inline }) {
  const set = (v, group = true) => fx.edit((doc) => setAt(doc, path, v), group ? pathKey(path) : undefined);
  let ctl;
  const union = scalarUnion(schema, base, fx.resolve);
  const desc = schema.description;
  if ('const' in schema) {
    ctl = <span class="const">{String(schema.const)}</span>;
  } else if (schema.enum && !union) {
    ctl = <Select value={value} options={schema.enum.map(String)} onChange={(v) => set(schema.enum.find((x) => String(x) === v) ?? v, false)} allowEmpty={!required} emptyLabel={schema.default !== undefined ? `(기본값 ${schema.default})` : '(없음)'} />;
  } else if (schema.type === 'boolean') {
    ctl = (
      <label class="chk">
        <input type="checkbox" checked={value === true} onChange={(e) => set(e.currentTarget.checked, false)} /> {value === undefined && schema.default !== undefined ? `(기본값 ${schema.default})` : ''}
      </label>
    );
  } else {
    const kinds = union ? union.map((b) => b.type || (b.pattern ? 'string' : 'any')) : [schema.type || 'any'];
    const enumOpts = union ? union.flatMap((b) => b.enum || []) : [];
    const anyKinds = kinds.includes('any') ? ['integer', 'number', 'boolean', 'string'] : kinds;
    const exprOk = union ? union.some((b) => b.pattern && b.pattern.includes('\\$')) : schema.pattern?.includes('\\$');
    const list = hint?.list || (enumOpts.length ? fx.listFor('enum:' + path.join('.'), enumOpts) : exprOk || fx.exprContext(path) ? 'dl-expr' : undefined);
    const long = label === 'description' || (typeof value === 'string' && value.length > 70);
    ctl = (
      <TextInput
        value={value}
        list={list}
        multiline={long}
        mono={typeof value === 'string' && value.startsWith('${')}
        placeholder={hint?.placeholder ?? (schema.default !== undefined ? `기본값 ${schema.default}` : union ? union.map(describeKind).join(' 또는 ') : describeKind(schema))}
        commitOnBlur={hint?.commitOnBlur}
        onCommit={(t) => (hint?.onCommit ? hint.onCommit(t) : set(t === '' && !required && onRemove ? undefined : coerce(t, anyKinds)))}
      />
    );
  }
  if (inline) return ctl;
  return (
    <Row fx={fx} path={path} label={label} required={required} desc={desc} onRemove={onRemove}>
      {ctl}
    </Row>
  );
}

function describeKind(s) {
  if (s.pattern && s.pattern.includes('\\$')) return '${…}';
  return { integer: '정수', number: '숫자', string: '', boolean: '참/거짓' }[s.type] ?? '';
}

// ---------- 객체 ----------
export function ObjectField({ fx, path, value, schema, base, label, required, onRemove, hint, bare }) {
  const obj = value && typeof value === 'object' && !Array.isArray(value) ? value : {};
  const props = schema.properties || {};
  const req = new Set(schema.required || []);
  const order = hint?.order || Object.keys(props);
  const present = order.filter((k) => req.has(k) || k in obj);
  const absent = order.filter((k) => !req.has(k) && !(k in obj) && !(hint?.hide || []).includes(k));
  const extra = Object.keys(obj).filter((k) => !(k in props));
  const body = (
    <>
      {present
        .filter((k) => !(hint?.hide || []).includes(k))
        .map((k) => (
          <Field fx={fx} path={[...path, k]} value={obj[k]} schema={props[k]} base={base} label={k} required={req.has(k)} onRemove={req.has(k) ? undefined : () => fx.edit((doc) => setAt(doc, [...path, k], undefined))} />
        ))}
      {extra.map((k) => (
        <Row fx={fx} path={[...path, k]} label={k} onRemove={() => fx.edit((doc) => setAt(doc, [...path, k], undefined))}>
          <span class="muted">스키마에 없는 항목</span>
        </Row>
      ))}
      {absent.length > 0 && (
        <div class="addbar">
          <span class="muted">추가:</span>
          {absent.map((k) => (
            <button class="chip add" title={fx.resolve(props[k], base).schema.description || ''} onClick={() => fx.edit((doc) => setAt(doc, [...path, k], hint?.newValue?.(k) ?? defaultFor(props[k], base, fx.resolve)))}>
              + {k}
            </button>
          ))}
        </div>
      )}
    </>
  );
  if (bare) return <div data-path={pathKey(path)}>{body}<Errors fx={fx} path={path} /></div>;
  return (
    <fieldset class={`obj ${fx.errors.has(pathKey(path)) ? 'bad' : ''}`} data-path={pathKey(path)}>
      <legend>
        {label}
        {required && <span class="req">*</span>}
        <Help text={schema.description} />
        {onRemove && (
          <button class="ib" title="이 항목 지우기" onClick={onRemove}>
            ✕
          </button>
        )}
      </legend>
      <Errors fx={fx} path={path} />
      {body}
    </fieldset>
  );
}

// ---------- 이름 → 값 맵 (inputs, exceptions, labels) ----------
export function MapField({ fx, path, value, schema, base, label, required, onRemove, hint }) {
  const obj = value && typeof value === 'object' ? value : {};
  const itemSchema = schema.additionalProperties;
  const names = schema.propertyNames ? fx.resolve(schema.propertyNames, base).schema : null;
  const unused = names?.enum ? names.enum.filter((k) => !(k in obj)) : null;
  const [newKey, setNewKey] = useState('');
  const add = (k) => {
    if (!k || k in obj) return;
    fx.edit((doc) => setAt(doc, [...path, k], hint?.newValue?.(k) ?? defaultFor(itemSchema, base, fx.resolve)));
    setNewKey('');
  };
  return (
    <fieldset class={`obj map ${fx.errors.has(pathKey(path)) ? 'bad' : ''}`} data-path={pathKey(path)}>
      <legend>
        {label}
        {required && <span class="req">*</span>}
        <Help text={schema.description} />
        {onRemove && (
          <button class="ib" onClick={onRemove}>
            ✕
          </button>
        )}
      </legend>
      <Errors fx={fx} path={path} />
      {Object.keys(obj).map((k) => (
        <div class="mapentry">
          <div class="mapkey">
            {names?.enum ? (
              <b>{k}</b>
            ) : (
              <TextInput
                value={k}
                commitOnBlur
                className="key"
                onCommit={(nk) =>
                  fx.edit((doc) => {
                    if (!renameKey(doc, path, k, nk)) fx.notify(`'${nk}' 이름을 쓸 수 없습니다(중복 또는 빈 이름).`, 'warn');
                  })
                }
              />
            )}
            <span class="desc-inline">{hint?.keyNote?.(k, obj[k])}</span>
            <button class="ib" title={`${k} 지우기`} onClick={() => fx.edit((doc) => setAt(doc, [...path, k], undefined))}>
              ✕
            </button>
          </div>
          <Field fx={fx} path={[...path, k]} value={obj[k]} schema={itemSchema} base={base} label={k} bare />
        </div>
      ))}
      <div class="addbar">
        {unused ? (
          unused.length ? (
            <>
              <span class="muted">추가:</span>
              {unused.map((k) => (
                <button class="chip add" onClick={() => add(k)}>
                  + {k}
                </button>
              ))}
            </>
          ) : null
        ) : (
          <>
            <input class="inp key" placeholder="새 이름" value={newKey} onInput={(e) => setNewKey(e.currentTarget.value)} onKeyDown={(e) => e.key === 'Enter' && add(newKey.trim())} />
            <button class="btn sm" onClick={() => add(newKey.trim())}>
              + 추가
            </button>
          </>
        )}
      </div>
    </fieldset>
  );
}

// ---------- 목록 ----------
export function ArrayField({ fx, path, value, schema, base, label, required, onRemove, hint }) {
  const arr = Array.isArray(value) ? value : [];
  const { schema: item, base: ibase } = fx.resolve(schema.items || {}, base);
  const scalar = !(item.type === 'object' || item.properties || item.type === 'array' || scalarUnion(item, ibase, fx.resolve) === null && (item.oneOf || item.anyOf));
  const add = () => fx.edit((doc) => insertItem(doc, path, undefined, hint?.newItem?.() ?? defaultFor(item, ibase, fx.resolve) ?? ''));
  const del = (i) => fx.edit((doc) => (arr.length === 1 && !required && onRemove ? setAt(doc, path, undefined) : doc.deleteIn([...path, i])));
  if (scalar) {
    return (
      <Row fx={fx} path={path} label={label} required={required} desc={schema.description} onRemove={onRemove} wide>
        <div class="chips">
          {arr.map((v, i) => (
            <span class={`chipin ${fx.errors.has(pathKey([...path, i])) ? 'bad' : ''}`} data-path={pathKey([...path, i])} title={(fx.errors.get(pathKey([...path, i])) || []).join('\n')}>
              <ScalarField fx={fx} path={[...path, i]} value={v} schema={item} base={ibase} inline hint={fx.hint([...path, i], item, v)} />
              <button class="ib" onClick={() => del(i)}>
                ✕
              </button>
            </span>
          ))}
          <button class="chip add" onClick={add}>
            +
          </button>
        </div>
      </Row>
    );
  }
  return (
    <fieldset class={`obj arr ${fx.errors.has(pathKey(path)) ? 'bad' : ''}`} data-path={pathKey(path)}>
      <legend>
        {label}
        {required && <span class="req">*</span>}
        <Help text={schema.description} />
        {onRemove && (
          <button class="ib" onClick={onRemove}>
            ✕
          </button>
        )}
      </legend>
      <Errors fx={fx} path={path} />
      {arr.map((v, i) => (
        <div class="item">
          <div class="itemhead">
            <span class="idx">{hint?.itemLabel ? hint.itemLabel(v, i) : `#${i + 1}`}</span>
            <span class="grow" />
            <button class="ib" title="위로" disabled={i === 0} onClick={() => fx.edit((doc) => moveItem(doc, path, i, i - 1))}>
              ↑
            </button>
            <button class="ib" title="아래로" disabled={i === arr.length - 1} onClick={() => fx.edit((doc) => moveItem(doc, path, i, i + 1))}>
              ↓
            </button>
            <button class="ib" title="지우기" onClick={() => del(i)}>
              ✕
            </button>
          </div>
          <Field fx={fx} path={[...path, i]} value={v} schema={schema.items} base={base} label={`#${i + 1}`} bare />
        </div>
      ))}
      <button class="btn sm" onClick={add}>
        + 항목 추가
      </button>
    </fieldset>
  );
}

// ---------- 자유 형식 값(params 등): YAML 조각으로 편집 ----------
export function yamlSnippet(v) {
  if (v === undefined) return '';
  const simple = v && typeof v === 'object' && !Array.isArray(v) && Object.values(v).every((x) => x === null || typeof x !== 'object');
  const s = stringify(v, { lineWidth: 0, collectionStyle: simple ? 'flow' : 'any', flowCollectionPadding: true }).trimEnd();
  return s;
}
export function YamlField({ fx, path, value, schema, label, required, onRemove, bare }) {
  const [err, setErr] = useState(null);
  const ctl = (
    <>
      <TextInput
        value={yamlSnippet(value)}
        multiline={yamlSnippet(value).includes('\n')}
        mono
        commitOnBlur
        placeholder="YAML로 입력 (예: { to: ${inputs.destination} })"
        onCommit={(t) => {
          try {
            const v = t.trim() === '' ? undefined : parse(t, PARSE_OPTS);
            setErr(null);
            fx.edit((doc) => setAt(doc, path, v === undefined && required ? {} : v));
          } catch (e) {
            setErr(e.message.split('\n')[0]);
          }
        }}
      />
      {err && <div class="ferr">⚠ YAML 오류: {err}</div>}
    </>
  );
  if (bare) return <div data-path={pathKey(path)}>{ctl}</div>;
  return (
    <Row fx={fx} path={path} label={label} required={required} desc={schema.description || '자유 형식. YAML로 씁니다.'} onRemove={onRemove} wide>
      {ctl}
    </Row>
  );
}

// ---------- 위치 (mapId, x, y, theta, lat, lon) 한 줄 ----------
export function LocationField({ fx, path, value, schema, label, required, onRemove, bare }) {
  const v = value && typeof value === 'object' ? value : {};
  const set = (k, t) =>
    fx.edit((doc) => {
      if (!value || typeof value !== 'object') setAt(doc, path, {});
      const n = doc.getIn(path, true);
      if (n) n.flow = true;
      setAt(doc, [...path, k], t === '' ? (k === 'mapId' || k === 'x' || k === 'y' ? '' : undefined) : k === 'mapId' ? t : coerce(t, ['number']));
    }, pathKey(path) + '.' + k);
  const [geo, setGeo] = useState('lat' in v || 'lon' in v);
  const cell = (k, w, ph) => (
    <span class={`loc-cell ${fx.errors.has(pathKey([...path, k])) ? 'bad' : ''}`}>
      <small>{k}</small>
      <TextInput value={v[k]} onCommit={(t) => set(k, t)} className={w} placeholder={ph} list={k === 'mapId' ? 'dl-maps' : undefined} />
    </span>
  );
  const ctl = (
    <div class="loc">
      {cell('mapId', 'w-map', 'demo-map')}
      {cell('x', 'w-num', '0')}
      {cell('y', 'w-num', '0')}
      {cell('theta', 'w-num', '방향')}
      {geo ? (
        <>
          {cell('lat', 'w-geo', '위도')}
          {cell('lon', 'w-geo', '경도')}
        </>
      ) : (
        <button class="chip add" onClick={() => setGeo(true)}>
          + 위경도
        </button>
      )}
    </div>
  );
  if (bare) return <div data-path={pathKey(path)}>{ctl}<Errors fx={fx} path={path} /></div>;
  return (
    <Row fx={fx} path={path} label={label} required={required} desc={schema.description} onRemove={onRemove} wide>
      {ctl}
    </Row>
  );
}
