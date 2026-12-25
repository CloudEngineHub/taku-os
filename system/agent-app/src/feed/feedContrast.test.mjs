import test from 'node:test';
import assert from 'node:assert/strict';
import {readableIconAsset} from './feedContrast.ts';
import {ICONS} from './feedIcons.ts';

test('bundled white glyphs remain visible on a light card (BUG-0064)', () => {
  // Every white icon that can be named has a dark variant for the light card.
  const white = Object.entries(ICONS).filter(([, file]) => /-white\.svg$/.test(file));
  assert.ok(white.length > 0);
  for (const [name, file] of white) {
    assert.equal(readableIconAsset(`asset:feed/${file}`), `asset:feed/${file.replace('-white', '-dark')}`, name);
  }
  for (const src of ['asset:feed/icons/heart.svg', 'https://example.com/photo.png', 'asset:feed/app/logo.svg']) {
    assert.equal(readableIconAsset(src), src, 'app artwork is not recoloured');
  }
});
