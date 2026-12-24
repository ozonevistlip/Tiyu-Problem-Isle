import { pace } from './incremental.mjs'

export function teamUrl(id) {
  if (!/^[1-9]\d{0,23}$/.test(id)) throw Error('无效团队 ID')
  return 'https://www.acgo.cn/team/' + id + '/members'
}

export function parseData(raw) {
  return JSON.parse(raw.replace(/("(\w+Id|teamCode)"\s*:\s*)(\d{16,})/g, '$1"$3"')).data
}

export function directory(tree, teamId) {
  const groups = []
  function add(node) {
    const id = String(node.groupId)
    const name = node.groupName?.trim()
    if (!/^\d{1,24}$/.test(id) || !name || groups.some(g => g.id === id)) throw Error('ACGO 分组信息不完整')
    groups.push({ id, name, count: node.memberCount })
    node.childrenList?.forEach(add)
  }
  tree.childrenList.forEach(add)
  if (!tree.teamName || !Number.isSafeInteger(tree.memberCount)) throw Error('ACGO 团队信息不完整')
  return { teamId, name: tree.teamName, count: tree.memberCount, groups }
}

export async function openTeam(page, id) {
  const url = teamUrl(id)
  await pace(page)
  const [response] = await Promise.all([
    page.waitForResponse(r => r.request().method() !== 'OPTIONS' &&
      new URL(r.url()).pathname.endsWith('/api/team/' + id + '/group/tree')),
    page.goto(url, { waitUntil: 'domcontentloaded' })
  ])
  if (!response.ok() || new URL(page.url()).pathname.replace(/\/$/, '') !== new URL(url).pathname) {
    throw Error('ACGO 未能访问团队，请确认采集账号已加入')
  }
  return directory(parseData(await response.text()), id)
}
