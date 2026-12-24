import { pace } from './incremental.mjs'

export function teamUrl(id) {
  if (!/^[1-9]\d{0,23}$/.test(id)) throw Error('无效团队 ID')
  return 'https://www.acgo.cn/team/' + id + '/members'
}

export function parseData(raw) {
  const result = JSON.parse(raw.replace(/("(\w+Id|teamCode)"\s*:\s*)(\d{16,})/g, '$1"$3"'))
  // ACGO can return HTTP 200 with a login error and no team data.
  if (String(result?.code) === '10001' || String(result?.code) === '401') {
    throw Error('ACGO 登录已失效，请管理员在采集服务器重新登录后恢复采集')
  }
  if (result?.data == null) throw Error('ACGO 未返回团队数据，请检查采集账号的团队访问权限')
  return result.data
}

export function directory(tree, teamId) {
  if (!Array.isArray(tree?.childrenList)) throw Error('ACGO 团队分组列表格式异常，请检查采集服务')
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
  if (response.status() === 401) throw Error('ACGO 登录已失效，请管理员在采集服务器重新登录后恢复采集')
  if (!response.ok()) throw Error('ACGO 未能访问团队，请确认采集账号已加入')
  const tree = parseData(await response.text())
  if (new URL(page.url()).pathname.replace(/\/$/, '') !== new URL(url).pathname) {
    throw Error('ACGO 未能访问团队，请确认采集账号已加入')
  }
  return directory(tree, id)
}
