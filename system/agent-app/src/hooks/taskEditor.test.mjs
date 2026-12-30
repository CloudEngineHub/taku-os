import test from 'node:test';
import assert from 'node:assert/strict';
import {createTaskEditor, UNDO_MS} from './taskEditor.ts';
import {editArchived, editThreads} from '../model/taskEdits.ts';

const deferred = () => { let resolve, reject; const promise = new Promise((yes, no) => { resolve = yes; reject = no; }); return {promise, resolve, reject}; };
const thread = (id, extra = {}) => ({id, title: id, pinnedToTop: false, updatedAt: 0, ...extra});

/** The broker's lists and an editor over them, its timers in the test's hands; [shown] and [put] are what the sidebar draws. */
function world(...threads) {
  const answers = [], timers = [];
  const state = {threads, archived: [], edits: {}, undoable: '', open: '', working: new Set(), sent: [], refusals: [], answers, timers,
    /** Set to a promise, the broker carries out what it took, answers a request, or says whether a Task is at work, only once that resolves. */
    busy: Promise.resolve(), answering: Promise.resolve(), asking: Promise.resolve(),
    shown: () => editThreads(state.threads, state.edits), ids: () => state.shown().map(row => row.id),
    put: () => editArchived(state.archived, state.edits).map(row => row.id),
    archive: id => state.editor.archive(state.shown().find(row => row.id === id)),
    /** Lets the running wait end. */
    elapse: async () => { for (const timer of timers.splice(0)) if (!timer.cancelled) timer.run(); await settle(); }};
  state.editor = createTaskEditor({
    pin: (id, pinned) => { const answer = deferred(); answers.push({id, pinned, ...answer}); return answer.promise; },
    submit: async (id, target) => { state.sent.push([id, target]); const {busy} = state; await state.answering; if (state.offline) throw new Error('offline'); return {done: busy}; },
    atWork: async id => { await state.asking; return state.working.has(id); },
    leave: id => { if (state.open === id) state.open = 'main'; },
    confirm: edits => { state.threads = editThreads(state.threads, edits); state.archived = editArchived(state.archived, edits); },
    publish: (edits, undoable) => { state.edits = edits; state.undoable = undoable; },
    refused: reason => state.refusals.push(reason),
    schedule: (run, ms) => { const timer = {run, ms, cancelled: false}; timers.push(timer); return timer; },
    cancel: timer => { timer.cancelled = true; },
  });
  return state;
}
const settle = async () => { for (let i = 0; i < 20; i++) await Promise.resolve(); };
const pinned = state => state.shown().filter(row => row.pinnedToTop).map(row => row.id);

test('a pin shows at once, stays while an older list comes in, and belongs to the list once saved', async () => {
  const state = world(thread('a'), thread('b'));
  const done = state.editor.pin('b', true);
  assert.deepEqual(pinned(state), ['b']);
  state.threads = [thread('b'), thread('a')];
  assert.deepEqual(pinned(state), ['b'], 'a listing from before the pin does not undo it');
  state.answers[0].resolve();
  await done;
  assert.deepEqual([pinned(state), state.edits, state.threads[0].pinnedToTop], [['b'], {}, true]);
});

test('a pin the broker could not save is taken back and reported', async () => {
  const state = world(thread('a'));
  const done = state.editor.pin('a', true);
  state.answers[0].reject(new Error('PIN_NOT_SAVED'));
  await assert.rejects(done, /PIN_NOT_SAVED/);
  assert.deepEqual([pinned(state), state.edits], [[], {}]);
});

test('the answer to an earlier pin does not lift off what the user did since', async () => {
  const state = world(thread('a'));
  const first = state.editor.pin('a', true), second = state.editor.pin('a', false);
  state.answers[0].resolve();
  await first;
  assert.deepEqual(pinned(state), [], 'it was unpinned after that');
  state.answers[1].resolve();
  await second;
  assert.deepEqual([pinned(state), state.edits], [[], {}]);
});

test('edits that change nothing keep the same list', () => {
  const rows = [thread('a')];
  assert.equal(editThreads(rows, {}), rows);
  assert.equal(editThreads(rows, {a: {kind: 'pin', pinned: false}, gone: {kind: 'pin', pinned: true}}), rows);
});

test('an archived Task is among the archived at once but goes to the broker only when the time to undo is over', async () => {
  const state = world(thread('a', {pinnedToTop: true}), thread('b'));
  state.archive('a');
  assert.deepEqual([state.ids(), state.put(), state.undoable, state.sent, state.timers[0].ms], [['b'], ['a'], 'a', [], UNDO_MS]);
  await state.elapse();
  assert.deepEqual([state.ids(), state.put(), state.undoable, state.sent, state.edits], [['b'], ['a'], '', [['a', 'archive']], {}]);
  assert.equal(state.archived[0].pinnedToTop, false, 'archiving ends the pin');
});

test('a Task keeps its place in both lists while the broker, which lists it nowhere, is still at it', async () => {
  const state = world(thread('a', {updatedAt: 2}), thread('b', {updatedAt: 1})), broker = deferred();
  state.archived = [thread('x', {updatedAt: 3}), thread('y', {updatedAt: 1})];
  state.busy = broker.promise;
  state.archive('a');
  await state.elapse();
  state.threads = [thread('b', {updatedAt: 1})];
  assert.deepEqual([state.sent.length, state.ids(), state.put()], [1, ['b'], ['x', 'a', 'y']]);
  broker.resolve(); await settle();
  assert.deepEqual([state.edits, state.archived.map(row => row.id)], [{}, ['x', 'a', 'y']]);
});

test('an archived Task goes back to its place among the others; a refused one stays archived', async () => {
  const state = world(thread('b', {updatedAt: 3}), thread('c', {updatedAt: 1}));
  state.archived = [thread('a', {updatedAt: 2})];
  state.offline = true;
  await assert.rejects(state.editor.restore(state.archived[0]), /offline/);
  assert.deepEqual([state.ids(), state.put(), state.edits], [['b', 'c'], ['a'], {}]);
  state.offline = false;
  const done = state.editor.restore(state.archived[0]);
  assert.deepEqual([state.ids(), state.put()], [['b', 'a', 'c'], []]);
  await done; await settle();
  assert.deepEqual([state.sent.at(-1), state.threads.map(row => row.id), state.archived, state.edits], [['a', 'restore'], ['b', 'a', 'c'], [], {}]);
});

test('restoring a Task whose archive still waits is undoing it; one the broker is still archiving is restored after that', async () => {
  const state = world(thread('a'), thread('b')), broker = deferred();
  state.archive('a');
  await state.editor.restore(thread('a'));
  assert.deepEqual([state.ids(), state.undoable, state.sent], [['a', 'b'], '', []]);
  state.archive('a');
  state.busy = broker.promise;
  await state.elapse();
  const done = state.editor.restore(thread('a'));
  await settle();
  assert.deepEqual([state.ids().sort(), state.put(), state.sent], [['a', 'b'], [], [['a', 'archive']]], 'back at once, and not sent while the broker would refuse it');
  broker.resolve(); await done; await settle();
  assert.deepEqual([state.sent.at(-1), state.ids().sort(), state.put(), state.edits], [['a', 'restore'], ['a', 'b'], [], {}]);
});

test('a Task restored in the moment its archive goes out stays: the archive does not follow the restore', async () => {
  const state = world(thread('a'), thread('b')), answer = deferred();
  state.asking = answer.promise;
  state.archive('a');
  await state.elapse();
  assert.deepEqual([state.undoable, state.sent], ['', []], 'no longer waiting, not sent yet');
  const done = state.editor.restore(thread('a'));
  await settle();
  assert.deepEqual([state.ids().sort(), state.put()], [['a', 'b'], []]);
  answer.resolve(); await done; await settle();
  assert.deepEqual([state.sent, state.ids().sort(), state.put(), state.edits, state.refusals], [[['a', 'restore']], ['a', 'b'], [], {}, []]);
});

test('archiving and restoring a Task wait for what was done to it before; other Tasks do not wait', async () => {
  const state = world(thread('a'), thread('b')), archiving = deferred(), restoring = deferred();
  state.busy = archiving.promise;
  state.archive('a');
  await state.elapse();
  const restored = state.editor.restore(thread('a'));
  state.archive('a');
  await state.elapse();
  await state.editor.remove('b');
  assert.deepEqual(state.sent, [['a', 'archive'], ['b', 'delete']]);
  state.busy = restoring.promise;
  archiving.resolve(); await restored; await settle();
  assert.deepEqual(state.sent.slice(2), [['a', 'restore']]);
  state.busy = Promise.resolve();
  restoring.resolve(); await settle();
  assert.deepEqual([state.sent.slice(3), state.ids(), state.put(), state.edits], [[['a', 'archive']], [], ['a'], {}]);
});

test('a delete does not wait for the broker to finish an archive, nor for a restore that does: both give way to it', async () => {
  for (const restores of [false, true]) {
    const state = world(thread('a'), thread('b')), archiving = deferred(), deleting = deferred();
    state.busy = archiving.promise;
    state.archive('a');
    await state.elapse();
    const restored = restores && state.editor.restore(thread('a'));
    state.busy = deleting.promise;
    let taken = false;
    void state.editor.remove('a').then(() => { taken = true; });
    await settle();
    assert.deepEqual([taken, state.sent, state.ids(), state.put()], [true, [['a', 'archive'], ['a', 'delete']], ['b'], []]);
    // The archive's request ends with the deletion that took its place, seen a moment later than that.
    deleting.resolve(); await settle();
    archiving.resolve(); await restored; await settle();
    assert.deepEqual([state.sent.length, state.ids(), state.put(), state.archived, state.edits, state.refusals], [2, ['b'], [], [], {}, []]);
  }
});

test('a delete goes out once the broker has answered the request before it, whatever the answer', async () => {
  for (const offline of [false, true]) {
    const state = world(thread('a'), thread('b')), answer = deferred();
    state.answering = answer.promise;
    state.archive('a');
    await state.elapse();
    const deleted = state.editor.remove('a');
    await settle();
    assert.deepEqual(state.sent, [['a', 'archive']]);
    state.offline = offline;
    answer.resolve(); await deleted.catch(() => {}); await settle();
    assert.deepEqual([state.sent, state.ids()], [[['a', 'archive'], ['a', 'delete']], offline ? ['a', 'b'] : ['b']]);
  }
});

test('an archive whose Task is deleted while it is asked about does not follow the delete', async () => {
  const state = world(thread('a'), thread('b')), asked = deferred(), answer = deferred();
  state.asking = asked.promise;
  state.archive('a');
  await state.elapse();
  state.answering = answer.promise;
  const deleted = state.editor.remove('a');
  asked.resolve(); await settle();
  answer.resolve(); await deleted; await settle();
  assert.deepEqual([state.sent, state.ids(), state.put(), state.edits, state.refusals], [[['a', 'delete']], ['b'], [], {}, []]);
});

test('an archive that comes due while its Task is being deleted is dropped with it', async () => {
  const state = world(thread('a'), thread('b')), broker = deferred();
  state.busy = broker.promise;
  state.archive('a');
  const deleted = state.editor.remove('a');
  await state.elapse();
  broker.resolve(); await deleted; await settle();
  assert.deepEqual([state.sent, state.ids(), state.put(), state.edits], [[['a', 'delete']], ['b'], [], {}]);
});

test('deleting a Task whose archive still waits deletes it and nothing else', async () => {
  const state = world(thread('a'), thread('b'));
  state.archive('a');
  await state.editor.remove('a');
  await state.elapse();
  assert.deepEqual([state.ids(), state.put(), state.undoable, state.sent], [['b'], [], '', [['a', 'delete']]]);
});

test('undo brings the Task back to the list as it was, pin included, and nothing is sent; TAKU stays open', async () => {
  const state = world(thread('a', {pinnedToTop: true}), thread('b'));
  state.open = 'a';
  state.archive('a');
  assert.equal(state.open, 'main');
  state.editor.undoArchive();
  await state.elapse();
  assert.deepEqual([state.ids(), pinned(state), state.open, state.undoable, state.sent], [['a', 'b'], ['a'], 'main', '', []]);
});

test('archiving another Task sends the one before at once; the new one waits its own time', async () => {
  const state = world(thread('a'), thread('b'), thread('c'));
  state.archive('a');
  state.archive('b');
  await settle();
  assert.deepEqual([state.ids(), state.undoable, state.sent], [['c'], 'b', [['a', 'archive']]]);
  state.editor.undoArchive();
  await state.elapse();
  assert.deepEqual([state.ids(), state.sent.length], [['b', 'c'], 1], 'the first one is archived whatever happens to the second');
});

test('leaving sends the waiting archive once', async () => {
  const state = world(thread('a'));
  state.archive('a');
  await state.editor.settleArchive();
  await state.editor.settleArchive();
  await state.elapse();
  assert.deepEqual(state.sent, [['a', 'archive']]);
});

test('a Task that started working again is not archived but put back, and so is one the broker did not take', async () => {
  const state = world(thread('a'));
  state.working.add('a');
  state.archive('a');
  await state.elapse();
  assert.deepEqual([state.ids(), state.sent, state.refusals.splice(0)], [['a'], [], ['atWork']]);
  state.working.clear(); state.offline = true;
  state.archive('a');
  await state.elapse();
  assert.deepEqual([state.ids(), state.sent, state.refusals], [['a'], [['a', 'archive']], ['failed']]);
});

test('a deleted Task leaves once the broker took it; a refused one stays', async () => {
  const state = world(thread('a'), thread('b'));
  state.open = 'a'; state.offline = true;
  await assert.rejects(state.editor.remove('a'), /offline/);
  assert.deepEqual([state.ids(), state.open], [['a', 'b'], 'a']);
  state.offline = false;
  await state.editor.remove('a'); await settle();
  assert.deepEqual([state.ids(), state.open, state.edits], [['b'], 'main', {}]);
});
