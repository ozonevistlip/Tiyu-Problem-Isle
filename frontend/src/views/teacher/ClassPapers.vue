<template>
  <section v-loading="loading" class="panel papers">
    <div class="toolbar">
      <div>
        <h3>学生做卷情况</h3>
        <p>首次同步 GESP 和 CSP-J/S 历史答卷。手动更新包含今天的交卷记录，自动采集统计至昨日。</p>
      </div>
      <el-button v-if="!readOnly && report?.bound" type="primary" :disabled="busy" @click="refresh('all')">
        更新全班记录
      </el-button>
    </div>
    <el-button v-if="failed" @click="load()">重新加载</el-button>
    <el-empty v-else-if="report && !report.bound" description="本班尚未关联已授权的 ACGO 分组" />
    <template v-else-if="report">
      <div class="schedule">
        <div>
          <strong>每天 02:00 自动采集（北京时间）</strong>
          <p>默认跟随本班的额外做题采集设置。单独调整后，仅影响做卷记录。错过凌晨 2 点的任务会在当天补采。</p>
        </div>
        <el-tag v-if="readOnly" :type="report.enabled ? 'success' : 'info'">{{ report.enabled ? '已开启' : '已关闭' }}</el-tag>
        <el-switch v-else :model-value="report.enabled" :loading="updating" :disabled="starting"
          aria-label="每天凌晨 2 点自动采集做卷记录" inline-prompt active-text="已开启" inactive-text="已关闭"
          @change="changeSchedule(Boolean($event))" />
      </div>
      <el-alert v-if="report.error" type="warning" :closable="false" :title="report.error"
        :description="snapshot ? '下方仍显示上次查询结果。' : undefined" />
      <el-alert v-if="report.running" type="info" :closable="false" title="正在等待采集服务或逐人查询，离开页面后任务会继续。" />
      <div v-if="!readOnly" class="filters">
        <el-select v-model="selectedId" clearable filterable placeholder="选择学生（昵称或 ID）" style="width:235px" :disabled="busy || !roster.length">
          <el-option v-for="m in roster" :key="m.id" :value="m.id" :label="[m.remark, m.nickname, m.id].filter(Boolean).join(' · ')" />
        </el-select>
        <el-button type="primary" plain :disabled="busy || !selectedId" @click="refresh('student')">更新所选学生</el-button>
        <el-date-picker v-model="repairDay" type="date" value-format="YYYY-MM-DD" placeholder="需要核对的日期" :disabled-date="future" :disabled="busy" />
        <el-button :disabled="!repairDay || busy" @click="refresh('repair')">{{ selectedId ? '核对该生指定日期' : '核对全班指定日期' }}</el-button>
      </div>
      <p v-if="!readOnly && !roster.length && !report.running">暂无可选学生，请先更新全班记录获取分组名单。</p>
      <template v-if="snapshot">
        <p>{{ snapshot.memberCount }} 名分组成员 · {{ snapshot.papers.length }} 份答卷 · 全班上次更新 {{ report.capturedAt?.replace('T', ' ') || '暂无' }}</p>
        <el-alert v-if="snapshot.missing.length" type="warning" :closable="false"
          :title="'以下 ACGO ID 的部分记录未能更新，已保留历史数据：' + snapshot.missing.join('、')" />
        <div class="filters">
          <el-input v-model.trim="keyword" clearable placeholder="用户昵称或 ACGO ID" style="width:230px" />
          <el-select v-model="event" clearable placeholder="全部赛项" style="width:150px">
            <el-option v-for="name in ['GESP', 'CSP-J/S']" :key="name" :value="name" :label="name" />
          </el-select>
          <el-date-picker v-model="range" type="daterange" value-format="YYYY-MM-DD" start-placeholder="起始日期"
            end-placeholder="结束日期" :shortcuts="shortcuts" style="max-width: 300px" />
          <el-button @click="range = null; keyword = event = ''">全部历史</el-button>
          <span>共 {{ filtered.length }} 份答卷</span>
        </div>
        <el-table :data="filtered.slice((page - 1) * size, page * size)" empty-text="暂无匹配的做卷记录">
          <el-table-column label="用户昵称" min-width="146">
            <template #default="{ row }">{{ row.nickName || '未设置昵称' }}<small>ID {{ row.userId }}</small></template>
          </el-table-column>
          <el-table-column prop="matchSourceName" label="赛项" width="100" />
          <el-table-column prop="paperTitle" label="已做试卷" min-width="210" />
          <el-table-column label="总分" width="82"><template #default="{ row }">{{ row.score ?? '—' }}</template></el-table-column>
          <el-table-column label="用时" min-width="108"><template #default="{ row }">{{ row.totalTime ?? '—' }}</template></el-table-column>
          <el-table-column prop="submitTime" label="交卷时间" width="178" />
          <el-table-column label="做题详情" width="96" fixed="right">
            <template #default="{ row }">
              <a :href="detailUrl(row)" target="_blank" rel="noopener noreferrer">查看</a>
            </template>
          </el-table-column>
        </el-table>
        <el-pagination v-if="filtered.length > size" v-model:current-page="page" :page-size="size"
          :total="filtered.length" layout="prev, pager, next" />
      </template>
      <el-empty v-else-if="!report.running && !report.error" description="暂无已保存的做卷记录" />
    </template>
  </section>
</template>

<script setup lang="ts">
import { computed, onMounted, onUnmounted, ref, watch } from 'vue'
import { ElMessage } from 'element-plus'
import request from '@/utils/request'

interface Paper {
  userId: string
  nickName: string
  matchSourceName: 'CSP-J/S' | 'GESP'
  paperTitle: string
  score: string | number | null
  totalTime: string | number | null
  submitTime: string
  attendNo: string
}
interface Member { id: string; nickname: string; remark?: string }
interface Report {
  bound: boolean
  enabled: boolean
  running: boolean
  error?: string
  capturedAt?: string
  roster?: Member[]
  snapshot?: { roster?: Member[]; memberCount: number; missing: string[]; papers: Paper[] }
}
const props = defineProps<{ classId: number; readOnly?: boolean }>()
const path = '/teacher/classes/' + props.classId + '/practice/papers'
const report = ref<Report>()
const snapshot = computed(() => report.value?.snapshot)
const keyword = ref(''), event = ref(''), page = ref(1), size = 20
const loading = ref(false), failed = ref(false), starting = ref(false)
const repairDay = ref<string>(), selectedId = ref<string>()
const roster = computed(() => report.value?.roster ?? snapshot.value?.roster ?? [])
watch(roster, members => {
  if (!members.some(m => m.id === selectedId.value)) selectedId.value = undefined
})
const range = ref<[string,string] | null>(null)
function shanghaiToday() {
  const day = new Intl.DateTimeFormat('sv-SE', { timeZone: 'Asia/Shanghai' }).format(new Date())
  return new Date(day + 'T00:00:00')
}
function future(date: Date) { return date >= shanghaiToday() }
const shortcuts = [1,7,30].map(n => ({
  text: n === 1 ? '昨日' : '最近 ' + n + ' 天',
  value: () => {
    const start = shanghaiToday(), end = shanghaiToday()
    start.setDate(start.getDate() - n)
    end.setDate(end.getDate() - 1)
    return [start,end]
  }
}))
const paperDate = (row: Paper) => row.submitTime.slice(0,10).split('/').join('-')
const filtered = computed(() => (snapshot.value?.papers ?? []).filter(row =>
  (!range.value || (paperDate(row) >= range.value[0] && paperDate(row) <= range.value[1])) &&
  (!event.value || row.matchSourceName === event.value) &&
  (!keyword.value || row.userId.includes(keyword.value) || row.nickName?.toLowerCase().includes(keyword.value.toLowerCase()))
).sort((a, b) => b.submitTime.localeCompare(a.submitTime)))
watch([keyword, event, range, () => report.value?.capturedAt], () => { page.value = 1 })
function detailUrl(row: Paper) {
  return 'https://www.acgo.cn/practice/search/' + encodeURIComponent(row.attendNo) + '?submitTime=' + encodeURIComponent(row.submitTime)
}
const updating = ref(false)
const busy = computed(() => starting.value || updating.value || report.value?.running)
let version = 0
let timer: number | undefined
let disposed = false
async function load(silent = false) {
  if (disposed) return
  window.clearTimeout(timer)
  const current = ++version
  loading.value = !silent
  try {
    const data = await request.get<Report>(path)
    if (disposed || current !== version) return
    report.value = data
    failed.value = false
    if (data.running || data.enabled) {
      timer = window.setTimeout(() => load(true), data.running ? 5000 : 60000)
    }
  } catch { if (current === version) failed.value = true }
  finally { if (current === version) loading.value = false }
}
async function changeSchedule(enabled: boolean) {
  if (props.readOnly || updating.value) return
  updating.value = true
  try {
    await request.put<void>(path + '/schedule', { enabled })
    ElMessage.success(enabled ? '已开启每日凌晨 2 点自动采集' : '已关闭做卷自动采集')
    await load(true)
  } catch { /* The interceptor displays the server error. */ }
  finally { updating.value = false }
}
async function refresh(scope: 'all' | 'student' | 'repair') {
  if (busy.value || props.readOnly) return
  const member = scope === 'all' ? undefined : selectedId.value || undefined
  const day = scope === 'repair' ? repairDay.value : undefined
  if ((scope === 'student' && !member) || (scope === 'repair' && !day)) return
  starting.value = true
  try {
    await request.post<void>(path, null, { params: { day, member } })
    ElMessage.success((member ? '所选学生' : '全班') + (day ? '核对任务已提交' : '做卷更新任务已提交'))
    await load(true)
  } catch { /* The request interceptor shows the server message. */ }
  finally { starting.value = false }
}
onMounted(() => load())
onUnmounted(() => { disposed = true; window.clearTimeout(timer) })
</script>

<style scoped>
.papers { padding: 22px; }
.schedule { padding: 14px 16px; border: 1px solid var(--border-color); border-radius: 10px; justify-content: space-between; }
.schedule p { margin: 4px 0 0; }
.toolbar, .schedule, .filters { display: flex; align-items: center; flex-wrap: wrap; gap: 12px; margin-bottom: 16px; }
.toolbar { justify-content: space-between; }
h3 { margin: 0; }
p, small, .filters span { color: var(--text-muted); font-size: 13px; }
p { line-height: 1.65; }
small { display: block; }
a { color: var(--color-primary); font-weight: 600; }
.el-pagination { margin-top: 16px; justify-content: flex-end; }
</style>
