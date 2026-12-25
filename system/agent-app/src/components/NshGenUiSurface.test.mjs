import test from 'node:test';
import assert from 'node:assert/strict';
import React, {act, createElement} from 'react';
import {installHeadlessDocument} from '../testing/headlessDocument.mjs';
import {replaceModules} from '../testing/replaceModules.mjs';

const document = installHeadlessDocument();
/** The latest props of the native view, and whether it is drawn. */
const runtime = {React, native: null, natives: 0};
globalThis[Symbol.for('taku.nsh-genui-surface.test')] = runtime;
const mock = source => `data:text/javascript,${encodeURIComponent(`const runtime = globalThis[Symbol.for('taku.nsh-genui-surface.test')], {React} = runtime;
const box = ({children, testID}) => React.createElement('div', {'data-testid': testID}, children);
${source}`)}`;
await replaceModules(import.meta.url, [
  ['react-native', mock(`export const View = box, Text = box;
    export const StyleSheet = {create: styles => styles, absoluteFill: {}};`)],
  ['expo', mock(`export const requireNativeView = () => props => {
    runtime.native = props;
    React.useEffect(() => { runtime.natives += 1; return () => { runtime.natives -= 1; }; }, []);
    return null;
  };`)],
]);
const {createRoot} = await import('react-dom/client');
const {NshGenUiSurface} = await import('./NshGenUiSurface.tsx');

const card = {schema: 'taku.nsh-genui/1', presentationRef: 'chat:t:1', projectId: 'plan', projectRevision: 1, artifactKey: 'art-1', fallbackText: 'Three days in Kyoto'};

const textOf = node => node.nodeValue ?? node.childNodes.map(textOf).join('');

async function mount(t, props) {
  const container = document.createElement('div'), root = createRoot(container);
  const render = next => act(async () => { root.render(createElement(NshGenUiSurface, {project: card, surface: 'chat', ...next})); });
  await render(props);
  t.after(() => act(async () => root.unmount()));
  return {render, text: () => textOf(container), status: (status, code) => act(async () => runtime.native.onMountStatus({nativeEvent: {status, code}}))};
}

test('a card that is being compiled again shows its summary until it is there', async t => {
  const view = await mount(t);
  assert.equal(view.text(), '', 'nothing flashes over a card that mounts at once');
  await view.status('recompiling');
  assert.match(view.text(), /Three days in Kyoto/);
  assert.equal(runtime.natives, 1, 'the native view goes on asking for the new bundle');
  await view.status('mounted');
  assert.equal(view.text(), '');
  // The render host is updated while the card is on screen.
  await view.status('recompiling');
  assert.match(view.text(), /Three days in Kyoto/);
});

test('a card that cannot be compiled leaves its summary, and its next revision is tried', async t => {
  const view = await mount(t);
  await view.status('recompiling');
  await view.status('failed', 'ARTIFACT_NOT_FOUND');
  assert.equal(view.text(), 'Three days in Kyoto');
  assert.equal(runtime.natives, 0);
  await view.render({project: {...card, projectRevision: 2, artifactKey: 'art-2'}});
  assert.equal(runtime.natives, 1);
  assert.equal(view.text(), '');
});
