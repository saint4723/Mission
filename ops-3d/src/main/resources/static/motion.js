// 1초마다 받는 위치 사이를 부드럽게 잇는다. 화면의 차량은 받은 위치보다 1초쯤 뒤에 있다.
import { toXY, distance } from './geo.js';
import { pointAt } from './roads.js';

const JUMP = 4000; // 한 번에 이보다 멀리 옮겨 갔으면(m) 새로 시작한 것으로 보고 바로 옮긴다

export class Motion {
  constructor(at, roads, car) {
    Object.assign(this, { roads, car, target: toXY(at), xy: toXY(at), heading: 0, line: null });
  }

  /** 새 위치를 받았다. ms 동안 그곳까지 간다 */
  move(at, now, ms) {
    const to = toXY(at), far = distance(this.target, to);
    if (far < 0.5) return;
    const rest = this.line ? [this.xy, ...this.line.filter((_, i) => this.along[i] > this.done)] : [this.xy];
    const line = far > JUMP ? null : [...rest, ...this.roads.path(this.target, to, this.car)].filter((p, i, all) => !i || distance(all[i - 1], p) > 0.05);
    this.target = to;
    if (!line || line.length < 2) {
      this.xy = to;
      this.line = null;
      return;
    }
    this.along = [0];
    for (let i = 1; i < line.length; i++) this.along.push(this.along[i - 1] + distance(line[i - 1], line[i]));
    Object.assign(this, { line, start: now, ms, done: 0 });
  }

  /** 지금 있을 곳으로 옮긴다. 움직이는 중이면 true */
  step(now) {
    if (!this.line) return false;
    const length = this.along.at(-1), k = Math.min(1, (now - this.start) / this.ms);
    this.done = length * k;
    this.xy = pointAt(this.line, this.along, this.done);
    // 앞뒤 몇 미터를 이은 방향을 보게 해서 모퉁이에서 부드럽게 돈다
    const a = pointAt(this.line, this.along, Math.max(0, this.done - 3)), b = pointAt(this.line, this.along, Math.min(length, this.done + 3));
    if (distance(a, b) > 0.3) this.heading = Math.atan2(b[1] - a[1], b[0] - a[0]);
    if (k === 1) this.line = null;
    return true;
  }
}
