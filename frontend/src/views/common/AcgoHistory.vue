<template>
  <section v-loading="loading" class="history" :class="{ panel: !classId }">
    <div class="bar">
      <div>
        <h2>{{ classId ? '班级通过记录' : teamName + ' · 通过记录' }}</h2>
        <p v-if="data">截至抓取时 · 个人练习与团队作业仅统计已通过的提交，按提交编号合并去重</p>
      </div>
      <div v-if="!readOnly" class="actions">
        <el-button :disabled="locked" @click="start('roster')">刷新成员名单</el-button>
        <el-button type="primary" :disabled="locked" @click="start('all')">抓取{{ classId ? '全班' : '全团队' }}全部历史</el-button>
      </div>
    </div>
    <el-alert v-if="!readOnly && classId && !enabled" type="info" :closable="false" title="请先开启上方的班级抓取开关。已保存的通过记录仍可查看。" />
    <div v-if="job" class="job">
      <div class="bar">
        <strong>{{ targetLabel }} · {{ states[job.state] || job.state }}</strong>
        <span v-if="job.target !== 'roster' && job.total != null">已处理 {{ job.processed }} / {{ job.total }} 人 · 不完整 {{ job.incomplete }} 人</span>
        <span>{{ job.finishedAt ? '结束' : '提交' }}于 {{ time(job.finishedAt || job.startedAt) }}</span>
      </div>
      <el-progress v-if="running && job.total" :percentage="Math.round(job.processed * 100 / job.total)" :stroke-width="7" />
      <p v-if="running">任务在后台执行，可以离开页面。读取团队作业时，已处理人数会暂时保持为 0。</p>
      <p v-if="job.message" class="warning">{{ job.message }}</p>
    </div>
    <div class="bar">
      <strong>成员名单 · {{ data?.members.length ?? 0 }} 人</strong>
      <el-input v-model.trim="keyword" clearable placeholder="搜索备注、昵称或 ACGO ID" style="max-width: 270px" />
    </div>
    <p>首次抓取单人时，先刷新名单，再点击成员右侧的「抓取全部」。每行显示该成员最近保存的结果。</p>
    <el-table :data="filtered" row-key="id" max-height="580" :empty-text="keyword ? '没有匹配的成员' : '请刷新成员名单或直接抓取全员'">
      <el-table-column label="ACGO 成员" min-width="165">
        <template #default="{ row }">
          <strong>{{ display(row) }}</strong>
          <p>{{ row.remark ? row.nickname + ' · ' : '' }}ID {{ row.id }}</p>
        </template>
      </el-table-column>
      <el-table-column label="练习天数" width="96"><template #default="{ row }">{{ row.result?.activeDays ?? '—' }}</template></el-table-column>
      <el-table-column label="个人通过" width="96">
        <template #header><el-tooltip content="来自学生 ACGO 账号页的「练习记录」"><span>个人通过 ⓘ</span></el-tooltip></template>
        <template #default="{ row }">{{ row.result?.personal ?? (row.result ? '未读取' : '—') }}</template>
      </el-table-column>
      <el-table-column label="作业通过" width="96"><template #default="{ row }">{{ row.result?.team ?? (row.result ? '未读取' : '—') }}</template></el-table-column>
      <el-table-column label="合并通过" width="96"><template #default="{ row }">{{ row.result?.submissions ?? '—' }}</template></el-table-column>
      <el-table-column label="通过题数" width="96"><template #default="{ row }">{{ row.result?.solved ?? '—' }}</template></el-table-column>
      <el-table-column label="数据截至" width="140">
        <template #default="{ row }">{{ row.result?.through || '尚未抓取' }}</template>
      </el-table-column>
      <el-table-column label="操作" width="208" fixed="right">
        <template #default="{ row }">
          <el-button v-if="!readOnly" link type="primary" :disabled="locked" @click="start(row.id)">抓取全部</el-button>
          <el-button link :disabled="!row.result" @click="details(row)">题目与知识点</el-button>
        </template>
      </el-table-column>
    </el-table>
    <el-button v-if="unavailable" @click="load()">重新加载</el-button>
    <el-dialog v-model="visible" :title="selected ? display(selected) + ' · 题目与知识点' : '题目与知识点'" width="min(1120px, 94vw)" append-to-body>
      <AcgoTopics v-if="selected?.result && visible" :key="selected.id" :records="records" :reading="reading"
        :member-id="selected.id" :team-id="teamId" :caption="'全部历史 · ' + time(selected.result.capturedAt) + ' 更新'" />
    </el-dialog>
  </section>
</template>

<script setup lang="ts">
import { computed, onMounted, onUnmounted, ref } from 'vue'
import { ElMessageBox } from 'element-plus'
import AcgoTopics from './AcgoTopics.vue'
import type { Attempt } from './acgoAttempt'
import request from '@/utils/request'

interface Period { from: string; through: string }
interface Stats extends Period {
  capturedAt: string; activeDays: number; personal: number | null; team: number | null
  submissions: number; tried: number; solved: number
}
interface Member { id: string; nickname: string; remark: string; result?: Stats }
interface Job {
  target: string; state: string; startedAt: string; finishedAt?: string; total?: number
  processed: number; incomplete: number; message?: string
}
interface Overview { period: Period; members: Member[]; job?: Job }
const props = defineProps<{ classId?: number; readOnly?: boolean; enabled?: boolean; teamId?: string; teamName?: string }>()
const path = props.classId ? '/teacher/classes/' + props.classId + '/practice/history' : '/super-admin/acgo/' + props.teamId + '/history'
const states: Record<string, string> = { QUEUED: '排队中', RUNNING: '抓取中', SUCCESS: '已完成', PARTIAL: '部分完成', FAILED: '抓取失败' }
const data = ref<Overview>()
const job = computed(() => data.value?.job)
const running = computed(() => ['RUNNING', 'QUEUED'].includes(job.value?.state ?? ''))
const loading = ref(true), unavailable = ref(false), submitting = ref(false)
const locked = computed(() => !!props.classId && !props.enabled || running.value || submitting.value || !data.value || unavailable.value)
const keyword = ref('')
const filtered = computed(() => (data.value?.members ?? []).filter(m =>
  [m.nickname, m.remark, m.id].join(' ').toLowerCase().includes(keyword.value.toLowerCase())))
const display = (m: Member) => m.remark || m.nickname || m.id
const time = (value: string) => value.replace('T', ' ').slice(0, 19)
const targetLabel = computed(() => {
  const target = job.value?.target
  if (target === 'roster') return '刷新名单'
  if (target === 'all') return props.classId ? '全班' : '全团队'
  const m = data.value?.members.find(item => item.id === target)
  return m ? display(m) : '指定成员'
})
let timer: number | undefined
let disposed = false
async function load() {
  window.clearTimeout(timer)
  try {
    data.value = await request.get<Overview>(path)
    unavailable.value = false
    if (!disposed && running.value) timer = window.setTimeout(load, 4000)
  } catch { unavailable.value = true }
  finally { loading.value = false }
}
async function start(target: string) {
  if (locked.value) return
  submitting.value = true
  try {
    if (target === 'all') {
      await ElMessageBox.confirm('将读取当前' + (props.classId ? '班级' : '团队') + '所有成员的全部可见通过记录。任务可能耗时较长，期间其他采集任务会排队。', '抓取全员', { confirmButtonText: '开始抓取' })
    }
    await request.post<void>(path, { target })
    await load()
  } catch { /* Cancelled or error shown by request interceptor. */ }
  finally { submitting.value = false }
}

const selected = ref<Member>(), visible = ref(false), reading = ref(false)
const records = ref<Attempt[]>([])
async function details(member: Member) {
  selected.value = member
  records.value = []
  visible.value = true
  reading.value = true
  try {
    const result = await request.get<Attempt[]>(path + '/' + member.id)
    if (selected.value?.id === member.id) records.value = result
  } catch { visible.value = false }
  finally { if (selected.value?.id === member.id) reading.value = false }
}
onMounted(load)
onUnmounted(() => { disposed = true; window.clearTimeout(timer) })
</script>

<style scoped>
.history { display: grid; gap: 16px; grid-template-columns: minmax(0, 1fr); }
.bar, .actions { display: flex; flex-wrap: wrap; align-items: center; justify-content: space-between; gap: 12px; }
.actions :deep(.el-button) { margin: 0; }
h2 { font-size: 20px; margin: 0; }
p { font-size: 13px; margin: 4px 0; color: var(--text-muted); line-height: 1.6; }
.job { background: var(--el-fill-color-light); border-radius: 10px; padding: 14px; display: grid; gap: 10px; font-size: 13px; }
.warning { color: var(--el-color-warning-dark-2); }
</style>
