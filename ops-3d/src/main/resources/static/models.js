// 차량과 로봇의 입체 모양을 지도 위에 직접 그린다 (WebGL). 상자 몇 개로 만들어 내장 그래픽에서도 가볍다.
import { toLngLat } from './geo.js';

const DARK = [0.13, 0.16, 0.2], GLASS = [0.25, 0.36, 0.46], WHITE = [0.95, 0.96, 0.97], LAMP = [1, 0.9, 0.55], TAIL = [0.8, 0.15, 0.12];
const BODY = [-1, -1, -1]; // 상태에 따라 바뀌는 색을 칠할 곳
const wheels = (x, y, r, w) => [-1, 1].flatMap((i) => [-1, 1].map((j) => [i * x - r, i * x + r, j * y - w / 2, j * y + w / 2, 0, r * 2, DARK]));
// [뒤, 앞, 오른쪽, 왼쪽, 아래, 위(m), 색]. 앞이 +x
const SHAPES = {
  pbv: [[-2.75, 2.75, -1.05, 1.05, 0.35, 1.25, BODY], [-2.6, 2.68, -1, 1, 1.25, 2.15, GLASS], [-2.7, 2.6, -1.03, 1.03, 2.15, 2.5, WHITE],
    [2.7, 2.8, -0.9, -0.5, 0.65, 0.85, LAMP], [2.7, 2.8, 0.5, 0.9, 0.65, 0.85, LAMP], [-2.8, -2.7, -0.9, 0.9, 0.75, 0.9, TAIL], ...wheels(1.75, 0.95, 0.38, 0.3)],
  robot: [[-0.5, 0.5, -0.35, 0.35, 0.18, 0.75, BODY], [-0.46, 0.4, -0.32, 0.32, 0.75, 0.9, WHITE], [0.48, 0.53, -0.25, 0.25, 0.45, 0.65, LAMP],
    [-0.42, -0.38, 0.22, 0.26, 0.9, 1.6, DARK], [-0.44, -0.24, 0.2, 0.28, 1.45, 1.6, TAIL], ...wheels(0.3, 0.33, 0.14, 0.12)],
};
// 실제 크기로 그리면 멀리서 보이지 않는다. 화면에서 이 길이(px)보다 작아지지 않게 키우되, 건물보다 커 보이지 않게 막는다
const SIZE = { pbv: { length: 5.5, min: 1.5, max: 7, px: 44 }, robot: { length: 1, min: 3, max: 26, px: 30 } };

export function scaleOf(type, zoom) {
  const s = SIZE[type] ?? SIZE.pbv, metresPerPx = (78271.5 * Math.cos(0.6367)) / 2 ** zoom;
  return Math.max(s.min, Math.min(s.max, (s.px * metresPerPx) / s.length));
}

function mesh(boxes) {
  const out = [];
  for (const [x0, x1, y0, y1, z0, z1, c] of boxes) {
    const face = (n, ...p) => [0, 1, 2, 0, 2, 3].forEach((i) => out.push(...p[i], ...n, ...c));
    face([1, 0, 0], [x1, y0, z0], [x1, y1, z0], [x1, y1, z1], [x1, y0, z1]);
    face([-1, 0, 0], [x0, y0, z0], [x0, y1, z0], [x0, y1, z1], [x0, y0, z1]);
    face([0, 1, 0], [x0, y1, z0], [x1, y1, z0], [x1, y1, z1], [x0, y1, z1]);
    face([0, -1, 0], [x0, y0, z0], [x1, y0, z0], [x1, y0, z1], [x0, y0, z1]);
    face([0, 0, 1], [x0, y0, z1], [x1, y0, z1], [x1, y1, z1], [x0, y1, z1]);
  }
  return out;
}

const VERTEX = `#version 300 es
uniform mat4 u_matrix; uniform vec2 u_turn; uniform vec3 u_body;
in vec3 a_at; in vec3 a_normal; in vec3 a_color; out vec3 v_color;
void main() {
  vec3 n = vec3(a_normal.x * u_turn.x - a_normal.y * u_turn.y, a_normal.x * u_turn.y + a_normal.y * u_turn.x, a_normal.z);
  float light = 0.62 + 0.38 * max(0.0, dot(n, normalize(vec3(-0.5, -0.6, 1.1))));
  v_color = (a_color.r < 0.0 ? u_body : a_color) * light;
  gl_Position = u_matrix * vec4(a_at, 1.0);
}`;
const FRAGMENT = `#version 300 es
precision mediump float; in vec3 v_color; out vec4 color;
void main() { color = vec4(v_color, 1.0); }`;

/** cars()가 돌려주는 [{ type, xy, heading, color: [r, g, b] }]를 그리는 지도 층 */
export function carLayer(maplibre, cars) {
  let map, program, at, ranges;
  return {
    id: 'cars', type: 'custom', renderingMode: '3d',
    onAdd(m, gl) {
      map = m;
      program = gl.createProgram();
      for (const [kind, source] of [[gl.VERTEX_SHADER, VERTEX], [gl.FRAGMENT_SHADER, FRAGMENT]]) {
        const s = gl.createShader(kind);
        gl.shaderSource(s, source);
        gl.compileShader(s);
        gl.attachShader(program, s);
      }
      gl.linkProgram(program);
      if (!gl.getProgramParameter(program, gl.LINK_STATUS)) throw new Error(gl.getProgramInfoLog(program));
      const all = [];
      ranges = {};
      for (const [type, boxes] of Object.entries(SHAPES)) {
        const v = mesh(boxes);
        ranges[type] = [all.length / 9, v.length / 9];
        all.push(...v);
      }
      at = { vao: gl.createVertexArray(), matrix: gl.getUniformLocation(program, 'u_matrix'), turn: gl.getUniformLocation(program, 'u_turn'), body: gl.getUniformLocation(program, 'u_body') };
      gl.bindVertexArray(at.vao);
      gl.bindBuffer(gl.ARRAY_BUFFER, gl.createBuffer());
      gl.bufferData(gl.ARRAY_BUFFER, new Float32Array(all), gl.STATIC_DRAW);
      ['a_at', 'a_normal', 'a_color'].forEach((name, i) => {
        const where = gl.getAttribLocation(program, name);
        gl.enableVertexAttribArray(where);
        gl.vertexAttribPointer(where, 3, gl.FLOAT, false, 36, i * 12);
      });
      gl.bindVertexArray(null);
    },
    render(gl, args) {
      const main = args.defaultProjectionData.mainMatrix, zoom = map.getZoom();
      gl.useProgram(program);
      gl.bindVertexArray(at.vao);
      gl.disable(gl.CULL_FACE);
      gl.enable(gl.DEPTH_TEST);
      gl.depthMask(true);
      for (const c of cars()) {
        const o = maplibre.MercatorCoordinate.fromLngLat(toLngLat(c.xy)), s = o.meterInMercatorCoordinateUnits() * scaleOf(c.type, zoom);
        const cos = Math.cos(c.heading), sin = Math.sin(c.heading);
        // 지도 좌표는 y가 남쪽으로 커진다. 소수 자리가 모자라 떨리지 않게 행렬은 여기서 곱해 넘긴다
        const model = [cos * s, -sin * s, 0, 0, -sin * s, -cos * s, 0, 0, 0, 0, s, 0, o.x, o.y, 0, 1];
        const m = Array(16).fill(0);
        for (let i = 0; i < 4; i++) for (let j = 0; j < 4; j++) for (let k = 0; k < 4; k++) m[i * 4 + j] += model[i * 4 + k] * main[k * 4 + j];
        gl.uniformMatrix4fv(at.matrix, false, m);
        gl.uniform2f(at.turn, cos, sin);
        gl.uniform3fv(at.body, c.color);
        gl.drawArrays(gl.TRIANGLES, ...(ranges[c.type] ?? ranges.pbv));
      }
      gl.bindVertexArray(null);
    },
  };
}
