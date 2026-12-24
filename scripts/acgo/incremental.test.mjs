import test from 'node:test'
import assert from 'node:assert/strict'
import { EventEmitter } from 'node:events'
import { installPacing, checkStop, startDay } from './incremental.mjs'
import { collectPapers, readEvent } from './papers.mjs'
import { collectRecords } from './records.mjs'
import { stableAssignment, homework } from './homework.mjs'

const day = '2026-12-20' // Sunday must not reset the cursor.
const yesterday = '2026-12-19'
const member = { id:'123',nickname:'demo' }
const plan = { day,progress:{123:{ personal:yesterday,team:day,GESP:day,'CSP-J/S':day }} }

test('manual paper update includes today only for the selected student, even with uncached classmates', () => {
  const manual = { ...plan, day: '2026-12-21', member: '123' }
  assert.equal(startDay(manual,'123','GESP'),manual.day)
  assert.equal(startDay(manual,'123','CSP-J/S'),manual.day)
  assert.equal(startDay(manual,'456','GESP'),null)
  assert.equal(startDay({...manual,member:'456'},'456','GESP'),'1970-01-01')
  assert.equal(startDay({...manual,member:undefined},'456','GESP'),'1970-01-01')
})

test('calendar gaps, Sunday, first sync and explicit repair use independent cursors', () => {
  assert.equal(startDay(plan,'123','personal'),day)
  assert.equal(startDay(plan,'123','team'),null)
  assert.equal(startDay(plan,'456','personal'),'1970-01-01')
  assert.equal(startDay({...plan,day:'2026-12-27'},'123','personal'),day)
  assert.equal(startDay({...plan,repair:true,member:'123'},'123','GESP'),day)
  assert.equal(startDay({...plan,repair:true,member:'123'},'456','GESP'),null)
  const retry = {...plan,repair:true,retry:{123:{team:true}}}
  assert.equal(startDay(retry,'123','personal'),null)
  assert.equal(startDay(retry,'123','team'),day)
})

test('exercise reads only first page of 100 rows after crossing midnight, skips cached team', async () => {
  let requests=0
  const start=Date.parse(day+'T00:00:00+08:00')/1000
  const list=Array.from({length:20},(_,i)=>({id:100-i,questionId:1,userId:123,status:1,
    createdAt:start+([86400,86399,0][i]??-i)}))
  const page={
    goto(url){this.href=url;requests++}, url(){return this.href},
    waitForResponse(){return {ok:()=>true,text:()=>JSON.stringify({data:{totalCount:100,list}})}}
  }
  const members=[{...member}]
  await collectRecords(page,'11',members,day,day,null,{homework:()=>assert.fail(),knowledgeLookup:()=>async()=>{}},plan)
  assert.equal(requests,1)
  assert.deepEqual(members[0].records.map(r=>r.time),['23:59:59','00:00:00'])
  const cached={day,progress:{123:{personal:day,team:day}}}
  await collectRecords(page,'11',members,day,day,null,{homework:()=>assert.fail(),knowledgeLookup:()=>async()=>{}},cached)
  assert.equal(requests,1)
})

test('paper paging ignores today, preserves zero scores and stops before older pages', async () => {
  let requests=0
  const button={first(){return this},filter(){return this},getByText(){return this},click(){}}
  const page={locator:()=>button,waitForResponse(){
    const index=++requests
    const dates=index===1 ? ['2026-12-21',day] : [day,yesterday]
    const list=dates.map((date,i)=>({userId:123,matchSourceName:'GESP',attendNo:index+'-'+i,
      paperTitle:'demo',totalTime:0,score:0,submitTime:date+' 00:00:00'}))
    return {ok:()=>true,url:()=>'https://www.acgo.cn/?userId=123&matchSourceId=2&pageSize=2&page='+index,
      text:()=>JSON.stringify({code:200,data:{totalCount:80,list}})}
  }}
  const rows=await readEvent(page,member,{id:'2',title:'GESP'},day,day)
  assert.equal(requests,2)
  assert.deepEqual(rows.map(r=>r.attendNo),['1-1','2-0'])
  const cached=await collectPapers(page,[member],plan)
  assert.deepEqual(cached.papers,[])
  assert.equal(requests,2)
})

test('only confirmed past non-submittable assignments can reuse rankings across days', async () => {
  const hw={endTime:Date.parse('2026-12-10')/1000,allowLateSubmit:false,canSubmit:false,updatedAt:42}
  const previous={version:JSON.stringify([hw.endTime,42,null,null,null,null]),checked:yesterday}
  assert.ok(stableAssignment(hw,previous,day))
  for (const change of [{allowLateSubmit:true},{updatedAt:43},{canSubmit:true},{endTime:undefined}])
    assert.equal(stableAssignment({...hw,...change},previous,day),false)
  const cache={today:day,homework:{date:day,list:[['9',hw]],rankings:{9:{...previous,checked:day,questions:[],answers:{}}}}}
  const page={syncStats:{hits:0}}
  await homework(page,'1',[member],cache)
  assert.equal(page.syncStats.hits,2)
})

test('rate limits stop the next operation and respect Retry-After', () => {
  const page=new EventEmitter()
  installPacing(page)
  page.emit('response',{status:()=>429,url:()=>'https://gateway.acgo.cn/test',headers:()=>({'retry-after':'7200'})})
  assert.throws(()=>checkStop(page),error=>error.code==='RATE' && error.retrySeconds===7200)
})
