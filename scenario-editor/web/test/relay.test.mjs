// 중계거점 파일을 플랫폼 서버와 같은 순서(YAML/ 먼저)로 읽는지, 로봇 거점이 중계거점을 따라 옮겨지는지
import test from 'node:test';
import assert from 'node:assert/strict';
import { state, loadFiles, edit, context, frameFor } from '../src/store.js';
import { isEditorPath, suggestPath } from '../src/kinds.js';
import { unreadRelayFiles } from '../src/rules.js';
import { basesNear, shiftBases } from '../src/follow.js';

const hubs = (x, extra = '') => `kind: RelayHubSet\nmetadata: { id: demo }\nhubs:\n  - { id: RH-WEST, name: 서쪽, location: { mapId: demo-map, x: ${x}, y: 300 } }\n${extra}`;
const fleet = `kind: Fleet
metadata: { id: fleet }
sites:
  - { id: west, kind: robotBase, location: { mapId: demo-map, x: 450, y: 250, theta: 1 } }
  - { id: far, kind: robotBase, location: { mapId: demo-map, x: 2250, y: 1450 } }
  - { id: depot, kind: depot, location: { mapId: demo-map, x: 500, y: 300 } }
agents: []
`;
const open = () =>
  loadFiles(
    [
      { path: 'relay-hubs/a.yaml', text: hubs(100, '  - { id: OLD, location: { mapId: demo-map, x: 0, y: 0 } }\n') },
      { path: 'YAML/relay-hubs/a.yaml', text: hubs(500) },
      { path: 'YAML/fleet/fleet.yaml', text: fleet },
    ],
    { replace: true },
  );

test('YAML/ 쪽 중계거점을 읽고 쓴다', () => {
  open();
  assert.ok(isEditorPath('YAML/relay-hubs/a.yaml') && isEditorPath('YAML/lockers/a.yaml') && isEditorPath('relay-hubs/a.yaml'));
  assert.deepEqual([...unreadRelayFiles(state.files)].map(([a, b]) => [a.path, b.path]), [['relay-hubs/a.yaml', 'YAML/relay-hubs/a.yaml']]);
  assert.deepEqual([...context().registry.relayHubs.keys()], ['RH-WEST']);
  assert.equal(context().registry.relayHubs.get('RH-WEST').location.x, 500);
  assert.equal(suggestPath({ kind: 'RelayHubSet', metadata: { id: 'n' } }), 'YAML/relay-hubs/n.yaml');
  assert.equal(suggestPath({ kind: 'LockerSet', metadata: { id: 'n' } }), 'YAML/lockers/n.yaml');
});

test('옆의 로봇 거점만 같은 거리만큼 옮긴다', () => {
  open();
  const from = structuredClone(context().registry.relayHubs.get('RH-WEST').location);
  const frame = frameFor('demo-map');
  const to = frame.location(...frame.toLatLon(620, 180));
  assert.deepEqual(basesNear(from).map((s) => s.id), ['west']);
  edit((d) => (d.hubs[0].location = to), 'YAML/relay-hubs/a.yaml');
  assert.deepEqual(shiftBases(['west'], from, to), ['YAML/fleet/fleet.yaml']);
  const { sites } = context().registry;
  const at = sites.get('west').location;
  assert.ok(Math.abs(at.x - 570) < 0.2 && Math.abs(at.y - 130) < 0.2, JSON.stringify(at));
  assert.equal(at.theta, 1);
  assert.equal(sites.get('far').location.x, 2250);
});
