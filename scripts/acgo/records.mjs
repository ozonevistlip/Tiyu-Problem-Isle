import { homework, homeworkAnswers } from './homework.mjs'
import { tags, knowledgeLookup } from './knowledge.mjs'
import { setTimeout as delay } from 'node:timers/promises'

const origin = 'https://www.acgo.cn'
const size = 20

function key(value) {
  if (!/^\d+$/.test(String(value)) || (typeof value === 'number' && !Number.isSafeInteger(value))) {
    throw Error('无法识别 ACGO 记录编号')
  }
  return String(value)
}

// Only consume the response loaded by the visible page. Keep long numeric IDs lossless.
async function readPage(page, url, path, index) {
  await delay(650)
  const exercise = url.startsWith('/person/')
  const [response] = await Promise.all([
    page.waitForResponse(r => new URL(r.url()).pathname.endsWith(path) && r.request().method() !== 'OPTIONS'),
    // 通过练习记录页的分页控件逐页加载。
    exercise && index > 1
      ? page.locator('[class*="exercise_pagination__"]').getByText(String(index), { exact: true }).click()
      : page.goto(origin + url + '&page=' + index + '&pageSize=' + size, { waitUntil: 'domcontentloaded' })
  ])
  if (!response.ok()) throw Error('ACGO 页面读取失败')
  // 学生账号的「练习记录」可能在登录失效时被重定向，即使返回空列表也要核对账号。
  if (exercise) {
    const current = new URL(page.url())
    if (current.origin !== origin || current.pathname.replace(/\/$/, '') !== new URL(url, origin).pathname) {
      throw Error('未进入指定学生的 ACGO 练习记录页')
    }
  }
  const payload = JSON.parse((await response.text()).replace(/("(?:id|userId|questionId)"\s*:\s*)(\d{16,})(?=\s*[,}])/g, '$1"$2"'))
  const data = payload.data ?? payload
  const total = Number(data.totalCount)
  const rows = data.list ?? (total === 0 ? [] : null)
  // 练习记录的响应 currentPage 在后续页仍可能为 1。核对实际请求，
  // 再由 pages 和 inRange 校验跨页提交 ID 和时间顺序。
  let current = data.currentPage
  if (exercise && index > 1) {
    const request = response.request()
    current = new URL(request.url()).searchParams.get('page') ?? request.postDataJSON()?.page
    if (current == null) throw Error('无法确认练习记录请求页码')
  }
  if (!Number.isSafeInteger(total) || total < 0 || !Array.isArray(rows) ||
      rows.length !== Math.min(size, total - (index - 1) * size) ||
      (current != null && Number(current) !== index)) {
    throw Error('ACGO 分页数据不完整')
  }
  return { rows, total }
}

async function* pages(page, url, path, idField) {
  const seen = new Set()
  for (let i = 1; ; i++) {
    const { rows, total } = await readPage(page, url, path, i)
    for (const row of rows) {
      const id = key(row[idField])
      if (seen.has(id)) throw Error('ACGO 分页重复，请稍后重试')
      seen.add(id)
      yield row
    }
    if (seen.size >= total) return
  }
}

async function inRange(page, range, url, path, accept) {
  let last = Infinity
  for await (const row of pages(page, url, path, 'id')) {
    const time = Number(row.createdAt)
    if (!Number.isInteger(time) || time < 1e9 || time > 1e10 || time > last) {
      throw Error('ACGO 提交时间格式或排序变化')
    }
    if (time < range.start) break
    last = time
    if (time < range.end) accept(row)
  }
}

function record(row, question) {
  const status = Number(row.status)
  const local = new Date(Number(row.createdAt) * 1000 + 8 * 3600000).toISOString()
  return {
    id: key(row.id),
    questionType: String(row.questionType ?? 7),
    question: key(question.questionId),
    name: question.title || row.questionTitle || '', code: question.questionCode || '',
    tags: tags(question.knowledge),
    title: [question.questionCode, question.title || row.questionTitle].filter(Boolean).join(' · '),
    day: local.slice(0, 10), time: local.slice(11, 19),
    passed: status === 1 ? true : status === 2 ? false : null
  }
}

export function summarize(personal, team) {
  const unique = new Map()
  for (const item of personal ?? []) unique.set(item.id, { ...item, source: '个人' })
  for (const item of team ?? []) {
    const previous = unique.get(item.id)
    if (previous && previous.question !== item.question) throw Error('ACGO 提交编号冲突')
    unique.set(item.id, { ...item, ...previous, homeworkId: item.homeworkId, rankId: item.rankId,
      homeworkTitle: item.homeworkTitle, teamId: item.teamId,
      source: previous ? '个人及作业' : '作业' })
  }
  const records = [...unique.values()].sort((a, b) => b.day.localeCompare(a.day) || b.time.localeCompare(a.time))
  return {
    personal: personal?.length ?? null, team: team?.length ?? null, records,
    tried: new Set(records.map(r => r.question)).size,
    solved: new Set(records.filter(r => r.passed).map(r => r.question)).size
  }
}

export async function collectRecords(page, teamId, members, day, through = day, onMember, sources = { homework, homeworkAnswers, knowledgeLookup }, cache = {}) {
  if (!members.length) return
  const range = {
    start: Date.parse(day + 'T00:00:00+08:00') / 1000,
    end: Date.parse(through + 'T00:00:00+08:00') / 1000 + 86400
  }
  if (!(range.end > range.start && day >= '1970-01-01')) throw Error('统计日期范围无效')
  const tasks = await sources.homework(page, teamId, members).catch(() => null)
  const enrich = sources.knowledgeLookup(page, cache.tags)
  let missing = 0
  for (const member of members) {
    const prior = cache.prior?.[member.id]
    // Re-read three days to absorb late results. New members and periodic full scans have no prior.
    const cutoff = prior ? Math.max(range.start, range.end - 4 * 86400) : range.start
    const boundary = new Date(cutoff * 1000 + 8 * 3600000).toISOString().slice(0, 10)
    const personal = (prior || []).filter(r => r.day < boundary && r.source !== '作业')
      .map(r => ({ ...r, cached: true }))
    const url = '/person/' + key(member.id) + '/exercise?status=0'
    const complete = await inRange(page, { ...range, start: cutoff }, url, '/question-answer-record/page', row => {
      if (row.userId != null && key(row.userId) !== member.id) throw Error('ACGO 个人记录不匹配')
      if (Number(row.status) === 1) personal.push(record(row, row))
    }).then(() => true, () => false)
    const accepted = new Map()
    let teamComplete = !!tasks
    for (const task of tasks?.get(member.id) ?? []) {
      try {
        const saved = prior?.filter(r => r.homeworkId === task.hw && r.question === String(task.question.questionId))
        if (saved?.length && saved.every(r => r.rankId === task.recordId && r.day < boundary)) {
          for (const r of saved) accepted.set(r.id, {
            ...r, teamId, homeworkTitle: task.homeworkTitle || r.homeworkTitle, cached: true
          })
          continue
        }
        const answers = await sources.homeworkAnswers(page, teamId, member.id, task)
        for (const row of answers) {
          const time = Number(row.createdAt)
          if (!Number.isInteger(time) || time < 1e9 || time > 1e10) throw Error('无效作业提交时间')
          if (Number(row.status) !== 1 || time < range.start || time >= range.end) continue
          const item = record(row, task.question)
          accepted.set(item.id, {
            ...item, teamId, homeworkId: task.hw, homeworkTitle: task.homeworkTitle, rankId: task.recordId
          })
        }
      } catch { teamComplete = false }
    }
    if (!complete && !teamComplete) missing++
    const summary = summarize(complete ? personal : null, [...accepted.values()])
    if (!teamComplete) summary.team = null
    await enrich(summary.records)
    if (onMember) await onMember({ id: member.id, ...summary })
    else Object.assign(member, summary)
  }
  if (missing === members.length) throw Error('个人及团队记录均未读到，请检查 ACGO 登录、权限和页面格式')
}
