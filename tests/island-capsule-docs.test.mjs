import assert from 'node:assert/strict'
import {readFileSync} from 'node:fs'
import test from 'node:test'

const read = (path) => readFileSync(new URL(`../${path}`, import.meta.url), 'utf8').replace(/\s+/g, ' ')
const publisher = read('system/agent-app/modules/taku-home/android/src/main/java/org/agentos/agent/home/island/IslandPublisherService.kt')
const onlyAppBuilds = publisher.includes('if (state.buildingApp) payload.put("compact"')

test('the island documents promise a capsule only where Home publishes one', (t) => {
  if (!onlyAppBuilds) return t.skip('Home now publishes a capsule for other work too: describe that instead')
  const promises = [
    /tappable capsule/, /working capsule/, /compact status/, /in a capsule/, /compact capsule while/,
    /`compact` payload for running tasks/, /such as a completed Taku Agent reply/,
  ]
  for (const path of [
    'docs/dynamic-island-chat-handoff-spec.md',
    'system/assistant/assets/skills/taku-open-access/references/voice.md',
    'system/assistant/assets/skills/taku-island/SKILL.md',
  ]) {
    const text = read(path)
    assert.deepEqual(promises.filter((promise) => promise.test(text)).map(String), [], path)
  }
})
