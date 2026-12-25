// Leaflet 지도. 점·선·면을 선언적으로 받아 그리고, 클릭·끌기·우클릭을 알려 준다.
import { useEffect, useRef } from 'preact/hooks';
import L from 'leaflet';
import 'leaflet/dist/leaflet.css';
import { zoneLabels } from './zones.js';

const TILE = 'https://tile.openstreetmap.org/{z}/{x}/{y}.png';

// points: [{ key, loc, label, kind, selected, draggable, title }]
// focus: { key, loc, zoom } key가 바뀌면 그 위치로 다가간다
// placing: 새 위치를 찍는 중이면 표시 위를 눌러도 지도를 누른 것으로 본다
// lines: [{ locs, color, dash, weight }]   polygons: [{ locs, color, text }] text는 구역 위에 늘 보이는 이름
export function MapView({ frame, fitKey, points = [], lines = [], polygons = [], focus, placing, onMapClick, onPointClick, onPointDrag, onPointContext, hint, height }) {
  const el = useRef(null);
  const map = useRef(null);
  const layer = useRef(null);
  const nameZones = useRef(null);
  const cb = useRef({});
  cb.current = { placing, onMapClick, onPointClick, onPointDrag, onPointContext };
  const fitted = useRef(null);

  useEffect(() => {
    const m = L.map(el.current, { zoomControl: true, attributionControl: true, doubleClickZoom: false });
    L.tileLayer(TILE, { maxZoom: 19, attribution: '&copy; <a href="https://www.openstreetmap.org/copyright">OpenStreetMap</a> contributors' }).addTo(m);
    L.control.scale({ imperial: false }).addTo(m);
    layer.current = L.layerGroup().addTo(m);
    m.on('click', (e) => cb.current.onMapClick && cb.current.onMapClick(e.latlng.lat, e.latlng.lng));
    nameZones.current = zoneLabels(m);
    map.current = m;
    const ro = new ResizeObserver(() => m.invalidateSize());
    ro.observe(el.current);
    return () => {
      ro.disconnect();
      m.remove();
    };
  }, []);

  useEffect(() => {
    const g = layer.current;
    if (!g || !frame) return;
    g.clearLayers();
    const ll = (loc) => frame.latLngOf(loc);
    for (const p of polygons) {
      if (p.locs.length >= 2) L.polygon(p.locs.map(ll), { color: p.color || '#2563eb', weight: 2, fillOpacity: 0.08, interactive: false }).addTo(g);
    }
    for (const l of lines) {
      if (l.locs.length >= 2) L.polyline(l.locs.map(ll), { color: l.color || '#2563eb', weight: l.weight || 4, opacity: 0.85, dashArray: l.dash, interactive: false }).addTo(g);
    }
    // 원점 표시
    L.circleMarker(frame.toLatLon(0, 0), { radius: 3, color: '#64748b', weight: 1, fillOpacity: 0.6, interactive: false }).addTo(g);
    for (const p of points) {
      if (!p.loc) continue;
      const icon = L.divIcon({
        className: `mk mk-${p.kind || 'stop'}${p.selected ? ' mk-sel' : ''}`,
        html: `<span>${escapeHtml(p.label ?? '')}</span>`,
        iconSize: null,
      });
      const mk = L.marker(ll(p.loc), { icon, draggable: !!p.draggable, title: p.title || '', keyboard: false, riseOnHover: true, zIndexOffset: p.selected ? 1000 : 0 }).addTo(g);
      mk.on('click', (e) => {
        L.DomEvent.stopPropagation(e);
        if (cb.current.placing && cb.current.onMapClick) {
          const at = map.current.mouseEventToLatLng(e.originalEvent);
          cb.current.onMapClick(at.lat, at.lng);
        } else cb.current.onPointClick && cb.current.onPointClick(p.key);
      });
      mk.on('dragend', (e) => {
        const { lat, lng } = e.target.getLatLng();
        cb.current.onPointDrag && cb.current.onPointDrag(p.key, lat, lng);
      });
      mk.on('contextmenu', (e) => {
        L.DomEvent.stopPropagation(e);
        cb.current.onPointContext && cb.current.onPointContext(p.key);
      });
    }
    if (fitted.current !== fitKey) {
      fitted.current = fitKey;
      const all = [...points.map((p) => p.loc), ...lines.flatMap((l) => l.locs), ...polygons.flatMap((p) => p.locs)].filter(Boolean).map(ll);
      if (all.length >= 2) map.current.fitBounds(L.latLngBounds(all).pad(0.15), { maxZoom: 17 });
      else map.current.setView(all[0] || frame.toLatLon(0, 0), 15);
    }
    nameZones.current(polygons.filter((p) => p.text).map((p) => ({ area: p.locs.map(ll), text: p.text, color: p.color || '#2563eb' })));
  });

  useEffect(() => {
    if (focus) map.current.setView(frame.latLngOf(focus.loc), focus.zoom || 19);
  }, [focus?.key]);

  return (
    <div class="map-wrap" style={height ? { height } : null}>
      <div ref={el} class="map" />
      {hint && <div class="map-hint">{hint}</div>}
    </div>
  );
}

function escapeHtml(s) {
  return String(s).replace(/[&<>"]/g, (c) => ({ '&': '&amp;', '<': '&lt;', '>': '&gt;', '"': '&quot;' })[c]);
}
