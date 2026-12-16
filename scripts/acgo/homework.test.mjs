import test from 'node:test'
import assert from 'node:assert/strict'
import { homework, homeworkAnswers } from './homework.mjs'

function mockPage(responses) {
  return {
    goto() {},
    waitForResponse(predicate) {
      const [path, data] = responses.shift()
      assert.ok(predicate({ url: () => 'https://www.acgo.cn/api/team/1/homework/' + path,
        request: () => ({ method: () => 'GET' }) }))
      return { ok: () => true, text: () => JSON.stringify({ data }) }
    },
    locator() {
      return { getByText: n => ({ first: () => ({ click: () => { this.page = n } }) }) }
    }
  }
}

test('ranking has 20 slots despite stale size and current, omits hidden accounts and isolates one member', async () => {
  const ranking = records => ({ records, total: 21, size: 10, current: 1 })
  const row = userId => ({ userInfo: { userId }, homeworkAnswerList: [{ questionId: 9, recordId: 55 }] })
  const page = mockPage([
    ['list', { total: 1, size: 20, current: 1, records: [{ homeworkId: 2, title: '循环练习', questionNum: 1 }] }],
    ['ranking/2', ranking([row(4)])],
    ['listQuestion', [{ questionId: 9, title: '求和' }]],
    ['ranking/2', ranking([row(5)])],
    ['questionAnswerRecord/list', [{ id: 55, userId: 0 }, { id: 56, userId: 0 }]],
    ['questionAnswerRecord/list', [{ id: 55, userId: 4 }]]
  ])
  const tasks = await homework(page, '1', [{ id: '5' }])
  assert.equal(page.page, '2')
  assert.equal(tasks.size, 1)
  const task = tasks.get('5')[0]
  assert.equal(task.homeworkTitle, '循环练习')
  assert.equal(task.question.title, '求和')
  assert.equal((await homeworkAnswers(page, '1', '5', task)).length, 2)
  await assert.rejects(homeworkAnswers(page, '1', '5', task), /不匹配/)
})
