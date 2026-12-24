import { pace, hit, checkStop } from './incremental.mjs'

export function tags(value) {
  if (!Array.isArray(value)) return []
  return [...new Set(value.map(k => typeof k === 'string' ? k : k?.knowledgeTitle)
    .filter(v => typeof v === 'string' && v.trim()).map(v => v.trim()))]
}

const normalize = s => s?.normalize('NFKC').trim().replace(/\s+/g, ' ')

export function matchQuestion(item, list, total) {
  const exact = list.find(q => String(q.questionId) === item.question)
  if (exact) return exact
  const matches = list.filter(q => normalize(q.title) === normalize(item.name))
  if (item.code) return matches.find(q => q.questionCode === item.code)
  if (list.length === total && matches.length === 1) return matches[0]
}

// Prefer the tags carried by the student's own record. A failed lookup must
// never discard a submission or turn a partial title match into a known topic.
export function knowledgeLookup(page, shared = {}) {
  const cache = new Map(Object.entries(shared))
  return async records => {
    for (const r of records) if (r.tags.length && !r.cached) cache.set(r.question, r.tags)
    for (const r of records) {
      if (cache.has(r.question)) hit(page)
      if (!cache.has(r.question) && r.name) {
        await pace(page)
        try {
          await page.goto('https://www.acgo.cn/problemset?pageSize=100&s=' +
            encodeURIComponent(r.code || r.name), { waitUntil: 'domcontentloaded' })
          const raw = await page.locator('script#__NEXT_DATA__').textContent({ timeout: 4000 })
          const { list, total } = JSON.parse(raw.replace(/("questionId"\s*:\s*)(\d{16,})/g, '$1"$2"')).props.pageProps.listData
          cache.set(r.question, tags(matchQuestion(r, list, total)?.knowledge))
        } catch { checkStop(page); cache.set(r.question, []) }
      }
      const found = cache.get(r.question)
      r.cached = found === shared[r.question] || !found?.length
      if (found?.length) r.tags = found
    }
  }
}
