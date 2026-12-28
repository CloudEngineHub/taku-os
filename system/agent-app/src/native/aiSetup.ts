/**
 * Reopens a Taku Home setup page that onboarding let the user skip: Jev (Figma 1379:2556 "2-3")
 * or fal (1379:2782 "2-5"). Absent on web and in tests, where it reports `false`.
 */
import {requireOptionalNativeModule} from 'expo';

type TakuHomeSetup = {
  openAiSetup(service: string): string;
  canResumeSetup(): Promise<boolean>;
  resumeSetup(): Promise<boolean>;
};
const nativeModule = requireOptionalNativeModule<TakuHomeSetup>('TakuHome');

export type AiSetupService = 'agent' | 'jev' | 'fal';

export function openAiSetup(service: AiSetupService): boolean {
  if (service === 'agent') {
    if (!nativeModule) return false;
    void resumeSetup();
    return true;
  }
  try {
    const result: unknown = JSON.parse(nativeModule?.openAiSetup(service) ?? '{}');
    return typeof result === 'object' && result !== null && (result as {ok?: unknown}).ok === true;
  } catch { return false; }
}

export async function canResumeSetup(): Promise<boolean> {
  try { return await nativeModule?.canResumeSetup() ?? false; } catch { return false; }
}

export async function resumeSetup(): Promise<boolean> {
  try { return await nativeModule?.resumeSetup() ?? false; } catch { return false; }
}
