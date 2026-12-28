import test from 'node:test';
import assert from 'node:assert/strict';
import {
  formatCallDuration,
  liveProviderTarget, liveToastForError,
  liveVideoErrorToast,
  liveVideoLabel,
  liveVideoSupported,
  nextVideoSource,
} from './liveVideo.ts';

test('video button toggles screen sharing on and off', () => {
  assert.equal(nextVideoSource('none'), 'screen');
  assert.equal(nextVideoSource('screen'), 'none');
});

test('single capability declaration drives screen-share support across providers and call-style mute', () => {
  assert.equal(liveVideoSupported('moss-live', 'active', false, 'none', {screenShare: true}), true);
  // Spec B 2.1: call-style mute keeps connection & screen sharing capability alive.
  assert.equal(liveVideoSupported('moss-live', 'active', true, 'none', {screenShare: true}), true);
  assert.equal(liveVideoSupported('moss-live', 'connecting', false, 'none', {screenShare: true}), false);
  assert.equal(liveVideoSupported('moss-live', 'connecting', false, 'screen', {screenShare: true}), true);
  assert.equal(liveVideoSupported('grok-live', 'active', false, 'none', {screenShare: false}), false);
  assert.equal(liveVideoSupported('gemini-live', 'active', false, 'none', {screenShare: false}), false);
  assert.equal(liveVideoSupported(null, 'active', false), false);
});

test('labels describe the next action', () => {
  assert.equal(liveVideoLabel('none', false), 'liveVideoUnavailable');
  assert.equal(liveVideoLabel('none', true), 'liveVideoShareScreen');
  assert.equal(liveVideoLabel('screen', true), 'liveVideoStop');
});

test('call duration formats m:ss, mm:ss and h:mm:ss', () => {
  assert.equal(formatCallDuration(0), '0:00');
  assert.equal(formatCallDuration(5), '0:05');
  assert.equal(formatCallDuration(178), '2:58');
  assert.equal(formatCallDuration(178, true), '02:58');
  assert.equal(formatCallDuration(3661), '1:01:01');
  assert.equal(formatCallDuration(-10), '0:00');
});

test('toast mapping maps actionable permission/key errors and transient failures', () => {
  // The refusal of a start and the failure of a call name the microphone and offer the permission itself (ONB-005).
  for (const code of ['PERMISSION_DENIED', 'MIC_PERMISSION_DENIED'])
    assert.deepEqual(liveToastForError(code), {key: 'liveErrPermission', action: 'microphone'});
  assert.deepEqual(liveToastForError('FOREGROUND_REQUIRED'), {key: 'liveErrForeground', action: null});
  assert.deepEqual(liveToastForError('RESOURCE_BUSY'), {key: 'liveErrBusy', action: null});
  assert.deepEqual(liveToastForError('PROVIDER_NOT_CONFIGURED', 'fal'), {key: 'liveFalKeyMissing', action: 'fal'});
  assert.deepEqual(liveToastForError('PROVIDER_AUTH_FAILED'), {key: 'liveErrAuth', action: 'manageKey'});
  assert.deepEqual(liveToastForError('NETWORK_FAILED'), {key: 'liveErrNetwork', action: null});
  assert.deepEqual(liveToastForError('SCREEN_SHARE_DISABLED'), {key: 'liveScreenShareDisabled', action: 'screenshotSettings'});
  assert.deepEqual(liveToastForError('SCREENSHOTS_OFF'), {key: 'liveScreenShareDisabled', action: 'screenshotSettings'});
  assert.equal(liveToastForError(null), null);
});

test('video error toast surfaces permission or settings disabled errors only', () => {
  assert.equal(liveVideoErrorToast(null), null);
  assert.equal(liveVideoErrorToast({video: {source: 'screen', active: true, masked: false, reason: null, phase: 'active'}}), null);
  assert.deepEqual(
    liveVideoErrorToast({video: {source: 'none', active: false, masked: false, reason: 'PERMISSION_DENIED', phase: 'error'}}),
    {key: 'liveVideoPermissionDenied', action: null},
  );
  assert.deepEqual(
    liveVideoErrorToast({video: {source: 'none', active: false, masked: false, reason: 'SCREENSHOTS_OFF', phase: 'error'}}),
    {key: 'liveScreenShareDisabled', action: 'screenshotSettings'},
  );
});

test('the Live disclosures name the shared screen and where it goes', async () => {
  const {chatText} = await import('./chatText.ts');
  const en = chatText('en'), zh = chatText('zh');
  assert.match(en('liveDisclosureMoss'), /screen/);
  assert.match(en('liveDisclosureMoss'), /MOSI/);
  assert.match(en('liveDisclosure'), /screen/);
  assert.match(zh('liveDisclosureMoss'), /屏幕/);
  assert.match(zh('liveDisclosure'), /屏幕/);
  assert.match(en('liveVideoShareScreen'), /MOSI/);
  assert.match(zh('liveVideoShareScreen'), /MOSI/);
});

test('live billing distinguishes quota, billing, key and transient failures', () => {
  assert.deepEqual(liveToastForError('PROVIDER_QUOTA_EXHAUSTED'), {key: 'liveErrQuota', action: 'audioSettings'});
  assert.deepEqual(liveToastForError('PROVIDER_BILLING'), {key: 'liveErrBilling', action: 'audioSettings'});
  assert.equal(liveToastForError('PROVIDER_NOT_CONFIGURED').action, 'addKey');
  for (const code of ['PROVIDER_RATE_LIMITED', 'CONNECT_TIMEOUT']) assert.equal(liveToastForError(code).action, null);
  assert.deepEqual(['moss-live', 'gemini-live', 'fal-grok'].map(id => liveProviderTarget(id).key), ['moss','gemini','fal']);
  assert.equal(liveProviderTarget(null), null);
});
