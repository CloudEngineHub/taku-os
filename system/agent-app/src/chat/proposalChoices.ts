import type {Language} from '../i18n';
import type {ProactiveTextKey} from '../i18n/proactive.ts';
import {taskMessage} from '../model/taskMessage.ts';
import type {GrantReach, ProposalView} from '../model/proactiveEvents.ts';

/** A yes the user can give, the widest first. */
export interface ProposalChoice {reach: GrantReach; label: ProactiveTextKey}

/**
 * The ways to say yes to a card, the same in the chat and over a Live call. Only a schedule can be
 * allowed from now on. One whose run stopped can be allowed again unless it already is: then what it
 * needs, such as signing in, is not the schedule's to grant.
 */
export function proposalChoices(view: ProposalView): ProposalChoice[] {
  const {phase, kind, binding} = view;
  if (phase === 'queued' || phase === 'running' || phase === 'failed') return [];
  const always: ProposalChoice[] = binding.cron && binding.authorization === 'proposal' ? [{reach: 'always', label: 'allowAlways'}] : [];
  if (kind === 'grant' || view.reason) return always;
  return [...always, {reach: 'once', label: binding.cron ? 'allowOnce' : 'confirm'}];
}

/** Why a run ended, in the user's language, with the detail the run recorded. */
export function proposalReason({reason}: Pick<ProposalView, 'reason'>, language: Language): string {
  if (!reason) return '';
  const message = taskMessage(language, reason.code, reason.message);
  return reason.detail && !message.includes(reason.detail) ? `${message}${language === 'zh' ? '' : ' '}${reason.detail}` : message;
}
