import test from 'node:test'
import assert from 'node:assert/strict'
import { directory, openTeam, parseData, teamUrl } from './teams.mjs'
import { collectionError } from './browser.mjs'
import { collectRecords } from './records.mjs'

test('expired team session is detected before a redirect or a null tree is processed', async () => {
  for (const [status, code] of [[200,10001],[200,'10001'],[401,null]]) {
    const page = {
      goto: async () => {}, url: () => 'https://www.acgo.cn/',
      waitForResponse: async () => ({
        status: () => status, ok: () => status === 200,
        text: async () => JSON.stringify({code, data:null, message:'private'})
      })
    }
    await assert.rejects(openTeam(page,'123'), error => {
      const failure = collectionError(error, '访问团队')
      assert.equal(failure.code, 'LOGIN')
      assert.doesNotMatch(failure.error, /private|childrenList/)
      return true
    })
  }
})

test('missing team data and malformed trees do not imply login expiry', () => {
  assert.throws(() => parseData('{"code":403,"data":null}'), /访问权限/)
  assert.throws(() => directory({}, '1'), /分组列表格式异常/)
})

test('team links have a fixed origin and preserve long group IDs', () => {
  assert.throws(() => teamUrl('1/../2'))
  const tree = parseData('{"data":{"teamName":"Demo","memberCount":3,"childrenList":[{"groupName":"A","memberCount":3,"groupId":1234567890123456789}]}}')
  assert.equal(directory(tree, '1').groups[0].id, '1234567890123456789')
})

test('a cached team source is skipped and only new personal submissions are returned', async () => {
  const page = {
    goto(url) { this.current = url },
    url() { return this.current },
    waitForResponse() {
      return {ok:()=>true,text:()=>JSON.stringify({data:{totalCount:1,list:[
        {id:3,userId:5,questionId:7,status:1,createdAt:Date.parse('2026-12-15T16:00:00Z')/1000}
      ]}})}
    }
  }
  const members = [{id:'5'}]
  let teamCalls = 0
  const day = '2026-12-16'
  await collectRecords(page,'99',members,day,day,null,{
    homework: async () => { teamCalls++; throw Error('unexpected refetch') },
    knowledgeLookup:()=>async()=>{}
  },{day,progress:{'5':{personal:'2026-12-15',team:day}}})
  assert.equal(teamCalls,0)
  assert.equal(members[0].personalFrom,day)
  assert.equal(members[0].teamFrom,null)
  assert.deepEqual(members[0].records.map(r=>r.id),['3'])
})
