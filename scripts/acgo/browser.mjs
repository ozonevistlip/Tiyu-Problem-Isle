import { homedir } from 'node:os'
import { join, resolve } from 'node:path'
import { existsSync, openSync, closeSync, readlinkSync } from 'node:fs'
import { spawn } from 'node:child_process'

import { teamUrl } from './teams.mjs'

// Optional default for interactive sign-in and the CLI health check only.
export const team = process.env.ACGO_CHECK_TEAM_ID ? teamUrl(process.env.ACGO_CHECK_TEAM_ID) : 'https://www.acgo.cn/team/'
export const profile = resolve(process.env.ACGO_PROFILE || join(homedir(), '.cppkid-acgo'))

// Probe only the Chrome lock. Do not delete or modify the profile or its lock.
export function profileBusy(directory = profile) {
  if (process.platform === 'win32') {
    try {
      closeSync(openSync(join(directory, 'lockfile'), 'r+'))
    } catch (error) {
      if (error.code === 'EBUSY') return true
      if (error.code !== 'ENOENT') throw error
    }
    return false
  }
  try {
    const target = readlinkSync(join(directory, 'SingletonLock'))
    const pid = Number(target.match(/-(\d+)$/)?.[1])
    if (!Number.isSafeInteger(pid) || pid <= 0) return false
    process.kill(pid, 0)
    return true
  } catch (error) {
    return error.code === 'EPERM'
  }
}

export function collectionError(error, stage) {
  if (error.code === 'RATE') return { error: error.message, code: error.code, retrySeconds: error.retrySeconds }
  const text = error.message || ''
  const network = text.match(/net::(ERR_[A-Z_]+)/)?.[1]
  let message
  let code = 'TRANSIENT'
  if (error.code === 'EBUSY' || /ProcessSingleton|SingletonLock|existing browser session|profile is already in use|exitCode=21\b|user data directory is already in use/i.test(text)) {
    message = '采集专用 Chrome 正在使用。请在登录后关闭该专用窗口，再点击「抓取所选日期」。日常 Chrome 无需关闭。'
  } else if (error.code === 'ENOENT' || /Executable doesn't exist|not found at|请安装 Chrome/.test(text)) {
    code = 'CONFIG'
    message = '找不到 Chrome，请在采集机器安装 Chrome 或修正 ACGO_CHROME 路径'
  } else if (['EPERM', 'EACCES'].includes(error.code)) {
    code = 'CONFIG'
    message = '采集服务缺少访问权限，请检查 Chrome 和专用配置目录的权限'
  } else if (network) {
    message = '访问 ACGO 失败（' + network + '），请检查采集机器的网络连接'
  } else if (/登录已失效/.test(text)) {
    code = 'LOGIN'
    message = text
  } else if (/未能访问团队|未找到尾号|多个同尾号/.test(text)) {
    code = 'CONFIG'
    message = text
  } else if (/Timeout/i.test(text)) {
    message = stage + '超时，请稍后重试'
  } else if (/^(?:ACGO |[\u4e00-\u9fff])/.test(text)) {
    message = text
  } else {
    message = stage + '失败，请在采集机器运行 npm run check --prefix scripts/acgo 排查'
  }
  return { code, error: message.slice(0, 240) }
}

// Manual sign-in only. No automation connection or credentials are passed to the browser.
export function openLogin() {
  const candidates = process.platform === 'win32'
    ? [process.env.ProgramFiles, process.env['ProgramFiles(x86)'], process.env.LOCALAPPDATA]
      .filter(Boolean).map(base => join(base, 'Google', 'Chrome', 'Application', 'chrome.exe'))
    : ['/usr/bin/google-chrome', '/usr/bin/google-chrome-stable', '/opt/google/chrome/chrome']
  const chrome = process.env.ACGO_CHROME || candidates.find(path => existsSync(path))
  if (!chrome) throw Error('请安装 Chrome 或设置 ACGO_CHROME')
  const child = spawn(chrome, ['--user-data-dir=' + profile, '--disable-background-mode', '--new-window', team], { stdio: 'ignore' })
  child.on('error', () => { console.error('Chrome 启动失败，请检查 ACGO_CHROME'); process.exitCode = 1 })
  child.on('spawn', () => console.log('请在 Chrome 中自行登录 ACGO，确认分组可见后关闭专用窗口，再运行 npm run check。'))
}
