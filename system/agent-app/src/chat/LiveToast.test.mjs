import test from 'node:test';
import assert from 'node:assert/strict';
import {replaceModules} from '../testing/replaceModules.mjs';

const runtime = {effects: []};
globalThis[Symbol.for('taku.live-toast.test')] = runtime;
const mock = source => `data:text/javascript,${encodeURIComponent(`const host = globalThis[Symbol.for('taku.live-toast.test')];\n${source}`)}`;
await replaceModules(import.meta.url, [
  ['react', mock(`
    export const useRef = initial => ({current: initial});
    export const useEffect = effect => { host.effects.push(effect); };
  `), {overlay: true}],
  ['react-native', mock("export const View = 'View', Pressable = 'Pressable', Text = 'Text', StyleSheet = {create: styles => styles};")],
]);
const {LiveToast} = await import('./LiveToast.tsx');

/** Shows the toast and returns the ids it dismissed by itself. */
function show(t, toast) {
  t.mock.timers.enable({apis: ['setTimeout']});
  const dismissed = [];
  runtime.effects = [];
  LiveToast({toast, top: 0, onDismiss: id => dismissed.push(id)});
  runtime.effects.forEach(effect => effect());
  return dismissed;
}

test('a plain toast leaves after 3 seconds', t => {
  const dismissed = show(t, {id: 1, message: 'No network'});
  t.mock.timers.tick(2_999);
  assert.deepEqual(dismissed, []);
  t.mock.timers.tick(1);
  assert.deepEqual(dismissed, [1]);
});

test('a toast with a button stays 6 seconds, so the button can be tapped', t => {
  const dismissed = show(t, {id: 2, message: 'Microphone access is off', actionLabel: 'Allow microphone', onAction: () => {}});
  t.mock.timers.tick(5_999);
  assert.deepEqual(dismissed, []);
  t.mock.timers.tick(1);
  assert.deepEqual(dismissed, [2]);
});
