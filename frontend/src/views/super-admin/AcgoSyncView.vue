<template>
  <div class="page" v-loading="saving">
    <PageHeader title="ACGO 采集监控" subtitle="北京时间 00:00 同步练习，02:00 同步试卷。仅补齐尚未完成的日期与来源。">
      <template #actions>
        <el-button @click="load()">刷新</el-button>
        <el-button v-if="data" type="primary" @click="save(!data.settings.paused)">
          {{ data.settings.paused ? '恢复采集' : '暂停采集' }}
        </el-button>
      </template>
    </PageHeader>
    <template v-if="data">
      <el-alert v-if="data.settings.paused || cooling" type="warning" :closable="false"
        :title="data.settings.reason || '已暂停新任务，正在运行的任务会继续完成'"
        :description="cooling ? '最早恢复时间 ' + time(data.settings.resumeAt) : ''" />
      <p v-if="data.roster">今日同步名单共 {{ data.roster.memberships }} 人次，按 ACGO ID 去重后为 {{ data.roster.students }} 人。</p>
      <div class="metrics">
        <div v-for="entry in metrics" :key="entry[0]" class="panel">
          <span>{{ entry[0] }}</span><strong>{{ data.totals[entry[1]] ?? 0 }}</strong>
        </div>
      </div>
      <div class="panel block">
        <h3>访问间隔</h3>
        <el-form inline label-position="top">
          <el-form-item label="页面查询间隔（毫秒）"><el-input-number v-model="form.intervalMs" :min="2000" :max="10000" :step="500" /></el-form-item>
          <el-form-item label="学生间隔（毫秒）"><el-input-number v-model="form.memberMs" :min="3000" :max="30000" :step="500" /></el-form-item>
          <el-form-item label="每 20 人休息（秒）"><el-input-number v-model="form.restSeconds" :min="30" :max="300" :step="5" /></el-form-item>
          <el-form-item label="下个任务生效"><el-button type="primary" plain @click="save(data.settings.paused, true)">保存间隔</el-button></el-form-item>
        </el-form>
        <small>站点请求统计采集页向 ACGO 发出的请求。页面查询按采集操作计数，包含分页和学生搜索。缓存命中按复用的数据项计数。暂停后不再启动新任务。</small>
      </div>
      <div class="panel block">
        <h3>班级同步情况</h3>
        <el-table :data="data.classes" max-height="320" empty-text="尚未绑定班级">
          <el-table-column label="班级" prop="className" min-width="145" />
          <el-table-column label="名单人数" prop="memberCount" width="100" />
          <el-table-column label="最近练习更新" min-width="178"><template #default="{row}">{{ row.practice ? time(row.practiceAt) : '未开启' }}</template></el-table-column>
          <el-table-column label="最近试卷更新" min-width="178"><template #default="{row}">{{ row.papers ? time(row.papersAt) : '未开启' }}</template></el-table-column>
          <el-table-column label="试卷异常" prop="paperError" min-width="160" />
        </el-table>
      </div>
      <div class="panel block" v-if="data.queue.length">
        <h3>练习任务队列</h3>
        <el-table :data="data.queue" max-height="240">
          <el-table-column label="班级" prop="className" />
          <el-table-column label="目标日期" prop="targetDay" />
          <el-table-column label="状态"><template #default="{row}">{{ states[row.state] || row.state }}</template></el-table-column>
          <el-table-column label="下次执行"><template #default="{row}">{{ time(row.nextAt) }}</template></el-table-column>
        </el-table>
      </div>
      <div class="panel block">
        <h3>最近 100 次采集</h3>
        <el-table :data="data.jobs" max-height="520" empty-text="暂无采集记录">
          <el-table-column label="班级 / 团队" min-width="140"><template #default="{row}">{{ row.className || row.scopeKey }}</template></el-table-column>
          <el-table-column label="任务" width="110"><template #default="{row}">{{ kinds[row.kind] || row.kind }}</template></el-table-column>
          <el-table-column label="目标日期" prop="targetDay" width="120" />
          <el-table-column label="状态" width="100"><template #default="{row}">{{ states[row.state] || row.state }}</template></el-table-column>
          <el-table-column label="请求" prop="requests" width="75" />
          <el-table-column label="查询" prop="pages" width="75" />
          <el-table-column label="复用" prop="hits" width="75" />
          <el-table-column label="写入" prop="additions" width="75" />
          <el-table-column label="开始时间" width="172"><template #default="{row}">{{ time(row.startedAt) }}</template></el-table-column>
          <el-table-column label="结束时间" width="172"><template #default="{row}">{{ time(row.finishedAt) }}</template></el-table-column>
          <el-table-column label="说明" prop="message" min-width="200" />
        </el-table>
      </div>
    </template>
  </div>
</template>

<script setup lang="ts">
import { computed, onMounted, onUnmounted, reactive, ref } from 'vue'
import { ElMessage } from 'element-plus'
import PageHeader from '@/components/PageHeader.vue'
import request from '@/utils/request'

interface Settings { paused: boolean; resumeAt?: string; reason?: string; intervalMs: number; memberMs: number; restSeconds: number }
interface Report { roster?: { memberships: number; students: number }; settings: Settings; totals: Record<string,number>; jobs: object[]; classes: object[]; queue: object[] }
const path = '/super-admin/acgo-sync'
const data = ref<Report>(), saving = ref(false)
const form = reactive({ intervalMs: 2500, memberMs: 4000, restSeconds: 45 })
const metrics = [['今日任务','jobs'],['站点请求','requests'],['页面查询','pages'],['缓存命中','hits'],['记录写入','additions'],['异常任务','failures']]
const states: Record<string,string> = { QUEUED:'排队中', RETRY:'等待重试', RUNNING:'采集中', SUCCESS:'已完成', PARTIAL:'部分缺失', FAILED:'失败', LOGIN:'登录失效', CONFIG:'配置异常', RATE:'限流' }
const kinds: Record<string,string> = { practice:'练习', papers:'试卷', history:'历史与名单', 'manual-paper':'手动查卷' }
const time = (value?: string) => value?.replace('T',' ').slice(0,19) || '—'
const cooling = computed(() => data.value?.settings.resumeAt && Date.parse(data.value.settings.resumeAt + '+08:00') > Date.now())
let timer: number | undefined
let generation = 0
async function load() {
  const id = ++generation
  window.clearTimeout(timer)
  try {
    const result = await request.get<Report>(path)
    if (id !== generation) return
    if (!data.value) {
      const { intervalMs, memberMs, restSeconds } = result.settings
      Object.assign(form, { intervalMs, memberMs, restSeconds })
    }
    data.value = result
    timer = window.setTimeout(load, 15000)
  } catch { /* manual reload remains available */ }
}
async function save(paused: boolean, edit = false) {
  if (saving.value || !data.value) return
  const { intervalMs, memberMs, restSeconds } = edit ? form : data.value.settings
  saving.value = true
  try {
    await request.put(path, { paused, intervalMs, memberMs, restSeconds })
    ElMessage.success('采集设置已更新')
    await load()
  } finally { saving.value = false }
}
onMounted(load)
onUnmounted(() => { generation++; window.clearTimeout(timer) })
</script>

<style scoped>
.metrics { display:grid; grid-template-columns:repeat(auto-fit,minmax(130px,1fr)); gap:12px; }
.block,.metrics .panel { padding:18px; }
.metrics strong { display:block; margin-top:8px; font-size:26px; }
small, .metrics span { color:var(--text-muted); }
h3 { margin:0 0 14px; }
</style>
