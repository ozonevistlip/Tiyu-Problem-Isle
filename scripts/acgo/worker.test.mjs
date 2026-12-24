import test from 'node:test'
import assert from 'node:assert/strict'
import { once } from 'node:events'
import { createWorker } from './worker.mjs'

test('worker authenticates local requests, preserves suffix, and serializes Chrome access', async t => {
  const token = 'test-only-'.repeat(4)
  let release
  const first = new Promise(resolve => { release = resolve })
  let started
  const ready = new Promise(resolve => { started = resolve })
  const server = createWorker(token, async (suffix, day) => {
    started()
    await first
    return { name: '分组 ' + suffix, day, members: [] }
  })
  server.listen(0, '127.0.0.1')
  await once(server, 'listening')
  t.after(() => { release(); server.closeAllConnections(); server.close() })
  const url = 'http://127.0.0.1:' + server.address().port
  const path = '/collect/123~66/2026-12-15'
  const options = { method: 'POST', headers: { Authorization: 'Bearer ' + token } }
  assert.equal((await fetch(url + path, { method: 'POST' })).status, 401)
  assert.equal((await fetch(url + '/collect/66/2026-12-15', options)).status, 400)
  const result = fetch(url + path, options)
  await ready
  assert.equal((await (await fetch(url + '/health')).json()).busy, true)
  assert.equal((await fetch(url + path, options)).status, 409)
  release()
  assert.deepEqual(await (await result).json(), { name: '分组 123~66', day: '2026-12-15', members: [] })
  assert.equal((await fetch(url + '/papers/123~66', { method: 'POST' })).status, 401)
  assert.equal((await fetch(url + '/papers/123~all', options)).status, 400)
  assert.deepEqual(await (await fetch(url + '/papers/123~66', options)).json(),
    { name: '分组 123~66', day: 'papers', members: [] })
})

test('history endpoint streams roster and selected members, preserving long IDs', async t => {
  const token = 'test-only-'.repeat(4)
  const member = { id: '9007199254740993123' }
  const server = createWorker(token, async (scope, from, signal, history) => {
    assert.equal(scope, '123~all')
    assert.equal(from, '2025-12-16')
    assert.equal(history.through, '2026-12-15')
    history.emit({ roster: [member] })
    if (history.target === member.id || history.target === 'all') history.emit({ member })
    return { done: true }
  })
  server.listen(0, '127.0.0.1')
  await once(server, 'listening')
  t.after(() => { server.closeAllConnections(); server.close() })
  const url = 'http://127.0.0.1:' + server.address().port + '/history/123~all/2025-12-16/2026-12-15/'
  const options = { method: 'POST', headers: { Authorization: 'Bearer ' + token } }
  assert.equal((await fetch(url + 'all', { method: 'POST' })).status, 401)
  assert.equal((await fetch(url + 'invalid', options)).status, 400)
  for (const target of ['roster', 'all', member.id]) {
    const response = await fetch(url + target, options)
    const events = (await response.text()).trim().split('\n').map(s => JSON.parse(s))
    assert.deepEqual(events, [{ roster: [member] }, ...(target === 'roster' ? [] : [{ member }]), { done: true }])
  }
})
