import test from 'node:test'
import assert from 'node:assert/strict'
import { collectRecords as scan, summarize } from './records.mjs'

import { matchQuestion, tags } from './knowledge.mjs'

function collectRecords(page, team, members, from, through, emit) {
  return scan(page, team, members, from, through, emit, {
    homework: async () => new Map(members.map(m => [m.id, [{
      hw: '1', homeworkTitle: '周三练习', question: { questionId: 42, title: 'A' }, user: m.id
    }]])),
    homeworkAnswers: async (_, __, user) => (page.answers || []).filter(r => String(r.userId) === user),
    knowledgeLookup: () => async () => {}
  })
}

test('knowledge matching rejects ambiguous titles and incomplete search results', () => {
  const item = { question: '99', name: '求和' }
  const a = { questionId: 1, title: '求和', knowledge: [{ knowledgeTitle: '循环' }] }
  assert.equal(matchQuestion(item, [a], 2), undefined)
  assert.equal(matchQuestion(item, [a, { ...a, questionId: 2 }], 2), undefined)
  assert.deepEqual(tags(matchQuestion(item, [a], 1).knowledge), ['循环'])
})

test('missing and empty sources remain distinguishable', () => {
  assert.equal(summarize([], null).team, null)
  assert.equal(summarize(null, []).team, 0)
  assert.equal(summarize(null, []).personal, null)
})

test('exercise pagination uses the requested page when currentPage stays at one', async () => {
  const list = Array.from({ length: 21 }, (_, i) => ({
    id: 100 - i, createdAt: 1767225600 - i, userId: 7, questionId: 42, status: 1
  }))
  let index = 1
  const page = {
    goto(url) { this.current = url },
    url() { return this.current },
    locator() {
      return { getByText: label => ({ click: () => { this.clicked = label } }) }
    },
    waitForResponse() {
      const n = index++
      const data = { totalCount: n ? 21 : 0, currentPage: 1,
        list: n ? list.slice((n - 1) * 20, n * 20) : [] }
      return {
        ok: () => true, text: () => JSON.stringify({ data }),
        request: () => ({ url: () => 'https://www.acgo.cn/question-answer-record/page', postDataJSON: () => ({ page: n }) })
      }
    }
  }
  const members = [{ id: '7' }]
  await collectRecords(page, '123', members, '2026-01-01')
  assert.equal(page.clicked, '2')
  assert.equal(members[0].personal, 21)
})

test('merge personal and team submissions by ID for one Shanghai day and group', async () => {
  const midnight = Date.parse('2026-12-15T00:00:00+08:00') / 1000
  const attempt = (id, offset, status, userId = 7, questionId = 42) =>
    ({ id, userId, questionId, createdAt: midnight + offset, status })
  const responses = [
    ['/question-answer-record/page', [
      attempt(10, 86399, 1), attempt(7, 50, 2, 7, 48), attempt(6, -1, 1)
    ]]
  ]
  const page = {
    answers: [attempt(11, 86400, 1), attempt(10, 86399, 1), attempt(9, 60, 1, 8), attempt(8, 0, 2)],
    waitForResponse(predicate) {
      const [path, list] = responses.shift()
      assert.ok(predicate({ url: () => 'https://www.acgo.cn' + path, request: () => ({ method: () => 'POST' }) }))
      return { ok: () => true, text: () => JSON.stringify({ data: { totalCount: list.length, list } }) }
    },
    goto(url) { this.current = url },
    url() { return this.current }
  }
  const members = [{ id: '7' }]
  await collectRecords(page, '123', members, '2026-12-15')
  const { personal, team, records, tried, solved } = members[0]
  assert.deepEqual([personal, team, records.length, tried, solved], [1, 1, 1, 1, 1])
  assert.deepEqual(records.map(r => r.time), ['23:59:59'])
  assert.equal(records[0].source, '个人及作业')
  assert.equal(records[0].homeworkTitle, '周三练习')
  assert.equal(records[0].teamId, '123')
  assert.equal(records[0].homeworkId, '1')
})

test('yearly scan shares one team scan, isolates members, and uses inclusive Shanghai dates', async () => {
  const start = Date.parse('2025-12-16T00:00:00+08:00') / 1000
  const end = Date.parse('2026-12-16T00:00:00+08:00') / 1000
  const attempt = (id, userId, createdAt) => ({ id, userId, createdAt, status: 1, questionId: 42 })
  const responses = [
    [attempt(5, 7, end - 1), attempt(1, 7, start - 10)],
    []
  ]
  const page = {
    answers: [attempt(6, 7, end), attempt(5, 7, end - 1), attempt(4, 8, start + 86400), attempt(3, 7, start), attempt(2, 8, start - 1)],
    waitForResponse() {
      const list = responses.shift()
      return { ok: () => true, text: () => JSON.stringify({ data: { totalCount: list.length, list } }) }
    },
    goto(url) { this.current = url },
    url() { return this.current }
  }
  const output = []
  await collectRecords(page, '123', [{ id: '7' }, { id: '8' }], '2025-12-16', '2026-12-15', m => output.push(m))
  assert.equal(responses.length, 0)
  assert.deepEqual(output.map(m => [m.id, m.personal, m.team, m.solved]), [['7', 1, 2, 1], ['8', 0, 1, 1]])
  assert.deepEqual(output[0].records.map(r => [r.day, r.source]), [['2026-12-15', '个人及作业'], ['2025-12-16', '作业']])
  assert.deepEqual(output[1].records.map(r => r.id), ['4'])
  await assert.rejects(collectRecords(page, '123', [{ id: '7' }], '2025-12-16', '2024-12-17'), /范围无效/)
})

test('personal submissions use the student exercise tab and reject redirected empty results', async () => {
  const id = '9007199254740993123'
  const visits = []
  const page = {
    waitForResponse() {
      return { ok: () => true, text: () => '{"data":{"totalCount":0,"list":[]}}' }
    },
    goto(url) { visits.push(url) },
    url() { return 'https://www.acgo.cn/person/8/exercise' }
  }
  const members = [{ id }]
  await collectRecords(page, '123', members, '2026-12-15')
  assert.equal(visits.at(-1), 'https://www.acgo.cn/person/' + id + '/exercise?status=0&page=1&pageSize=20')
  assert.equal(members[0].personal, null)
  assert.equal(members[0].team, 0)
})
