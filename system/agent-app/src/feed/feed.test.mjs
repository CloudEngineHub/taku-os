import test from 'node:test';
import assert from 'node:assert/strict';
import {existsSync, readFileSync} from 'node:fs';
import {fileURLToPath} from 'node:url';
import {ICONS} from './feedIcons.ts';
import {IMAGE_REFERENCE} from './imageReference.ts';
import {splitValue} from './value.ts';

const assetRoot = fileURLToPath(new URL('../../modules/taku-home/android/src/main/assets/feed/', import.meta.url));
const sample = JSON.parse(readFileSync(`${assetRoot}sample-feed.json`, 'utf8'));
const ID = /^[A-Za-z0-9._:-]{1,96}$/;
const SOURCES = new Set(['sample', 'agent', 'recommendation', 'system']);
const INTENTS = {'ask-taku': ['prompt'], 'open-app': ['package'], 'open-url': ['url'], dismiss: [], none: []};

function strings(node, found = []) {
  if (typeof node === 'string') found.push(node);
  else if (Array.isArray(node)) node.forEach(item => strings(item, found));
  else if (node && typeof node === 'object') Object.values(node).forEach(item => strings(item, found));
  return found;
}

test('image references are network images or bundled assets, never another URI scheme', () => {
  for (const image of ['https://example.com/diagram.svg?revision=2#view', 'https://example.com/photo.webp', 'asset:feed/icons/heart.svg']) assert.match(image, IMAGE_REFERENCE);
  for (const image of ['http://example.com/photo.png', 'http://192.168.1.20:8080/photo.png', 'http://printer.local/diagram.svg', 'data:image/png;base64,AAAA', 'file:///tmp/photo.png', 'javascript:alert(1)', 'asset:feed/../photo.png']) assert.doesNotMatch(image, IMAGE_REFERENCE);
});

for (const card of sample.cards) {
  test(`${card.id} follows taku.feed-card/1`, () => {
    assert.equal(card.schema, 'taku.feed-card/1');
    assert.match(card.id, ID);
    assert.ok(SOURCES.has(card.source.id), 'source.id');
    assert.ok(card.source.app, 'source.app');
    assert.ok(['full', 'half'].includes(card.layout.span));
    assert.ok(['card', 'control'].includes(card.layout.surface));
    assert.equal(typeof card.rank, 'number');
    assert.ok(Number.isInteger(card.createdAt) && new Date(card.createdAt).toISOString().startsWith('2026-10-29'), 'createdAt on 2026-10-29');
    assert.ok(card.expiresAt === null || Number.isInteger(card.expiresAt));
    assert.equal(typeof card.pinned, 'boolean');
    assert.ok(card.summary?.trim(), 'summary');
    const {pin} = card;
    assert.ok(pin.label ? pin.label.length <= 24 : !!pin.value, 'pin.label, or a value instead');
    assert.ok(!pin.detail || pin.detail.length <= 32);
    assert.ok(!pin.value || pin.value.length <= 12);
    if (pin.icon.kind === 'image') assert.ok(['circle', 'rounded'].includes(pin.icon.shape ?? 'circle'));
    else { assert.equal(pin.icon.kind, 'pixel'); assert.ok(pin.icon.glyph); }
    if (pin.trailing) assert.ok(card.actions[pin.trailing.actionId], 'pin.trailing.actionId names an action');
    for (const [id, action] of Object.entries(card.actions)) {
      const fields = INTENTS[action.intent.type];
      assert.ok(fields, `${id}: intent type ${action.intent.type}`);
      for (const field of fields) assert.ok(action.intent[field], `${id}: intent.${field}`);
      if (action.intent.type === 'open-url') assert.match(action.intent.url, /^https:\/\//);
    }
    assert.equal(card.ui.catalog, 'taku-nsh-1');
  });

  test(`${card.id} body carries a valid taku-nsh-1 project reference`, () => {
    const project = card.ui.project;
    assert.ok(project && typeof project === 'object', 'ui.project');
    assert.equal(project.presentationRef, `feed:${card.id}`);
    assert.ok(typeof project.projectId === 'string' && project.projectId.length > 0, 'projectId');
    assert.ok(Number.isInteger(project.projectRevision) && project.projectRevision >= 1, 'projectRevision');
    assert.ok(typeof project.artifactKey === 'string' && project.artifactKey.length > 0, 'artifactKey');
  });

  test(`${card.id} asset references exist`, () => {
    for (const ref of strings(card).filter(value => value.startsWith('asset:'))) {
      assert.match(ref, /^asset:feed\/(?!.*\.\.)/, ref);
      assert.ok(existsSync(assetRoot + ref.slice('asset:feed/'.length)), `${ref} is bundled`);
    }
  });
}

test('named feed icons are bundled', () => {
  for (const path of Object.values(ICONS)) assert.ok(existsSync(assetRoot + path), path);
});

test('values split digits into display type and letters into units', () => {
  const show = text => splitValue(text).map(part => `${part.kind[0]}:${part.text}`).join(' ');
  assert.equal(show('23°'), 'n:23°');
  assert.equal(show('8h21m'), 'n:8 u:h n:21 u:m');
  assert.equal(show('31%'), 'n:31 u:%');
  assert.equal(show('$5.5'), 'n:$5.5');
  assert.equal(show('4 min'), 'n:4 u: min');
  assert.equal(show('-3.5°C'), 'n:-3.5° u:C');
  assert.equal(show(''), '');
});
