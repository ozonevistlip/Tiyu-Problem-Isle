import test from 'node:test'
import assert from 'node:assert/strict'
import { collectionError } from './browser.mjs'

test('Chrome profile contention is distinct from missing login or installation', () => {
  for (const reason of [
    { code: 'EBUSY' }, Error('ProcessSingleton'), Error('Opening in existing browser session.'),
    Error('browserType.launchPersistentContext: browser closed exitCode=21')
  ]) {
    const result = collectionError(reason, '启动')
    assert.equal(result.code, 'TRANSIENT')
    assert.match(result.error, /关闭该专用窗口/)
  }
  assert.equal(collectionError(Error('ACGO 登录已失效或尚未登录'), '登录').code, 'LOGIN')
  assert.equal(collectionError(Error("Executable doesn't exist"), '启动').code, 'CONFIG')
})

test('error reports name the stage without disclosing paths, page content or URLs', () => {
  const network = collectionError(Error('page.goto: net::ERR_CONNECTION_RESET at https://example.org/private'), '访问')
  assert.match(network.error, /ERR_CONNECTION_RESET/)
  assert.doesNotMatch(network.error, /private/)
  const timeout = collectionError(Error('Timeout 15000ms exceeded: private'), '读取分组成员第 2 页')
  assert.match(timeout.error, /第 2 页超时/)
  assert.doesNotMatch(timeout.error, /private/)
})
