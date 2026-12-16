<template>
  <div class="bar">
    <p>{{ caption }}</p>
    <el-date-picker v-model="day" type="date" value-format="YYYY-MM-DD" placeholder="按日期筛选" clearable />
  </div>
  <p>按知识点统计通过的不同题目数。一题可含多个知识点，题数仅反映练习覆盖情况。</p>
  <div class="topics">
    <el-check-tag :checked="!topic" @click="topic = ''">全部 · {{ questions.size }} 题</el-check-tag>
    <el-check-tag v-for="[name, count] in topics" :key="name" :checked="topic === name"
      @click="topic = topic === name ? '' : name">{{ name }} · {{ count }} 题</el-check-tag>
  </div>
  <p>共 {{ attempts.length }} 次通过提交</p>
  <el-table v-loading="reading" :data="attempts.slice((page - 1) * 20, page * 20)" max-height="440" empty-text="所选范围没有已读取的提交">
    <el-table-column prop="day" label="日期" width="120" />
    <el-table-column prop="time" label="时间" width="105" />
    <el-table-column label="题目 / 提交记录" min-width="200">
      <template #default="{ row }"><AcgoSubmission :record="row" :member-id="memberId" :team-id="teamId" /></template>
    </el-table-column>
    <el-table-column label="知识点" min-width="155">
      <template #default="{ row }">{{ row.tags?.join('、') || '未匹配' }}</template>
    </el-table-column>
    <el-table-column prop="source" label="来源" width="110" />
    <el-table-column label="作业名称" min-width="155">
      <template #default="{ row }">{{ row.homeworkTitle || (row.homeworkId ? '作业 #' + row.homeworkId + '（待同步）' : '—') }}</template>
    </el-table-column>
    <el-table-column label="结果" width="90">
      <template #default="{ row }"><el-tag :type="row.passed ? 'success' : 'info'">{{ row.passed === null ? '待确认' : row.passed ? '已通过' : '未通过' }}</el-tag></template>
    </el-table-column>
  </el-table>
  <el-pagination v-model:current-page="page" layout="prev, pager, next" :page-size="20" :total="attempts.length" hide-on-single-page />
  <p>点击题目在新标签页查看 ACGO 提交记录，需在浏览器登录有查看权限的账号。</p>
</template>

<script setup lang="ts">
import { computed, ref, watch } from 'vue'
import AcgoSubmission from './AcgoSubmission.vue'
import type { Attempt } from './acgoAttempt'

const props = defineProps<{
  records: Attempt[]; memberId: string; teamId?: string; caption: string; reading?: boolean
}>()
const day = ref(''), page = ref(1)
const topic = ref('')
const dated = computed(() => day.value ? props.records.filter(r => r.day === day.value) : props.records)
const labels = (r: Attempt) => r.tags?.length ? r.tags : ['未匹配']
const questions = computed(() => new Set(dated.value.map(r => r.question)))
const topics = computed(() => {
  const counts = new Map<string, Set<string>>()
  for (const r of dated.value) for (const tag of labels(r)) {
    if (!counts.has(tag)) counts.set(tag, new Set())
    counts.get(tag)!.add(r.question)
  }
  return Array.from(counts, ([name, ids]) => [name, ids.size] as const).sort((a, b) => b[1] - a[1])
})
const attempts = computed(() => dated.value.filter(r => !topic.value || labels(r).includes(topic.value)))
watch(day, () => { topic.value = '' })
watch([day, topic], () => { page.value = 1 })
</script>

<style scoped>
.topics { display: flex; flex-wrap: wrap; gap: 8px; max-height: 150px; overflow: auto; margin: 12px 0; }
.bar { display:flex; flex-wrap:wrap; align-items:center; justify-content:space-between; gap:12px }
p { font-size:13px; margin:6px 0; color:var(--text-muted); line-height:1.6 }
</style>
