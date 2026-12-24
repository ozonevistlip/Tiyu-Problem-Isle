import { pace, hit, checkStop } from './incremental.mjs'

const origin = 'https://www.acgo.cn'
function id(value) {
  if (!/^[1-9]\d*$/.test(String(value)) || typeof value === 'number' && !Number.isSafeInteger(value)) throw Error('无效作业编号')
  return String(value)
}

async function load(page, url, paths, index = 1) {
  await pace(page)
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

// ACGO stops updating the ranking after the statistics deadline. Keep its final
// snapshot only after a successful post-deadline read. A repair always bypasses it.
function version(item) {
  return JSON.stringify([item.endTime, item.updatedAt, item.title, item.questionNum, item.groupName,
    item.groups?.map(g => [g.groupId, g.groupName])])
}

export function stableAssignment(item, previous, day) {
  if (!previous || !day || item.allowLateSubmit || item.canSubmit || previous.version !== version(item)) return false
  const end = Number(item.endTime)
  const cutoff = Date.parse(day + 'T00:00:00+08:00') / 1000
  const checked = Date.parse(previous.checked + 'T00:00:00+08:00') / 1000
  return end > 1e9 && end < cutoff && end < checked
}

export async function homework(page, team, members, plan = {}) {
  const base = '/team/' + team + '/homework'
  const api = '/api' + base
  const memo = plan.homework ?? {}
  const tasks = new Map(members.map(m => [m.id, []]))
  const today = plan.today
  const sameRun = today && memo.date === today && !plan.repair
  let rows
  if (sameRun && memo.list) {
    rows = new Map(memo.list)
    hit(page)
  } else {
    rows = (await paged(page, base, api + '/list', null, r => r.homeworkId)).rows
  }
  const next = { date: today, list: [], rankings: {} }
  for (const [hw, assignment] of rows) {
    const { title, questionNum, endTime, allowLateSubmit, canSubmit, updatedAt, groupName, groups } = assignment
    next.list.push([hw, { title, questionNum, endTime, allowLateSubmit, canSubmit, updatedAt, groupName, groups }])
    let saved = memo.rankings?.[hw]
    const confirmedClosed = today && stableAssignment(assignment, saved, today)
    if (!plan.repair && saved && ((sameRun && saved.checked === today) ||
        confirmedClosed)) {
      hit(page)
    } else {
      const { rows: ranking, questions } = await paged(page,
        '/homework/' + hw + '?teamCode=' + team + '&tab=ranking', api + '/ranking/' + hw,
        api + '/listQuestion', r => r.userInfo.userId)
      if (!Array.isArray(questions) || questions.length !== Number(questionNum)) throw Error('缺少作业题目')
      const titles = questions.map(q => ({ questionId: id(q.questionId), title: q.title,
        questionCode: q.questionCode, knowledge: q.knowledge }))
      saved = { checked: today, version: version(assignment), questions: titles, answers: {} }
      for (const [user, row] of ranking) {
        saved.answers[user] = row.homeworkAnswerList.filter(a => a.recordId).map(a =>
          [id(a.questionId), id(a.recordId), a.submitCount ?? null, a.lastSubmitTime ?? null])
      }
    }
    next.rankings[hw] = saved
    const titles = new Map(saved.questions.map(q => [q.questionId, q]))
    for (const user of tasks.keys()) {
      for (const [qid, recordId, count, last] of saved.answers[user] ?? []) {
        const question = titles.get(qid)
        if (!question) throw Error('作业题目编号不匹配')
        const old = memo.rankings?.[hw]?.answers[user]?.find(a => a[0] === qid)
        const unchanged = old && old[1] === recordId && count != null && old[2] === count && last && old[3] === last
        tasks.get(user).push({ hw, homeworkTitle: title?.trim(), question, recordId,
          stable: !plan.repair && (confirmedClosed || (unchanged && Number(last) > 1e9 &&
            Number(last) < Date.parse(memo.rankings[hw].checked + 'T00:00:00+08:00') / 1000)),
          previousCheck: memo.rankings?.[hw]?.checked })
      }
    }
  }
  checkStop(page)
  plan.homework = next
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
