/**
 * Carries out what the user does to a Task in the sidebar: the change shows at once (model/taskEdits),
 * goes to the broker, and stays or is taken back by its answer. An archive waits a moment before it
 * goes, since the broker starts cleaning up as soon as it has it: until then it can be undone, and
 * an app that dies has archived nothing. Free of React.
 */
import type {RemovalTarget} from '../native/sessionRemovals.ts';
import type {ThreadSummary} from '../model/session.ts';
import type {TaskEdit, TaskEdits} from '../model/taskEdits.ts';

/** How long an archived Task can be taken back. */
export const UNDO_MS = 6000;
/** Why an archive that waited did not happen: its Task has started working again, or the broker did not take it. */
export type ArchiveRefusal = 'atWork' | 'failed';

export interface TaskEditorHost {
  /** Resolves once the broker saved it. */
  pin: (id: string, pinned: boolean) => Promise<unknown>;
  /** Resolves once the broker durably took the request, which it then carries out; [done] follows it to the end and never rejects. */
  submit: (id: string, target: RemovalTarget) => Promise<{done: Promise<void>}>;
  /** Whether Taku is working in the Task right now. */
  atWork: (id: string) => Promise<boolean>;
  /** Shows TAKU in place of the Task when that is the open conversation. */
  leave: (id: string) => void;
  /** The broker carried [edits] out: they belong to the lists themselves now, which are then read again. */
  confirm: (edits: TaskEdits) => void;
  /** Called with every change of the edits still lying over the lists; [undoable] is the Task whose archive can be undone, '' for none. */
  publish: (edits: TaskEdits, undoable: string) => void;
  /** An archive that had waited did not happen: its Task is back in the list. */
  refused: (reason: ArchiveRefusal) => void;
  /** Timers, replaceable in tests. */
  schedule?: (run: () => void, ms: number) => unknown;
  cancel?: (handle: unknown) => void;
}

export interface TaskEditor {
  /** Rejects when the broker did not save it; the Task is then back where it was. */
  pin(id: string, pinned: boolean): Promise<void>;
  /** Moves the Task to the archived ones and archives it after [UNDO_MS]; the archive before it, if still waiting, goes now. */
  archive(task: ThreadSummary): void;
  /** Takes back the archive still waiting: its Task is in the list again. The open conversation stays the one it is. */
  undoArchive(): void;
  /** Sends the archive still waiting, if any, now. */
  settleArchive(): Promise<void>;
  /** Moves an archived Task back to the others; [done] once it can be used again. Rejects when the broker did not take the request; it then stays archived. */
  restore(task: ThreadSummary): Promise<{done: Promise<void>}>;
  /** Deletes the Task. Rejects when the broker did not take the request; the Task then stays. */
  remove(id: string): Promise<void>;
}

export function createTaskEditor(host: TaskEditorHost): TaskEditor {
  const schedule = host.schedule ?? ((run: () => void, ms: number) => setTimeout(run, ms));
  const cancel = host.cancel ?? ((handle: unknown) => clearTimeout(handle as ReturnType<typeof setTimeout>));
  let edits: TaskEdits = {}, waiting: {id: string; edit: TaskEdit; timer: unknown} | null = null;
  /**
   * The last request for each Task, until the broker has answered whether it takes it and until it is
   * done with it. Archiving and restoring one wait for the second: they take effect in the order the user
   * did them, and the broker takes no restore while it archives. Deleting it, which the user watches in
   * its dialog, waits only for the first: a deletion takes the place of whatever the broker is still at.
   */
  const unanswered = new Map<string, Promise<void>>(), underway = new Map<string, Promise<void>>();
  /** The Tasks whose deletion the broker took: nothing asked for one before it matters any more. */
  const deleted = new Set<string>();
  const publish = () => host.publish(edits, waiting?.id ?? '');
  const hold = (id: string, edit: TaskEdit): TaskEdit => {
    edits = {...edits, [id]: edit};
    return edit;
  };
  /** Lifts [edit] off, unless the user has done something else to that Task since. */
  const release = (id: string, edit: TaskEdit) => {
    if (edits[id] === edit) edits = Object.fromEntries(Object.entries(edits).filter(([other]) => other !== id));
    publish();
  };
  const until = (requests: Map<string, Promise<void>>, id: string, end: Promise<void>) => {
    requests.set(id, end);
    void end.then(() => { if (requests.get(id) === end) requests.delete(id); });
  };
  /** Sends a request; [taken] gives its edit once the broker took it. The broker lists the Task nowhere until it is done: the edit stands in for it. */
  const send = (id: string, target: RemovalTarget, taken: () => TaskEdit) => {
    const sent = host.submit(id, target).then(({done}) => {
      const edit = taken();
      return {done: done.then(() => {
        // The request a deletion took the place of ends with it, not carried out.
        if (target === 'delete' || !deleted.has(id)) host.confirm({[id]: edit});
        release(id, edit);
      })};
    });
    until(unanswered, id, sent.then(() => {}, () => {}));
    until(underway, id, sent.then(({done}) => done, () => {}));
    return sent;
  };
  const stopWaiting = () => {
    const archive = waiting;
    if (archive) cancel(archive.timer);
    waiting = null;
    return archive;
  };
  const settleArchive = async () => {
    const archive = stopWaiting();
    if (!archive) return;
    const {id, edit} = archive;
    publish();
    const wanted = () => edits[id] === edit;
    const refuse = (reason: ArchiveRefusal) => {
      if (!wanted()) return;
      release(id, edit);
      host.refused(reason);
    };
    try {
      while (underway.has(id)) await underway.get(id);
      const working = await host.atWork(id);
      // Its deletion may have gone out while it was asked.
      while (unanswered.has(id)) await unanswered.get(id);
      if (!wanted()) return;
      // The menu offers Archive for a Task at rest; one that has started again keeps running instead.
      if (working) refuse('atWork');
      else await send(id, 'archive', () => edit);
    } catch { refuse('failed'); }
  };
  const undoArchive = () => {
    const archive = stopWaiting();
    if (!archive) return;
    release(archive.id, archive.edit);
  };
  return {
    async pin(id, pinned) {
      const edit = hold(id, {kind: 'pin', pinned});
      publish();
      try {
        await host.pin(id, pinned);
        host.confirm({[id]: edit});
      } finally { release(id, edit); }
    },
    archive(task) {
      const {id} = task;
      void settleArchive();
      // Archiving ends the pin.
      const edit = hold(id, {kind: 'archive', thread: {...task, pinnedToTop: false}});
      waiting = {id, edit, timer: schedule(() => { void settleArchive(); }, UNDO_MS)};
      host.leave(id);
      publish();
    },
    undoArchive,
    settleArchive,
    async restore(task) {
      const {id} = task;
      if (waiting?.id === id) { undoArchive(); return {done: Promise.resolve()}; }
      const edit = hold(id, {kind: 'restore', thread: task});
      publish();
      try {
        while (underway.has(id)) await underway.get(id);
        return deleted.has(id) ? {done: Promise.resolve()} : await send(id, 'restore', () => edit);
      } catch (refused) {
        release(id, edit);
        throw refused;
      }
    },
    async remove(id) {
      while (unanswered.has(id)) await unanswered.get(id);
      await send(id, 'delete', () => {
        deleted.add(id);
        if (waiting?.id === id) stopWaiting();
        const edit = hold(id, {kind: 'delete'});
        publish();
        host.leave(id);
        return edit;
      });
    },
  };
}
