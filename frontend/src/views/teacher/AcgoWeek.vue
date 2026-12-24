<template>
  <section class="week">
    <div class="controls">
      <strong>本班统计起点</strong>
      <el-select :model-value="weekday" :disabled="loading || readOnly" placeholder="选择星期"
        aria-label="本班统计起点" style="width: 116px" @change="save">
        <el-option v-for="(name, i) in names" :key="name" :value="i + 1" :label="name" />
      </el-select>
      <el-button :loading="loading" @click="load()">刷新统计</el-button>
    </div>
    <p v-if="weekday">仅显示上次{{ names[weekday - 1] }}零点至最近抓取时的通过记录。<span v-if="!readOnly">修改起点会自动保存到本班。</span></p>
    <div v-loading="loading" class="results">
      <template v-if="data?.end">
        <div class="summary">
          <strong>{{ data.start }}（{{ names[weekday - 1] }}）00:00:00 至 {{ time(data.end) }}（北京时间）</strong>
          <span>全班 {{ data.members.length }} 人</span>
          <span>有通过记录 {{ active }} 人</span>
          <span>未见通过记录 {{ inactive }} 人</span>
          <span v-if="incomplete">数据不全 {{ incomplete }} 人</span>
        </div>
        <p>各人统计截至本人最后一次抓取。点击「题目与知识点」查看本期明细，同一题多次通过只计一道。</p>
        <el-table :data="data.members" row-key="id" :key="weekday" empty-text="暂无班级成员">
          <el-table-column label="学生" min-width="145">
            <template #default="{ row }">
              <strong>{{ row.remark || row.nickname || row.id }}</strong>
              <p v-if="row.remark">{{ row.nickname }}</p>
            </template>
          </el-table-column>
          <el-table-column label="练习天数" prop="days" sortable width="116">
            <template #default="{ row }">{{ known(row) ? row.days : '—' }}</template>
          </el-table-column>
          <el-table-column label="个人通过" width="105"><template #default="{ row }">{{ row.personal ?? '—' }}</template></el-table-column>
          <el-table-column label="作业通过" width="105"><template #default="{ row }">{{ row.homework ?? '—' }}</template></el-table-column>
          <el-table-column label="合并通过次数" width="125"><template #default="{ row }">{{ known(row) ? row.records.length : '—' }}</template></el-table-column>
          <el-table-column label="通过题数" prop="solved" sortable width="115">
            <template #default="{ row }"><strong>{{ known(row) ? row.solved : '—' }}</strong></template>
          </el-table-column>
          <el-table-column label="最后抓取时间" min-width="185">
            <template #default="{ row }">
              {{ row.capturedAt ? time(row.capturedAt) : '尚未抓取' }}
              <el-tag v-if="row.capturedAt && !complete(row)" type="warning" size="small">{{ known(row) ? '来源不全' : '本期未更新' }}</el-tag>
            </template>
          </el-table-column>
          <el-table-column label="操作" width="140" fixed="right">
            <template #default="{ row }">
              <el-button link type="primary" :disabled="!row.records.length" @click="selected = row">题目与知识点</el-button>
            </template>
          </el-table-column>
        </el-table>
        <el-dialog :model-value="!!selected" width="min(1120px, 94vw)" append-to-body destroy-on-close
          :title="(selected?.remark || selected?.nickname || selected?.id || '') + ' · 题目与知识点'"
          @close="selected = undefined">
          <AcgoTopics v-if="selected" :key="selected.id" :member-id="selected.id" :team-id="teamId"
            :records="selected.records" :caption="'本期 · ' + data.start + ' 00:00:00 至 ' + time(selected.capturedAt || data.end)" />
        </el-dialog>
      </template>
      <el-empty v-else-if="!loading" :description="data ? '暂无抓取结果，请先在全部历史中抓取记录' : '统计加载失败，请刷新统计'" />
    </div>
  </section>
</template>

<script setup lang="ts">
import { computed, ref, onMounted } from 'vue'
import { ElMessage } from 'element-plus'
import AcgoTopics from '@/views/common/AcgoTopics.vue'
import type { Attempt } from '@/views/common/acgoAttempt'
import request from '@/utils/request'

interface Member {
  id: string; remark: string; nickname: string; capturedAt: string | null
  personal: number | null; homework: number | null; days: number; solved: number
  records: Attempt[]
}
interface Weekly { start: string | null; end: string | null; members: Member[] }
const selected = ref<Member>()
const props = defineProps<{ classId: number; readOnly?: boolean; teamId?: string }>()
const names = ['周一', '周二', '周三', '周四', '周五', '周六', '周日']
const path = '/teacher/classes/' + props.classId + '/practice'
const weekday = ref(0)
const data = ref<Weekly>()
const loading = ref(false)
const time = (s: string) => s.replace('T', ' ').slice(0, 19)
const known = (m: Member) => m.personal != null || m.homework != null
const complete = (m: Member) => m.personal != null && m.homework != null
const active = computed(() => data.value?.members.filter(m => m.records.length).length ?? 0)
const inactive = computed(() => data.value?.members.filter(m => complete(m) && !m.records.length).length ?? 0)
const incomplete = computed(() => data.value?.members.filter(m => !complete(m)).length ?? 0)
async function load(selected?: number) {
  if (loading.value) return
  loading.value = true
  try {
    if (selected != null) {
      await request.put<void>(path + '/weekday', null, { params: { weekday: selected } })
      weekday.value = selected
      ElMessage.success('已保存，本班从上次' + names[selected - 1] + '开始统计')
    } else {
      weekday.value = await request.get<number>(path + '/weekday')
    }
    data.value = undefined
    data.value = await request.get<Weekly>(path + '/history/weekly', { params: { weekday: weekday.value } })
  } catch { /* request interceptor displays errors */ }
  finally { loading.value = false }
}
function save(day: number) {
  if (day !== weekday.value) void load(day)
}
onMounted(() => load())
</script>

<style scoped>
.week, .results { display:grid; gap:14px; grid-template-columns:minmax(0, 1fr) }
.results { min-height:120px }
.controls, .summary { display:flex; flex-wrap:wrap; align-items:center; gap:12px 20px; font-size:14px }
.summary { padding:16px; border-radius:10px; background:var(--el-fill-color-light) }
.summary strong { color:var(--el-color-primary) }
p { font-size:13px; color:var(--text-muted); margin:0; line-height:1.6 }
</style>
