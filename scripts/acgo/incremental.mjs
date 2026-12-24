import { setTimeout as delay } from 'node:timers/promises'

const dayMs = 86400000

export function nextDay(day) {
  return new Date(Date.parse(day + 'T00:00:00Z') + dayMs).toISOString().slice(0, 10)
}

// null means this source already covers the requested day, including an empty result.
export function startDay(plan, id, source) {
  if (!plan?.day) throw Error('缺少增量采集日期')
  if (plan.member && plan.member !== id) return null
  if (plan.retry && !plan.retry[id]?.[source]) return null
  const through = plan.progress?.[id]?.[source]
  if (!through) return '1970-01-01'
  if (plan.repair && (!plan.member || plan.member === id)) return plan.day
  return through >= plan.day ? null : nextDay(through)
}

export function installPacing(page, settings = {}) {
  const bounded = (key, min, max, fallback) => Math.max(min, Math.min(max, Number(settings[key]) || fallback))
  const interval = bounded('intervalMs', 2000, 10000, 2500)
  const member = bounded('memberMs', 3000, 30000, 4000)
  const rest = bounded('restSeconds', 30, 300, 45) * 1000
  const stats = { requests: 0, pages: 0, hits: 0, members: 0 }
  let last = 0
  page.on('request', request => {
    if (/(^|\.)acgo\.cn$/.test(new URL(request.url()).hostname)) stats.requests++
  })
  page.on('response', response => {
    if (response.status() !== 429 || !/(^|\.)acgo\.cn$/.test(new URL(response.url()).hostname)) return
    const raw = response.headers()['retry-after']
    const seconds = Number.isFinite(Number(raw)) ? Number(raw) : (Date.parse(raw) - Date.now()) / 1000
    page.syncStop = Object.assign(Error('ACGO 限制访问频率，已暂停采集'), {
      code: 'RATE', retrySeconds: Math.max(3600, Math.ceil(seconds || 0))
    })
  })
  page.syncStats = stats
  page.pace = async type => {
    checkStop(page)
    const student = type === 'member'
    const pause = student && stats.members && stats.members % 20 === 0 ? rest : 0
    const wait = student ? member : interval
    await delay(Math.max(0, last + wait - Date.now(), pause))
    checkStop(page)
    if (await page.locator('#login-sdk-dialog-wrapper').isVisible()) throw (page.syncStop = Error('ACGO 登录已失效，请在采集机器重新登录'))
    last = Date.now()
    if (student) stats.members++
    else stats.pages++
  }
  return stats
}

export function checkStop(page) {
  if (page.syncStop) throw page.syncStop
}

export async function pace(page, type = 'page') {
  if (page.pace) await page.pace(type)
}

export function hit(page, n = 1) {
  if (page.syncStats) page.syncStats.hits += n
}
