import type {ChatTextKey} from './chatText';
import type {LiveCapabilities, LiveTalkState, LiveTranscriptEntry} from './useLiveTalk';

export type LiveVideoSource = 'none' | 'screen';

/** The video button toggles screen sharing on and off. */
export function nextVideoSource(current: LiveVideoSource): LiveVideoSource {
  return current === 'none' ? 'screen' : 'none';
}

/** Single capability declaration: screen sharing is supported when the provider declares it (MOSS-Live). */
export function liveVideoSupported(
  provider: string | null | undefined,
  lifecycle: string | undefined,
  _muted: boolean | undefined = false,
  source: LiveVideoSource = 'none',
  capabilities?: LiveCapabilities | null,
): boolean {
  const capable = capabilities ? capabilities.screenShare : provider === 'moss-live';
  return capable && (source === 'screen' || lifecycle === 'active');
}

/** Accessibility label key describing what the next press does. */
export function liveVideoLabel(current: LiveVideoSource, supported: boolean) {
  if (!supported) return 'liveVideoUnavailable' as const;
  return current === 'none' ? 'liveVideoShareScreen' as const : 'liveVideoStop' as const;
}

/** Formats call duration in seconds: m:ss under 1 hour, h:mm:ss at or over 1 hour (Spec B 2.1/2.2/2.8). */
export function formatCallDuration(totalSeconds: number, padMinutes = false): string {
  const safe = Math.max(0, Math.floor(Number.isFinite(totalSeconds) ? totalSeconds : 0));
  const hours = Math.floor(safe / 3600);
  const minutes = Math.floor((safe % 3600) / 60);
  const seconds = safe % 60;
  const ss = String(seconds).padStart(2, '0');
  if (hours > 0) {
    return `${hours}:${String(minutes).padStart(2, '0')}:${ss}`;
  }
  const mm = padMinutes ? String(minutes).padStart(2, '0') : String(minutes);
  return `${mm}:${ss}`;
}

export type LiveToastInfo = {
  key: ChatTextKey;
  /** Tap to fix: the fal key card, the microphone permission, Taku Audio, or the Taku AI page holding "Allow assistant screenshots". */
  action: 'fal' | 'microphone' | 'audioSettings' | 'manageKey' | 'addKey' | 'screenshotSettings' | null;
};

/** Maps Live Talk error codes to short iOS-style pill toast copy + optional tap-to-fix target (Spec B 2.1/2.2). */
export function liveToastForError(
  error: string | null | undefined,
  setup?: 'fal' | null,
): LiveToastInfo | null {
  if (setup === 'fal') return {key: 'liveFalKeyMissing', action: 'fal'};
  if (!error) return null;
  switch (error) {
    case 'PERMISSION_DENIED':
    case 'MIC_PERMISSION_DENIED':
      return {key: 'liveErrPermission', action: 'microphone'};
    // Neither is a missing permission (TAKU-587): sending the user to grant it led them astray.
    case 'FOREGROUND_REQUIRED':
      return {key: 'liveErrForeground', action: null};
    case 'RESOURCE_BUSY':
      return {key: 'liveErrBusy', action: null};
    case 'PROVIDER_QUOTA_EXHAUSTED':
      return {key: 'liveErrQuota', action: 'audioSettings'};
    case 'PROVIDER_BILLING':
      return {key: 'liveErrBilling', action: 'audioSettings'};
    case 'PROVIDER_AUTH_FAILED':
      return {key: 'liveErrAuth', action: 'manageKey'};
    case 'PROVIDER_NOT_CONFIGURED':
    case 'PROVIDER_REMOVED':
      return {key: 'liveErrNotConfigured', action: 'addKey'};
    case 'PROVIDER_REJECTED':
      return {key: 'liveErrRejected', action: 'audioSettings'};
    case 'PROVIDER_RATE_LIMITED':
      return {key: 'liveErrRateLimited', action: null};
    case 'CONNECT_TIMEOUT':
      return {key: 'liveErrTimeout', action: null};
    case 'NETWORK_FAILED':
    case 'PROVIDER_DISCONNECTED':
    case 'SESSION_EXPIRED':
      return {key: 'liveErrNetwork', action: null};
    case 'DEVICE_LOCKED':
      return {key: 'liveErrLocked', action: null};
    case 'SCREEN_SHARE_DISABLED':
    case 'SCREENSHOTS_OFF':
      return {key: 'liveScreenShareDisabled', action: 'screenshotSettings'};
    case 'VIDEO_UNSUPPORTED':
      return {key: 'liveVideoUnavailable', action: null};
    default:
      return {key: 'liveFailed', action: null};
  }
}

/** Returns whether a LiveTalkState represents a screen-share error toast worth surfacing. */
export function liveVideoErrorToast(state: LiveTalkState | null | undefined): LiveToastInfo | null {
  const video = state?.video;
  if (!video) return null;
  const isError = video.phase === 'error' || (video.source === 'none' && !!video.reason);
  if (!isError || !video.reason) return null;
  if (video.reason === 'PERMISSION_DENIED') return {key: 'liveVideoPermissionDenied', action: null};
  if (video.reason === 'SCREEN_SHARE_DISABLED' || video.reason === 'SCREENSHOTS_OFF') {
    return {key: 'liveScreenShareDisabled', action: 'screenshotSettings'};
  }
  return {key: 'liveVideoFailed', action: null};
}

/** Resolve the failed session, not the provider selected after it ended. */
export function liveProviderTarget(provider?: string | null) {
  switch (provider) {
    case 'moss-live': return {name: 'MOSS-Live', key: 'moss'};
    case 'fal-grok': return {name: 'Grok Voice (fal)', key: 'fal'};
    case 'gemini-live': return {name: 'Gemini Live', key: 'gemini'};
    default: return null;
  }
}

/**
 * The native Keep Talking handoff seeds the first paint of the conversation the call opened in,
 * so its initial load shows the call instead of flashing the task page. It covers only that
 * load: it ends once that load settles, and as soon as navigation selects another conversation,
 * whose own load must not let the previous call take over the screen. The helpers take plain
 * values so the hook can call them during render.
 */
export type LiveHandoff = {sessionId: string; threadId: string | null; conversation: string; loaded: boolean};

/**
 * The handoff's next step for the current view: keep it, mark its first load as begun, or end
 * it. A handoff with a thread belongs to that thread, one without to the new chat it opened in.
 */
export function liveHandoffStep(bound: boolean, sameThread: boolean, sameConversation: boolean, loaded: boolean,
  loading: boolean): 'keep' | 'loaded' | 'end' {
  if (!(bound ? sameThread : sameConversation)) return 'end';
  if (loading) return loaded ? 'keep' : 'loaded';
  return loaded ? 'end' : 'keep';
}

/** Whether the call takes the whole screen: its own conversation, or the handoff's first load. */
export function liveFullscreen(active: boolean, entering: boolean, minimized: boolean) {
  return (active || entering) && !minimized;
}

/**
 * The fullscreen transcript: completed messages in the list and the in-progress caption under
 * it. [follow] changes whenever the rendered list does, including when a caption is finalized in
 * place with unchanged text (it moves from the caption into the list), so following the bottom
 * never depends on a later event.
 */
export function liveTranscriptView(transcript: LiveTranscriptEntry[]) {
  const last = transcript[transcript.length - 1];
  const partial = last && !last.final ? last : null;
  const history = partial ? transcript.slice(0, -1) : transcript;
  const shown = history[history.length - 1];
  return {partial, history, follow: `${history.length}:${shown?.role ?? ''}:${shown?.id ?? ''}:${shown?.text.length ?? 0}`};
}

/** Within this distance of the end the list follows new messages; further up, the reader keeps their place. */
export const LIVE_FOLLOW_THRESHOLD = 48;

export function followsBottom(contentHeight: number, offsetY: number, viewportHeight: number) {
  return contentHeight - (offsetY + viewportHeight) <= LIVE_FOLLOW_THRESHOLD;
}
