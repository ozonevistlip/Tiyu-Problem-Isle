<template>
  <div class="page">
    <PageHeader :title="className || '班级学生'" :subtitle="readOnly ? '只读查看' : undefined" back />
    <el-tabs v-model="tab">
      <el-tab-pane name="homework" :label="readOnly ? '课后作业类别' : '设置课后作业类别'" />
      <el-tab-pane name="practice" label="学生额外做题情况" />
      <el-tab-pane name="papers" label="学生做卷情况" />
      <el-tab-pane v-if="!readOnly" name="accounts" label="学生账号管理" />
    </el-tabs>
    <ClassPractice v-if="tab === 'practice'" :key="classId" :class-id="classId" :read-only="readOnly" />
    <ClassPapers v-else-if="tab === 'papers'" :key="classId" :class-id="classId" :read-only="readOnly" />
    <StudentAccountsView v-else-if="tab === 'accounts' && !readOnly" :class-id="classId" :members="students" @changed="load" />
    <template v-else>
    <div class="panel lesson-choice">
      <span>选择课次</span>
      <el-select v-model="selectedLessonId" placeholder="请选择课次" class="lesson-select">
        <el-option v-for="lesson in lessons" :key="lesson.id" :label="`第 ${lesson.lessonOrder} 课 · ${lesson.title}`" :value="lesson.id" />
      </el-select>
      <span v-if="!lessons.length" class="hint">此班级类型尚无课次，请联系超级管理员添加。</span>
      <span v-else class="hint">类别只对当前选中的课次生效。</span>
    </div>
    <el-table v-loading="loading" :data="students" class="panel">
      <el-table-column prop="id" label="ID" width="100" />
      <el-table-column prop="username" label="账号" />
      <el-table-column prop="realName" label="姓名" />
      <el-table-column prop="nickname" label="昵称" />
      <el-table-column label="本课视频及作业类别" width="210"><template #default="{ row }"><span v-if="readOnly">{{ tierNames[tierFor(row.id)!] || '未设置' }}</span><el-select v-else :model-value="tierFor(row.id)" :disabled="!selectedLessonId" placeholder="未设置" @change="(value: Tier) => changeTier(row.id, value)"><el-option v-for="(name, key) in tierNames" :key="key" :label="name" :value="key" /></el-select></template></el-table-column>
    </el-table>
    </template>
  </div>
</template>

<script setup lang="ts">
import { computed, onMounted, ref } from 'vue'
import { useRoute } from 'vue-router'
import { ElMessage } from 'element-plus'
import PageHeader from '@/components/PageHeader.vue'
import StudentAccountsView from './StudentAccountsView.vue'
import ClassPapers from './ClassPapers.vue'
import ClassPractice from './ClassPractice.vue'
import { listClassStudentsApi, listClassesApi } from '@/api/teacherClass'
import type { UserInfo } from '@/api/types'
import { listLessonsApi, tierNames } from '@/api/learning'
import type { Lesson, Tier } from '@/api/learning'
import { lessonTiersApi, setLessonTierApi } from '@/api/teacherStudents'

const route = useRoute()
const tab = ref('homework')
const className = ref('')
const classId = computed(() => Number(route.params.classId))
const loading = ref(false)
defineProps<{ readOnly?: boolean }>()
const students = ref<UserInfo[]>([])
const lessons = ref<Lesson[]>([])
const selectedLessonId = ref<number>()
const tiers = ref<Record<string, Tier>>({})
function tierFor(studentId: number) { return selectedLessonId.value ? tiers.value[`${selectedLessonId.value}:${studentId}`] : undefined }

async function load() {
  loading.value = true
  try {
    const currentClass = (await listClassesApi()).find(item => item.id === classId.value)
    className.value = currentClass?.className || ''
    lessons.value = currentClass?.classTypeId ? await listLessonsApi(currentClass.classTypeId) : []
    if (!lessons.value.some(item => item.id === selectedLessonId.value)) selectedLessonId.value = lessons.value[0]?.id
    students.value = await listClassStudentsApi(classId.value)
    tiers.value = Object.fromEntries((await lessonTiersApi(classId.value)).map(item => [`${item.lessonId}:${item.studentId}`, item.tier]))
  } catch {
    students.value = []
  } finally {
    loading.value = false
  }
}
async function changeTier(studentId: number, tier: Tier) {
  if (!selectedLessonId.value) return
  const lessonId = selectedLessonId.value
  await setLessonTierApi(classId.value, lessonId, studentId, tier)
  tiers.value[`${lessonId}:${studentId}`] = tier
  ElMessage.success('本课类别已更新')
}
onMounted(load)
</script>

<style scoped lang="scss">
.lesson-choice { display: flex; align-items: center; gap: 12px; padding: 16px; margin-bottom: 16px; flex-wrap: wrap; }
.lesson-select { width: min(340px, 100%); }
.hint { color: var(--text-muted); font-size: 13px; }
</style>
