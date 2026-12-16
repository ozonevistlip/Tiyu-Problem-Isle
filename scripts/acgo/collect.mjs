import { chromium } from 'playwright-core'
import { collectionError, openLogin, profile, profileBusy, team } from './browser.mjs'
import { collectRecords } from './records.mjs'

import { openTeam, parseData } from './teams.mjs'
import { readFileSync } from 'node:fs'

const suffix = process.argv[2]
const [teamId, selection] = (suffix || '').split('~')
const day = process.argv[3]
const through = process.argv[4]
const target = process.argv[5]
const history = through !== undefined
const login = suffix === '--login'
const check = suffix === '--check'
const groupSelector = '[class*="MemberNode_title__"]'
const memberSelector = '[class*="members_tableBody__"]'
const pageSize = 10
let stage = '启动采集专用 Chrome'

async function accessError(page) {
  const text = await page.locator('body').innerText({ timeout: 3000 }).catch(() => '')
  if (/请先登录|登录已过期|登录后/.test(text) || (/登录/.test(text) && /验证码|注册/.test(text))) {
    return 'ACGO 登录已失效或尚未登录，请在采集服务所在机器完成登录，关闭专用窗口后重试'
  }
  if (/无权|没有权限|申请加入|加入该团队|暂未加入|加入团队/.test(text)) {
    return '当前 ACGO 账号未能访问团队分组，请确认已加入该团队并能查看成员'
  }
  return 'ACGO 成员页未显示分组，请检查页面加载情况或分组列表是否有变化'
}

async function groupMembers(page, groupId) {
  stage = '访问 ACGO 团队成员页'
  const info = await openTeam(page, teamId)
  stage = '读取 ACGO 分组'
  await page.locator(groupSelector).first().waitFor({ timeout: 20000 }).catch(async () => {
    throw Error(await accessError(page))
  })
  const fullTeam = groupId === 'all'
  const selectedGroup = info.groups.find(g => g.id === groupId)
  if (!fullTeam && !selectedGroup) throw Error('ACGO 分组已变化，请刷新团队并重新绑定')
  const groups = fullTeam ? page.locator('[class*="MemberTree_headTitle__"]')
    : page.locator(groupSelector)
  const matches = fullTeam ? [0] : (await groups.allTextContents()).flatMap((text, i) =>
    text.trim() === selectedGroup.name ? [i] : [])
  if (matches.length !== 1) throw Error('ACGO 分组名重复或已变更，请核对')
  const group = groups.nth(matches[0])
  const label = (await group.textContent()).trim()
  const heading = fullTeam && label.match(/^(.*?)\s*[(（](\d+)[)）]$/)
  if (fullTeam && !heading) throw Error('团队成员总数无法识别')
  const name = fullTeam ? heading[1].trim() : label
  stage = '读取 ACGO 分组人数'
  const node = group.locator('xpath=ancestor::*[contains(@class,"MemberNode_NodeHeadWrap__")][1]')
  const total = fullTeam ? Number(heading[2]) : Number((await node.locator('[class*="MemberNode_total__"]').innerText()).match(/\d+/)?.[0])
  if (!Number.isInteger(total)) throw Error('分组人数无法识别')
  const rows = page.locator(memberSelector)
  const ids = () => rows.locator('a[href*="/person/"]').evaluateAll(links => links.map(a => a.pathname).join(','))
  const selected = page.locator('[class*="members_title__"] > span').first()
  const alreadySelected = (await selected.textContent()).trim() === name
  if (!alreadySelected && total) await rows.first().waitFor()
  const before = await ids()
  const waitList = () => page.waitForResponse(r => r.request().method() !== 'OPTIONS' &&
    new URL(r.url()).pathname.endsWith('/api/team/' + teamId + '/group/teamUserList'))
  let response
  if (!fullTeam && total) {
    // Validate the returned IDs even when two teams use the same display name.
    if (alreadySelected) {
      await Promise.all([waitList(), page.locator('[class*="MemberTree_headTitle__"]').click()])
    }
    ;[response] = await Promise.all([waitList(), group.click()])
  } else if (!alreadySelected) await group.click()
  const members = new Map()
  let last = alreadySelected || (fullTeam && total <= pageSize) ? '' : before
  for (let offset = 0; offset < total; offset += pageSize) {
    stage = '读取分组成员第 ' + (offset / pageSize + 1) + ' 页'
    if (offset) {
      const pager = page.locator('[class*="members_pagination__"]')
      const next = pager.getByText(String(offset / pageSize + 1), { exact: true }).first()
      if (fullTeam) await next.click()
      else [response] = await Promise.all([waitList(), next.click()])
    }
    const expected = Math.min(pageSize, total - offset)
    await page.waitForFunction(({ selector, last, expected, name }) => {
      const header = document.querySelector('[class*="members_title__"] > span')
      const links = [...document.querySelectorAll(selector + ' a[href*="/person/"]')]
      return header?.textContent.trim() === name && links.length === expected &&
        links.map(a => a.pathname).join(',') !== last
    }, { selector: memberSelector, last, expected, name }, { timeout: 15000 })
    if (!fullTeam) {
      const data = parseData(await response.text())
      const visible = await ids()
      if (data.totalCount !== total || data.list.length !== expected ||
          data.list.some((m, i) => String(m.groupId) !== groupId ||
            visible.split(',')[i].replace(/\/$/, '') !== '/person/' + m.userId)) {
        throw Error('ACGO 返回的成员与绑定分组不一致')
      }
    }
    last = await ids()
    for (const row of await rows.all()) {
      const link = row.locator('a[href*="/person/"]')
      const id = (await link.getAttribute('href'))?.match(/\/person\/(\d+)\/?$/)?.[1]
      if (!id || members.has(id)) throw Error('分组分页发生变化，请稍后重试')
      const nickname = (await link.innerText()).trim()
      const remark = (await row.locator('[class*="members_nameClo__"]').innerText()).trim()
      members.set(id, { id, nickname, remark: remark === '-' ? '' : remark })
    }
  }
  if (members.size !== total) throw Error('ACGO 分组成员未读取完整')
  return { groupId, name, members: [...members.values()] }
}

async function collect() {
  if (login) return openLogin()
  const inspect = selection === 'inspect'
  if (history && (!/^(?:roster|all|[1-9]\d{0,23})$/.test(target) || !/^\d{4}-\d{2}-\d{2}$/.test(through)
      || !(Date.parse(through) >= Date.parse(day)) || new Date(through).toISOString().slice(0, 10) !== through)) {
    throw Error('历史抓取参数无效')
  }
  if (!login && !check && !inspect && (!/^\d{4}-\d{2}-\d{2}$/.test(day) || !Number.isFinite(Date.parse(day)) ||
      new Date(day).toISOString().slice(0, 10) !== day)) throw Error('请输入统计日期 YYYY-MM-DD')
  if (profileBusy()) throw Object.assign(Error('Chrome profile busy'), { code: 'EBUSY' })
  const browser = await chromium.launchPersistentContext(profile, {
    ...(process.env.ACGO_CHROME ? { executablePath: process.env.ACGO_CHROME } : { channel: 'chrome' }),
    headless: true, chromiumSandbox: process.platform === 'linux',
    locale: 'zh-CN', timezoneId: 'Asia/Shanghai', viewport: { width: 1500, height: 960 }
  })
  try {
    const page = browser.pages()[0] || await browser.newPage()
    page.setDefaultTimeout(15000)
    page.setDefaultNavigationTimeout(30000)
    if (check) {
      if (!process.env.ACGO_CHECK_TEAM_ID) throw Error('请设置 ACGO_CHECK_TEAM_ID 为要检查的团队 ID')
      stage = '检查 ACGO 团队登录状态'
      await page.goto(team, { waitUntil: 'domcontentloaded' })
      await page.locator(groupSelector).first().waitFor({ timeout: 15000 }).catch(async () => {
        throw Error(await accessError(page))
      })
      console.log(JSON.stringify({ status: 'ready', groups: await page.locator(groupSelector).count() }))
      return
    }
    if (inspect) {
      console.log(JSON.stringify(await openTeam(page, teamId)))
      return
    }
    const cache = JSON.parse(readFileSync(0, 'utf8') || '{}')
    if (history) {
      const group = await groupMembers(page, selection)
      const selected = target === 'all' ? group.members : group.members.filter(m => m.id === target)
      console.log(JSON.stringify({ roster: group.members }))
      if (target !== 'roster') {
        if (!selected.length) throw Error('当前成员列表中没有要抓取的账号，请刷新名单')
        await collectRecords(page, teamId, selected, day, through, member => {
          console.log(JSON.stringify({ member }))
        }, undefined, cache)
      }
      console.log(JSON.stringify({ done: true }))
      return
    }
    // One full reconciliation supplies both the archive and the requested daily view.
    const today = new Intl.DateTimeFormat('sv-SE', { timeZone: 'Asia/Shanghai' }).format(new Date())
    const batch = []
    const unique = new Map()
    for (const groupId of selection.split(',')) {
      try {
        const group = await groupMembers(page, groupId)
        batch.push(group)
        for (const m of group.members) unique.set(m.id, m)
      } catch (error) {
        batch.push({ groupId, ...collectionError(error, stage) })
      }
    }
    const archive = new Map()
    await collectRecords(page, teamId, [...unique.values()], '1970-01-01', today, member => {
      archive.set(member.id, member)
    }, undefined, cache)
    for (const group of batch) {
      if (group.error) continue
      group.through = today
      group.archive = group.members.map(m => archive.get(m.id))
      for (const m of group.members) {
        const member = archive.get(m.id)
        const records = member.records.filter(r => r.day === day)
        const personal = member.personal == null ? null : records.filter(r => r.source !== '作业').length
        const team = member.team == null ? null : records.filter(r => r.source !== '个人').length
        const solved = new Set(records.map(r => r.question)).size
        Object.assign(m, { version: 2, personal, team, records, tried: solved, solved })
      }
    }
    console.log(JSON.stringify({ batch }))
  } finally {
    await browser.close()
  }
}

collect().catch(error => {
  if (check) {
    const failure = error.message.match(/net::ERR_[A-Z_]+|ProcessSingleton|SingletonLock|profile in use|user data directory is already in use|Executable doesn't exist|spawn [\w.]+ E\w+|browserType\.launchPersistentContext|page\.goto|page\.locator|Target page, context or browser has been closed/gi)
    if (failure) console.error([...new Set(failure)].join(' '))
  }
  console.log(JSON.stringify(collectionError(error, stage)))
  process.exitCode = 1
})
