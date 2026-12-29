import test from 'node:test';
import assert from 'node:assert/strict';
import {replaceModules} from '../testing/replaceModules.mjs';

const expo = `data:text/javascript,${encodeURIComponent('export const requireOptionalNativeModule = () => null;')}`;
await replaceModules(import.meta.url, [['expo', expo]]);
const {allowMicrophone} = await import('./deviceSettings.ts');

test('allowing the microphone asks Android for it and opens App info only when the dialog cannot open', async () => {
  const device = failure => {
    const calls = [];
    return {calls, requestPermissions: async wake => { calls.push(['request', wake]); if (failure) throw failure; },
      openPage: async page => { calls.push(['page', page]); }};
  };
  const asked = device();
  await allowMicrophone(asked);
  assert.deepEqual(asked.calls, [['request', false]], 'the microphone alone, not the "Hey Taku" notification');
  const refused = device(new Error('NATIVE_UNAVAILABLE'));
  await allowMicrophone(refused);
  assert.deepEqual(refused.calls, [['request', false], ['page', 'audioApp']]);
});

test('without the installed Android app allowing the microphone does nothing and never throws', async () => {
  await allowMicrophone();
});
