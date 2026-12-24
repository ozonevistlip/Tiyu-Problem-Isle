import test from 'node:test'
import assert from 'node:assert/strict'
import { collectPapers, scorePage } from './papers.mjs'

const member = { id: '9007199254740993123', nickname: '测试' }
const event = { id: '2', title: 'GESP' }
const url = 'https://gateway.acgo.cn/acgoMatch/v1/practice/matchScore?userId=' + member.id + '&matchSourceId=2&page=1&pageSize=20'
const raw = '{"code":200,"data":{"totalCount":1,"list":[{"userId":9007199254740993123,"matchSourceName":"GESP","paperTitle":"测试卷","score":0,"totalTime":"00:01:00","submitTime":"2026-01-02 12:00:00","attendNo":9007199254740993999}]}}'

test('keeps zero scores, exact IDs and the original submission timestamp', () => {
  const { rows } = scorePage(url, raw, member, event, 1)
  assert.deepEqual(rows, [{ userId: member.id, nickName: member.nickname, matchSourceName: 'GESP',
    paperTitle: '测试卷', score: 0, totalTime: '00:01:00', submitTime: '2026-01-02 12:00:00', attendNo: '9007199254740993999' }])
})
test('rejects stale pages, unrelated users, similar events, partial results and login errors', () => {
  for (const body of [raw.replace(member.id, '2'), raw.replace('GESP', 'GESP摸底测试卷'),
    raw.replace('Count":1', 'Count":2'), '{"code":401}']) {
    assert.throws(() => scorePage(url, body, member, event, 1))
  }
  assert.throws(() => scorePage(url, raw, member, event, 2))
  assert.throws(() => scorePage(url.replace('SourceId=2','SourceId=1'), raw, member, event, 1))
  assert.throws(() => scorePage(url.replace(member.id,'123'), raw, member, event, 1))
})
test('empty group and empty results do not invent attempts', async () => {
  assert.deepEqual(await collectPapers(null, []), { papers: [], memberCount: 0, missing: [], completed: [] })
  assert.deepEqual(scorePage(url, '{"code":200,"data":{"totalCount":0}}', member, event, 1), { total: 0, rows: [] })
})
