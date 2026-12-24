<template>
  <section v-loading="loading" class="panel practice">
    <div v-if="!readOnly" class="bar">
      <div>
        <h3>是否抓取该班级刷题情况</h3>
        <p>首次开启补齐历史，之后每天北京时间 00:00 只同步昨日提交和缺失记录。</p>
      </div>
      <el-switch size="large" active-text="已开启" inactive-text="已关闭" inline-prompt
        aria-label="是否抓取该班级刷题情况" :model-value="report?.enabled ?? false"
        :disabled="!report?.suffix || busy" @change="toggle" />
    </div>
    <AcgoBinding v-if="!readOnly" :class-id="classId" @bound="teamId = $event" @saved="period = 'week'; load()" />
    <template v-if="report">
      <el-alert v-if="!report.suffix" :closable="false" type="info" show-icon
        :title="readOnly ? '本班尚未关联已授权的 ACGO 分组' : '请在班级管理的「ACGO 团队」中绑定团队，再选择分组。班级尾号仅用于推荐。'" />
      <template v-else>
        <el-radio-group v-model="period" aria-label="统计周期">
          <el-radio-button value="week" label="week">本期做题情况</el-radio-button>
          <el-radio-button value="day" label="day">按日查看</el-radio-button>
          <el-radio-button value="year" label="year">全部历史</el-radio-button>
        </el-radio-group>
        <AcgoHistory :read-only="readOnly" :team-id="teamId" v-if="period === 'year'" :class-id="classId" :enabled="report.enabled" />
        <AcgoWeek :read-only="readOnly" :team-id="teamId" v-else-if="period === 'week'" :key="report.suffix" :class-id="classId" />
        <template v-else>
        <div class="bar">
          <div>
            <strong>{{ report.snapshot?.groupName || '当前分组日报' }}</strong>
            <p v-if="report.snapshot">{{ members.length }} 名成员 · {{ report.snapshot.capturedAt.replace('T', ' ').slice(0, 19) }} 更新</p>
          </div>
          <div class="filters">
            <el-date-picker type="date" :model-value="report.day" value-format="YYYY-MM-DD"
              :clearable="false" :disabled-date="disableDate" :disabled="busy" @change="load" />
            <el-select v-if="!readOnly && members.length" v-model="repairId" clearable filterable placeholder="全班学生" style="width: 198px">
              <el-option v-for="m in members" :key="m.id" :value="m.id" :label="(m.remark || m.nickname || '学生') + ' · ' + m.id" />
            </el-select>
            <el-button v-if="!readOnly" type="primary" :disabled="busy || !report.enabled" :loading="!!report.runningDay" @click="refresh">
              {{ report.runningDay ? runLabel : '抓取所选日期' }}
            </el-button>
          </div>
        </div>
        <div v-if="report.run" class="run-status">
          <el-tag :type="report.run.state === 'SUCCESS' ? 'success' : report.runningDay ? 'primary' : 'warning'">{{ runLabel }}</el-tag>
          <span v-if="report.run.attempts">第 {{ report.run.attempts }} 次尝试</span>
          <span v-if="report.run.finishedAt">上次结束 {{ displayTime(report.run.finishedAt) }}</span>
          <span v-if="report.run.memberCount != null">完整 {{ report.run.completeCount }} 人 · 数据缺失 {{ report.run.memberCount - (report.run.completeCount ?? 0) }} 人</span>
          <span v-if="report.run.state === 'RETRY' && report.run.nextAt">预计 {{ displayTime(report.run.nextAt) }} 重试</span>
        </div>
        <el-alert v-if="report.lastError && !report.runningDay" type="warning" :title="report.lastError"
          :description="report.lastError.includes('请检查 Chrome 安装') ? '上次抓取未完成。如果采集专用 Chrome 仍开着，请确认登录后关闭该窗口，再点击「抓取所选日期」。平时使用的 Chrome 可以保留。' : undefined"
          show-icon :closable="false" />
        <template v-if="report.snapshot">
          <el-alert v-if="members.some(m => m.version !== 2)" type="warning" :closable="false"
            title="这是旧版日报，包含未通过提交和团队题库数据。重新抓取该日可更新为作业通过记录。" />
          <p>同一提交在两个来源中只计一次。通过题数按题目去重。展开行可查看详情，缺失来源显示为「未读取」。</p>
          <el-table :data="members" row-key="id" empty-text="该分组暂无成员">
            <el-table-column type="expand">
              <template #default="{ row }">
                <el-table :data="row.records" class="details" :empty-text="row.personal == null || row.team == null ? '数据不全，暂无可显示记录' : '当天没有提交'">
                  <el-table-column prop="time" label="提交时间" width="110" />
                  <el-table-column label="题目 / 提交记录" min-width="200">
                    <template #default="{ row: attempt }">
                      <AcgoSubmission :record="attempt" :member-id="row.id" :team-id="teamId" />
                    </template>
                  </el-table-column>
                  <el-table-column label="作业名称" min-width="155">
                    <template #default="{ row: attempt }">{{ attempt.homeworkTitle || (attempt.homeworkId ? '作业 #' + attempt.homeworkId + '（待同步）' : '—') }}</template>
                  </el-table-column>
                  <el-table-column label="知识点" min-width="150">
                    <template #default="{ row: attempt }">{{ attempt.tags?.join('、') || '未匹配' }}</template>
                  </el-table-column>
                  <el-table-column prop="source" label="来源" width="130" />
                  <el-table-column label="结果" width="110">
                    <template #default="{ row: attempt }">
                      <el-tag :type="attempt.passed === true ? 'success' : 'info'">
                        {{ attempt.passed === null ? '待确认' : attempt.passed ? '已通过' : '未通过' }}
                      </el-tag>
                    </template>
                  </el-table-column>
                </el-table>
              </template>
            </el-table-column>
            <el-table-column label="ACGO 成员" min-width="180">
              <template #default="{ row }">
                <strong>{{ row.remark || row.nickname || row.id }}</strong>
                <p>{{ row.remark ? row.nickname + ' · ' : '' }}ID {{ row.id }}</p>
              </template>
            </el-table-column>
            <el-table-column label="个人提交" min-width="100">
              <template #header><el-tooltip content="来自学生 ACGO 账号页的「练习记录」"><span>个人提交 ⓘ</span></el-tooltip></template>
              <template #default="{ row }">{{ row.personal ?? '未读取' }}</template>
            </el-table-column>
            <el-table-column :label="members.some(m => m.version !== 2) ? '团队提交' : '作业提交'" min-width="100"><template #default="{ row }">{{ row.team ?? '未读取' }}</template></el-table-column>
            <el-table-column label="合并提交" min-width="135">
              <template #default="{ row }">
                {{ row.personal == null && row.team == null ? '—' : row.records.length }}
                <el-tag v-if="row.personal == null || row.team == null" type="warning" size="small">不完整</el-tag>
              </template>
            </el-table-column>
            <el-table-column label="通过题数" min-width="100"><template #default="{ row }">{{ row.personal == null && row.team == null ? '—' : row.solved }}</template></el-table-column>
          </el-table>
        </template>
        <el-empty v-else :description="report.runningDay ? '任务进行中，完成后自动刷新' : readOnly ? '当天暂无练习记录' : report.enabled ? '当天还没有记录，可手动抓取' : '开启后可手动抓取或等待每日更新'" />
        </template>
      </template>
    </template>
    <el-button v-else-if="!loading" @click="load()">重新加载</el-button>
  </section>
</template>

<script setup lang="ts">
import { computed, onMounted, onUnmounted, ref } from 'vue'
import request from '@/utils/request'
import AcgoBinding from './AcgoBinding.vue'
import AcgoSubmission from '@/views/common/AcgoSubmission.vue'
import AcgoWeek from './AcgoWeek.vue'
import AcgoHistory from '@/views/common/AcgoHistory.vue'

interface Attempt { id: string; question: string; title: string; time: string; passed: boolean | null; source: string }
interface Member {
  version?: number
  id: string; nickname: string; remark: string; personal: number | null; team: number | null
  tried: number; solved: number; records: Attempt[]
}
interface Report {
  run?: { state: string; attempts: number; nextAt?: string; finishedAt?: string; completeCount?: number; memberCount?: number }
  suffix: string | null; enabled: boolean; day: string; yesterday: string
  runningDay?: string; lastError?: string
  snapshot?: { groupName: string; members: Member[]; capturedAt: string }
}

const props = defineProps<{ classId: number; readOnly?: boolean }>()
const teamId = ref<string>()
const repairId = ref<string>()
const period = ref('week')
const path = '/teacher/classes/' + props.classId + '/practice'
const report = ref<Report>()
const labels: Record<string, string> = {
  QUEUED: '等待抓取', RUNNING: '正在抓取', RETRY: '等待重试', SUCCESS: '抓取完成',
  PARTIAL: '部分完成', FAILED: '抓取失败', LOGIN: '需要登录 ACGO', CONFIG: '请检查配置'
}
const runLabel = computed(() => labels[report.value?.run?.state ?? ''] ?? '正在抓取')
const displayTime = (value: string) => value.replace('T', ' ').slice(0, 19)
const members = computed(() => report.value?.snapshot?.members ?? [])
const loading = ref(false)
const busy = ref(false)
let timer: number | undefined
let version = 0

function disableDate(date: Date) {
  const day = [date.getFullYear(), String(date.getMonth() + 1).padStart(2, '0'), String(date.getDate()).padStart(2, '0')].join('-')
  return day > (report.value?.yesterday ?? '')
}

async function load(day?: string, silent = false) {
  window.clearTimeout(timer)
  const id = ++version
  loading.value = !silent
  try {
    const data = await request.get<Report>(path, { params: { day } })
    if (id !== version) return
    if (report.value?.day !== data.day) repairId.value = undefined
    report.value = data
    if (data.runningDay || data.run?.state === 'RETRY') {
      timer = window.setTimeout(() => load(data.day, true), data.runningDay ? 4000 : 30000)
    }
  } catch {
    if (id === version) report.value = undefined
  } finally {
    if (id === version) loading.value = false
  }
}

async function update(action: () => Promise<void>) {
  busy.value = true
  const id = ++version
  window.clearTimeout(timer)
  try {
    await action()
  } catch {
    // The request interceptor displays the error.
  } finally {
    if (id === version) await load(report.value?.day)
    busy.value = false
  }
}

function toggle(value: boolean | string | number) {
  return update(async () => {
    await request.put<void>(path, { enabled: Boolean(value) })
    if (value) period.value = 'day'
  })
}

function refresh() {
  return update(() => request.post<void>(path + '/refresh', null, { params: { day: report.value?.day, member: repairId.value || undefined } }))
}

onMounted(() => load())
onUnmounted(() => { version++; window.clearTimeout(timer) })
</script>

<style scoped>
.practice { display: grid; gap: 20px; grid-template-columns: minmax(0, 1fr); min-height: 140px; }
.bar, .filters { display: flex; align-items: center; justify-content: space-between; flex-wrap: wrap; gap: 12px; }
.bar:first-child { padding-bottom: 16px; border-bottom: 1px solid var(--el-border-color-light); }
h3 { margin: 0; font-size: 17px; }
p { margin: 4px 0 0; color: var(--text-muted); font-size: 13px; line-height: 1.6; }
.details { padding: 0 24px; }
.run-status { display: flex; align-items: center; flex-wrap: wrap; gap: 12px; font-size: 13px; color: var(--text-muted); }
</style>
