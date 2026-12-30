import {callAgent} from './agent';

/** `restore` brings an archived conversation back into the list. */
export type RemovalTarget = 'archive' | 'delete' | 'restore';
export type RemovalReceipt = {
  threadId: string; requestId: string; target: RemovalTarget; accepted: boolean; completed: boolean;
  phase: string; targetReached: boolean; cleanedCount: number; resourceCount: number;
};

const ASK_EVERY_MS = 300, ASK_FOR_MS = 30_000;

const removals = (params: Record<string, unknown>) => callAgent<RemovalReceipt>('manageAssistant', {operation: 'sessions/removals', ...params});

/**
 * Archives, deletes or restores a conversation: the one path from this app into the broker's durable
 * removal records, which agents write through the same `sessions/removals`. `accepted` says the request
 * is on disk; the broker then hides the conversation from both lists until it has carried it out.
 */
export function submitRemoval(threadId: string, target: RemovalTarget): Promise<RemovalReceipt> {
  return removals({action: 'submit', threadId, target});
}

/**
 * Resolves once the broker has carried out [receipt]'s request, or a later one took its place. A
 * cleanup that keeps failing is retried by the broker for as long as it takes, but not waited for.
 */
export async function removalDone({threadId, requestId, completed}: RemovalReceipt): Promise<void> {
  const until = Date.now() + ASK_FOR_MS;
  while (!completed && Date.now() < until) {
    await new Promise(resolve => setTimeout(resolve, ASK_EVERY_MS));
    const now = await removals({action: 'get', threadId, requestId}).catch(() => null);
    completed = !!now && (now.completed || now.requestId !== requestId);
  }
}
