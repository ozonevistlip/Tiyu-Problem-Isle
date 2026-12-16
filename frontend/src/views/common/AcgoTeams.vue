<template>
  <section class="panel teams" v-loading="busy">
    <div class="line">
      <h2>{{ admin ? 'ACGO 团队管理' : '绑定 ACGO 团队' }}</h2>
      <el-button @click="load">刷新列表</el-button>
    </div>
    <template v-if="!admin">
      <p>先邀请{{ account ? '采集账号「' + account + '」' : '平台专用采集账号（使用平台提供的账号名）' }}加入团队，并允许查看成员、作业排行和提交记录。无需提供密码。</p>
      <form class="line" v-if="!challenge" @submit.prevent="begin">
        <el-input v-model.trim="link" clearable placeholder="粘贴 ACGO 团队链接，例如 https://www.acgo.cn/team/123456" />
        <el-button type="primary" native-type="submit" :disabled="!link || busy">获取验证分组名</el-button>
      </form>
      <div class="proof" v-else>
        <p>在 <a :href="'https://www.acgo.cn/team/' + challenge.teamId + '/members'" target="_blank" rel="noopener">ACGO 团队成员页 ↗</a> 新建以下名称的空分组，无需添加学生。请在 30 分钟内完成验证。</p>
        <div class="line">
          <strong>{{ challenge.groupName }}</strong>
          <div>
            <el-button @click="challenge = undefined">返回</el-button>
            <el-button type="primary" @click="connect">验证并绑定</el-button>
          </div>
        </div>
        <p>验证成功后可在 ACGO 删除这个空分组。已绑定的团队可供多个班级使用。</p>
      </div>
      <p>绑定后，回到 <router-link to="/teacher/classes">班级列表</router-link>，点击「关联分组」，再到班级详情的「学生额外做题情况」开启采集。</p>
    </template>
    <el-table :data="teams" empty-text="暂无绑定的团队">
      <el-table-column v-if="admin" label="绑定教师" min-width="140">
        <template #default="{row}">{{ row.teacher }} · #{{ row.teacherId }}</template>
      </el-table-column>
      <el-table-column label="团队" min-width="215">
        <template #default="{row}">
          <a :href="'https://www.acgo.cn/team/' + row.teamId + '/members'" target="_blank" rel="noopener">{{ row.name || row.teamId }}</a>
          <p v-if="row.name">{{ row.teamId }} · {{ row.count }} 人 · {{ row.groups.length }} 个分组</p>
        </template>
      </el-table-column>
      <el-table-column label="绑定状态" width="112">
        <template #default="{row}"><el-tag :type="row.state === 'APPROVED' ? 'success' : 'info'">{{ row.state === 'APPROVED' ? '已绑定' : '未绑定' }}</el-tag></template>
      </el-table-column>
      <el-table-column label="上次验证" min-width="155">
        <template #default="{row}">{{ row.verifiedAt || '待验证' }}</template>
      </el-table-column>
      <el-table-column label="操作" min-width="230">
        <template #default="{row}">
          <el-button v-if="admin || row.state === 'APPROVED'" link type="primary" @click="verify(row)">
            {{ admin ? '验证团队' : '刷新分组' }}
          </el-button>
          <template v-if="row.state === 'APPROVED'">
            <el-button v-if="admin" link type="primary" @click="selected = row.teamId">通过记录</el-button>
            <el-button link type="danger" @click="disconnect(row)">解除绑定</el-button>
          </template>
          <el-button v-else link type="primary" @click="retry(row)">重新绑定</el-button>
        </template>
      </el-table-column>
    </el-table>
  </section>
  <AcgoHistory v-if="admin && current" :key="current.teamId" :team-id="current.teamId" :team-name="current.name" />
</template>

<script setup lang="ts">
import { computed, onMounted, ref } from 'vue'
import { ElMessage, ElMessageBox } from 'element-plus'
import request from '@/utils/request'
import AcgoHistory from './AcgoHistory.vue'
interface Team { teacherId:string; teacher:string; teamId:string; state:string; name:string; verifiedAt:string }
const props = defineProps<{ admin?: boolean }>()
const admin = !!props.admin
const path = (admin ? '/super-admin' : '/teacher') + '/acgo/teams'
const teams = ref<Team[]>([]), account = ref(''), link = ref(''), busy = ref(false), selected = ref('')
interface Challenge { teamId:string; groupName:string }
const challenge = ref<Challenge>()
const current = computed(() => teams.value.find(t => t.state === 'APPROVED' && t.teamId === selected.value))
async function load() {
  const data = await request.get<{ teams:Team[]; account:string }>(path)
  teams.value = data.teams
  account.value = data.account
}
async function run(fn:()=>Promise<unknown>, message:string) {
  if (busy.value) return
  busy.value = true
  try { await fn(); await load(); ElMessage.success(message) }
  catch { /* request interceptor displays errors */ }
  finally { busy.value = false }
}
async function begin() {
  if (!link.value || busy.value) return
  busy.value = true
  try { challenge.value = await request.post<Challenge>(path, { link:link.value }) }
  catch { /* request interceptor displays errors */ }
  finally { busy.value = false }
}
function retry(row:Team) {
  link.value = 'https://www.acgo.cn/team/' + row.teamId
  return begin()
}
function connect() {
  const proof = challenge.value
  if (!proof) return
  return run(async () => {
    await request.post(path + '/' + proof.teamId + '/connect', null, { timeout:60000 })
    challenge.value = undefined
    link.value = ''
  }, '团队已绑定，可以删除 ACGO 的临时空分组')
}
function verify(row:Team) {
  return run(() => request.post(path + '/' + row.teamId + '/verify', null, {timeout:60000}), '已验证团队并刷新分组')
}
async function disconnect(row:Team) {
  const message = '将停止该教师在这个团队下的全部班级采集并解除分组关联，历史数据保留。'
  if (!await ElMessageBox.confirm(message, row.teacher + ' · ' + row.name, {confirmButtonText:'解除绑定',type:'warning'}).catch(() => false)) return
  return run(() => request.delete(path + '/' + row.teamId + (admin ? '/' + row.teacherId : '')), '已解除绑定')
}
onMounted(load)
</script>

<style scoped>
.proof { display:grid; gap:12px; background:var(--el-fill-color-light); padding:16px; border-radius:10px }
.proof strong { font:600 20px monospace; user-select:all; color:var(--el-color-primary) }
.proof .line { flex-wrap:wrap }
.teams { display:grid; gap:16px; grid-template-columns:minmax(0,1fr); margin-bottom:20px }
.line { display:flex; align-items:center; justify-content:space-between; gap:12px }
h2,p { margin:0 }
h2 { font-size:20px }
p { color:var(--text-muted); font-size:14px; line-height:1.7 }
a { color:var(--el-color-primary) }
@media(max-width:600px){ form.line { flex-direction:column; align-items:stretch } }
</style>
