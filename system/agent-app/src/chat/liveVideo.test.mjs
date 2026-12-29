import test from 'node:test';
import assert from 'node:assert/strict';
import {
  followsBottom,
  formatCallDuration,
  liveProviderTarget, liveToastForError,
  liveVideoErrorToast,
  liveVideoLabel,
  liveFullscreen,
  liveHandoffStep,
  liveTranscriptView,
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

/** One render of useLiveTalk's handoff rules: the next handoff, and whether the call is fullscreen. */
function render(handoff, view) {
  const step = handoff ? liveHandoffStep(handoff.threadId !== null, handoff.threadId === view.threadId,
    handoff.conversation === view.conversation, handoff.loaded, view.loading) : 'end';
  const next = step === 'end' ? null : step === 'loaded' ? {...handoff, loaded: true} : handoff;
  const entering = step !== 'end' && view.open && view.loading && handoff?.sessionId === view.sessionId;
  const fullscreen = liveFullscreen(view.active, entering, false);
  return {handoff: next, fullscreen, floating: view.open && !fullscreen};
}

test('the Keep Talking handoff covers only the first load of its own thread', () => {
  // A cold Keep Talking launch for thread A; A's call stays open throughout.
  let handoff = {sessionId: 's-a', threadId: 'A', conversation: 'A', loaded: false};
  const step = (conversation, loading) => {
    const result = render(handoff, {conversation, threadId: conversation, loading, open: true, sessionId: 's-a', active: conversation === 'A'});
    handoff = result.handoff;
    return {fullscreen: result.fullscreen, floating: result.floating};
  };
  // A loading: the call is fullscreen before its state subscription arrives.
  assert.deepEqual(step('A', true), {fullscreen: true, floating: false});
  // A ready: the call is A's own, and the handoff is spent.
  assert.deepEqual(step('A', false), {fullscreen: true, floating: false});
  assert.equal(handoff, null);
  // B loading and B ready: A's call floats throughout B's load.
  assert.deepEqual(step('B', true), {fullscreen: false, floating: true});
  assert.deepEqual(step('B', false), {fullscreen: false, floating: true});
});

test('selecting another thread during the first load ends the handoff at once', () => {
  const handoff = {sessionId: 's-a', threadId: 'A', conversation: 'A', loaded: true};
  const b = render(handoff, {conversation: 'B', threadId: 'B', loading: true, open: true, sessionId: 's-a', active: false});
  assert.equal(b.handoff, null);
  assert.equal(b.floating, true);
  // Mounted before its load begins: kept for that load. A call without a thread matches the chat it opened in.
  assert.equal(liveHandoffStep(true, true, true, false, false), 'keep');
  assert.equal(liveHandoffStep(false, false, true, false, true), 'loaded');
  assert.equal(liveHandoffStep(false, false, false, false, true), 'end');
  assert.equal(liveFullscreen(true, false, true), false);
});

test('a caption finalized in place with unchanged text moves the list and the follow signal', () => {
  const earlier = Array.from({length: 30}, (_, i) => ({id: `m${i}`, role: i % 2 ? 'assistant' : 'user', text: `message ${i}`, final: true, at: i}));
  const caption = {id: 'm30', role: 'user', text: 'open the settings', final: false, at: 30};
  const before = liveTranscriptView([...earlier, caption]);
  assert.equal(before.history.length, 30);
  assert.equal(before.partial, caption);
  // Finalized in place: same length, ID and text, so no other event follows.
  const after = liveTranscriptView([...earlier, {...caption, final: true}]);
  assert.equal(after.history.length, 31);
  assert.equal(after.partial, null);
  assert.notEqual(after.follow, before.follow);
  // An unchanged transcript keeps the same signal (no spurious scrolls).
  assert.equal(liveTranscriptView([...earlier, {...caption, final: true}]).follow, after.follow);
});

test('the list follows only a reader at the bottom of a long history', () => {
  // 31 messages, 2,400 dp of content in a 600 dp viewport.
  assert.equal(followsBottom(2400, 1800, 600), true);
  assert.equal(followsBottom(2400, 1760, 600), true);
  // Reading older messages: the place is kept when a caption is finalized.
  assert.equal(followsBottom(2400, 900, 600), false);
});
