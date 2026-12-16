import { setTimeout as delay } from 'node:timers/promises'

const origin = 'https://www.acgo.cn'
function id(value) {
  if (!/^[1-9]\d*$/.test(String(value)) || typeof value === 'number' && !Number.isSafeInteger(value)) throw Error('无效作业编号')
  return String(value)
}

async function load(page, url, paths, index = 1) {
  await delay(400)
  const waits = paths.map(path => page.waitForResponse(r =>
    r.request().method() !== 'OPTIONS' && new URL(r.url()).pathname.endsWith(path)))
  const results = await Promise.all([...waits, index === 1
    ? page.goto(origin + url, { waitUntil: 'domcontentloaded' })
    : page.locator('[class*="index_pageList__"]:visible').getByText(String(index), { exact: true }).first().click()])
  return Promise.all(results.slice(0, paths.length).map(async r => {
    if (!r.ok()) throw Error('作业页面请求失败')
    return JSON.parse((await r.text()).replace(/("(?:id|\w+Id)"\s*:\s*)(\d{16,})/g, '$1"$2"')).data
  }))
}

async function paged(page, url, path, extra, key) {
  let questions, total, size
  const rows = new Map()
  for (let index = 1; ; index++) {
    const [d, q] = await load(page, url, extra && index === 1 ? [path, extra] : [path], index)
    if (index === 1) { total = d.total; size = extra ? 20 : d.size; questions = q }
    if (!Number.isSafeInteger(total) || total < 0 || d.total !== total || (!extra && d.current !== index) ||
        !Number.isInteger(d.size) || d.size < 1 || !Array.isArray(d.records) ||
        (!extra && size !== d.size) || d.records.length > total ||
        (!extra && d.records.length !== Math.min(size, total - rows.size))) throw Error('作业分页不完整')
    for (const row of d.records) {
      const k = id(key(row))
      if (rows.has(k)) throw Error('作业分页重复')
      rows.set(k, row)
    }
    // Ranking uses 20 slots including hidden rows. Metadata may always say size=10, current=1.
    if (index * size >= total) return { rows, questions }
  }
}

export async function homework(page, team, members) {
  const base = '/team/' + team + '/homework'
  const api = '/api' + base
  const { rows } = await paged(page, base, api + '/list', null, r => r.homeworkId)
  const tasks = new Map(members.map(m => [m.id, []]))
  for (const [hw, assignment] of rows) {
    const { rows: ranking, questions } = await paged(page,
      '/homework/' + hw + '?teamCode=' + team + '&tab=ranking', api + '/ranking/' + hw,
      api + '/listQuestion', r => r.userInfo.userId)
    if (!Array.isArray(questions) || questions.length !== Number(assignment.questionNum)) throw Error('缺少作业题目')
    const titles = new Map(questions.map(q => [id(q.questionId), q]))
    for (const [user, row] of ranking) {
      if (!tasks.has(user)) continue
      for (const a of row.homeworkAnswerList) {
        if (!a.recordId) continue
        const question = titles.get(id(a.questionId))
        if (!question) throw Error('作业题目编号不匹配')
        tasks.get(user).push({ hw, homeworkTitle: assignment.title?.trim(), question, recordId: id(a.recordId) })
      }
    }
  }
  return tasks
}

export async function homeworkAnswers(page, team, user, task) {
  const { hw, question, recordId } = task
  const url = '/submitRecord/homeworkRanking/' + id(question.questionId) +
    '?homeworkId=' + hw + '&teamCode=' + team + '&userId=' + user + '&questionType=7'
  const [answers] = await load(page, url, ['/api/team/' + team + '/homework/questionAnswerRecord/list'])
  // ACGO may mask the detail userId as 0. Bind the list to the student's ranking record.
  if (!Array.isArray(answers) || !answers.some(r => id(r.id) === recordId) ||
      answers.some(r => r.userId && String(r.userId) !== '0' && id(r.userId) !== user)) {
    throw Error('作业提交与排行不匹配')
  }
  return answers
}
