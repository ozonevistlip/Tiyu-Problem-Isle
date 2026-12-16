import test from 'node:test'
import assert from 'node:assert/strict'
import { directory, parseData, teamUrl } from './teams.mjs'
import { collectRecords } from './records.mjs'

test('team links have a fixed origin and preserve long group IDs', () => {
  assert.throws(() => teamUrl('1/../2'))
  const tree = parseData('{"data":{"teamName":"Demo","memberCount":3,"childrenList":[{"groupName":"A","memberCount":3,"groupId":1234567890123456789}]}}')
  assert.equal(directory(tree, '1').groups[0].id, '1234567890123456789')
})

test('daily refresh reuses stable historical homework and preserves old personal results', async () => {
  const prior = { '5': [
    {id:'1',day:'2025-01-01',time:'10:00:00',question:'7',source:'个人',passed:true},
    {id:'2',day:'2025-01-02',time:'10:00:00',question:'9',source:'作业',homeworkId:'8',rankId:'2',passed:true}
  ] }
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
  await collectRecords(page,'99',members,'1970-01-01','2026-12-17',null,{
    homework:async()=>new Map([['5',[{hw:'8',homeworkTitle:'本周作业',question:{questionId:9},recordId:'2'}]]]),
    homeworkAnswers:async()=>{throw Error('unexpected refetch')},
    knowledgeLookup:()=>async()=>{}
  },{prior})
  const m = members[0]
  const hw = m.records.find(r => r.id === '2')
  assert.equal(hw.homeworkTitle, '本周作业')
  assert.equal(hw.teamId, '99')
  assert.deepEqual([m.personal,m.team,m.solved,m.records.length],[2,1,2,3])
})
