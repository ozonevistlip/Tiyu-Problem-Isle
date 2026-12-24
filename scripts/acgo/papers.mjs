import { pace, hit, checkStop, startDay } from './incremental.mjs'

const search = 'https://www.acgo.cn/practice/search'
const events = ['GESP', 'CSP-J/S']

export function scorePage(url, raw, member, event, page) {
  const params = new URL(url).searchParams
  const size = Number(params.get('pageSize'))
  if (params.get('userId') !== member.id || params.get('matchSourceId') !== event.id ||
      Number(params.get('page')) !== page || !Number.isSafeInteger(size) || size < 1) {
    throw Error('ACGO 做卷查询条件不一致')
  }
  const payload = JSON.parse(raw.replace(/("(?:userId|attendNo)"\s*:\s*)(\d{16,})(?=\s*[,}])/g, '$1"$2"'))
  const data = payload.data
  if (Number(payload.code) !== 200 || data?.totalCount == null) throw Error('ACGO 做卷查询失败，请检查登录状态')
  const total = Number(data.totalCount)
  const list = data.list ?? (total === 0 ? [] : null)
  if (!Number.isSafeInteger(total) || total < 0 || !Array.isArray(list) ||
      list.length !== Math.min(size, total - (page - 1) * size)) throw Error('ACGO 做卷分页数据不完整')
  const rows = list.map(row => {
    if (String(row.userId) !== member.id || row.matchSourceName !== event.title ||
        !row.attendNo || !row.submitTime || !row.paperTitle) throw Error('ACGO 试卷与所选学生或赛项不匹配')
    return {
      userId: member.id, nickName: row.nickName || member.nickname, matchSourceName: event.title,
      paperTitle: row.paperTitle, score: row.score ?? null, totalTime: row.totalTime ?? null,
      submitTime: row.submitTime, attendNo: String(row.attendNo)
    }
  })
  return { total, rows }
}

export function paperTime(value) {
  const text = String(value).trim().replaceAll('/', '-').replace('T', ' ')
  if (!/^\d{4}-\d{2}-\d{2} \d{2}:\d{2}(?::\d{2})?$/.test(text) ||
      !Number.isFinite(Date.parse(text.replace(' ', 'T') + '+08:00'))) throw Error('ACGO 交卷时间无法识别')
  return text
}

export async function readEvent(page, member, event, from = '1970-01-01', until = '9999-12-31') {
  await page.locator('[class*="search_matchSelect__"]').click()
  await page.locator('.selectOptions:visible li').filter({ hasText: new RegExp('^' + event.title + '$') }).first().click()
  const rows = []
  const seen = new Set()
  let total, last
  for (let index = 1; index === 1 || seen.size < total; index++) {
    await pace(page)
    const button = index === 1 ? page.locator('[class*="search_searchBtn__"]')
      : page.locator('[class*="paginationWrap__"]').getByText(String(index), { exact: true }).first()
    const [response] = await Promise.all([
      page.waitForResponse(r => r.request().method() === 'GET' &&
        new URL(r.url()).pathname.endsWith('/acgoMatch/v1/practice/matchScore')),
      button.click()
    ])
    if (!response.ok()) throw Error('ACGO 做卷查询失败，请检查登录状态')
    const result = scorePage(response.url(), await response.text(), member, event, index)
    if (total != null && total !== result.total) throw Error('ACGO 做卷记录发生变化，请重试')
    total = result.total
    let older = false
    for (const row of result.rows) {
      if (seen.has(row.attendNo)) throw Error('ACGO 做卷记录分页重复，请重试')
      seen.add(row.attendNo)
      const time = paperTime(row.submitTime)
      if (last && time > last) throw Error('ACGO 交卷时间未按倒序排列')
      last = time
      const day = time.slice(0, 10)
      if (day < from) older = true
      else if (day <= until) rows.push(row)
    }
    if (older) break
  }
  return rows
}

export async function collectPapers(page, members, plan = {}) {
  const result = { papers: [], missing: [], completed: [], memberCount: members.length }
  const pending = []
  for (const member of members) {
    if (!/^[1-9]\d{0,23}$/.test(member.id)) throw Error('无效的 ACGO 学生 ID')
    const queries = []
    for (const title of events) {
      const from = plan.day ? startDay(plan, member.id, title) : '1970-01-01'
      if (from) queries.push({ title, from })
      else hit(page)
    }
    if (queries.length) pending.push({ member, queries })
  }
  if (!pending.length) return result
  try {
    await queryMembers(page, pending, result, plan.day)
    return result
  } catch (error) {
    checkStop(page)
    if (await page.locator('#login-sdk-dialog-wrapper').isVisible().catch(() => false)) {
      throw Error('ACGO 登录已失效，请在采集机器上重新登录后再查询试卷')
    }
    throw error
  }
}

async function queryMembers(page, pending, result, day) {
  await pace(page)
  const [menu] = await Promise.all([
    page.waitForResponse(r => r.request().method() === 'GET' &&
      new URL(r.url()).pathname.endsWith('/acgoMatch/v1/practice/matchSource/all')),
    page.goto(search, { waitUntil: 'domcontentloaded' })
  ])
  if (await page.locator('#login-sdk-dialog-wrapper').isVisible()) throw Error('ACGO 登录已失效')
  const options = (await menu.json()).data
  const targets = events.map(title => {
    const option = options?.find(item => item.matchSourceTitle === title)
    if (!option?.matchSourceId) throw Error('ACGO 未找到指定赛项，请核对查询页面')
    return { title, id: String(option.matchSourceId) }
  })
  for (const { member, queries } of pending) {
    await pace(page, 'member')
    const input = page.locator('[class*="search_userSelect__"] input')
    await input.click()
    await pace(page)
    await input.fill(member.id)
    const option = page.locator('.fetch-select-options:visible li').filter({
      has: page.locator('[class*="search_id__"]').filter({ hasText: new RegExp('^ID:\\s*' + member.id + '$') })
    })
    if (!await option.first().waitFor({ timeout: 8000 }).then(() => true, () => false)) {
      result.missing.push(member.id)
      await input.blur()
      continue
    }
    await option.first().click()
    for (const { title, from } of queries) {
      try {
        const rows = await readEvent(page, member, targets.find(t => t.title === title), from, day)
        result.papers.push(...rows)
        result.completed.push({ id: member.id, title, from })
      } catch (error) {
        checkStop(page)
        if (await page.locator('#login-sdk-dialog-wrapper').isVisible()) throw error
        if (!result.missing.includes(member.id)) result.missing.push(member.id)
      }
    }
  }
  checkStop(page)
}
