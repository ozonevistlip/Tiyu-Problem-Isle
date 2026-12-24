<template>
  <div class="page">
    <PageHeader title="班级管理" :subtitle="readOnly ? '查看全平台班级、学生名单与学习情况' : '管理班级、学生名单和 ACGO 团队'">
      <template v-if="!readOnly && tab === 'classes'" #actions><el-button type="primary" @click="openCreate">新建班级</el-button></template>
    </PageHeader>
    <div v-if="readOnly" class="filters panel">
      <el-select v-model="teacher" clearable filterable placeholder="全部教师" style="width:240px">
        <el-option v-for="[id, name] in teachers" :key="id" :value="id" :label="name" />
      </el-select>
      <el-select v-model="group" clearable filterable placeholder="全部班级" style="width:240px">
        <el-option v-for="item in teacherClasses" :key="item.id" :value="item.id" :label="item.className + ' · ID ' + item.id" />
      </el-select>
      <el-button @click="teacher = group = undefined">重置</el-button>
      <span>共 {{ filtered.length }} 个班级</span>
    </div>
    <el-tabs v-else :model-value="tab" @update:model-value="switchTab">
      <el-tab-pane label="班级列表" name="classes" />
      <el-tab-pane label="学生账号管理" name="accounts" />
      <el-tab-pane label="ACGO 团队" name="acgo" />
    </el-tabs>
    <StudentAccountsView v-if="tab === 'accounts'" />
    <AcgoTeams v-else-if="tab === 'acgo'" />
    <el-table v-else v-loading="loading" :data="filtered" empty-text="暂无匹配班级" class="panel">
      <el-table-column prop="className" label="班级名称">
        <template #default="{ row }"><el-link type="primary" @click="openClass(row.id)">{{ row.className }}</el-link></template>
      </el-table-column>
      <el-table-column v-if="readOnly" label="教师" min-width="160"><template #default="{ row }">{{ teachers.get(row.teacherId) }}</template></el-table-column>
      <el-table-column v-if="readOnly" prop="studentCount" label="学生人数" width="100" />
      <el-table-column prop="classTypeName" label="班级类型" />
      <el-table-column prop="description" label="说明" />
      <el-table-column label="创建时间" width="180">
        <template #default="{ row }">{{ formatDateTime(row.createdAt) }}</template>
      </el-table-column>
      <el-table-column label="状态" width="100"><template #default="{ row }"><el-tag :type="row.status === 1 ? 'success' : 'info'">{{ row.status === 1 ? '正常' : '停用' }}</el-tag></template></el-table-column>
      <el-table-column label="操作" :width="readOnly ? 90 : 340">
        <template #default="{ row }">
          <el-button text type="primary" @click="openClass(row.id)">详情</el-button>
          <template v-if="!readOnly">
          <el-button text type="primary" @click="bindingClass = row">关联分组</el-button>
          <el-button text @click="openEdit(row)">编辑</el-button>
          <el-button text type="danger" @click="remove(row.id)">删除</el-button>
          </template>
        </template>
      </el-table-column>
    </el-table>
    <el-dialog :model-value="!!bindingClass" :title="bindingClass?.className + ' · 关联 ACGO 分组'"
      width="min(760px, 94vw)" destroy-on-close @close="bindingClass = undefined">
      <AcgoBinding v-if="bindingClass" :key="bindingClass.id" :class-id="bindingClass.id" @saved="bindingClass = undefined" />
    </el-dialog>
    <el-dialog v-model="visible" :title="editingId ? '编辑班级' : '新建班级'" width="460px">
      <el-form :model="form" label-position="top">
        <el-form-item label="班级名称"><el-input v-model="form.className" /></el-form-item>
        <el-form-item label="班级类型"><el-select v-model="form.classTypeId" placeholder="请选择管理员创建的类型" style="width:100%"><el-option v-for="type in types" :key="type.id" :label="type.name" :value="type.id" /></el-select></el-form-item>
        <el-form-item label="说明"><el-input v-model="form.description" type="textarea" /></el-form-item>
      </el-form>
      <template #footer>
        <el-button @click="visible = false">取消</el-button>
        <el-button type="primary" :loading="saving" @click="save">保存</el-button>
      </template>
    </el-dialog>
  </div>
</template>

<script setup lang="ts">
import StudentAccountsView from './StudentAccountsView.vue'
import AcgoBinding from './AcgoBinding.vue'
import AcgoTeams from '@/views/common/AcgoTeams.vue'
import { useRoute, useRouter } from 'vue-router'
import { watch, computed, onMounted, reactive, ref } from 'vue'
import { ElMessage, ElMessageBox } from 'element-plus'
import PageHeader from '@/components/PageHeader.vue'
import { createClassApi, deleteClassApi, listClassesApi, updateClassApi } from '@/api/teacherClass'
import type { ClassInfo } from '@/api/types'
import { formatDateTime } from '@/utils/time'
import { listTypesApi } from '@/api/learning'
import type { ClassType } from '@/api/learning'

const route = useRoute()
const router = useRouter()
const props = defineProps<{ readOnly?: boolean }>()
const tab = computed(() => props.readOnly ? 'classes' : route.query.tab || 'classes')
const teacher = ref<number>()
const group = ref<number>()
const teachers = computed(() => new Map(classes.value.map(c => [c.teacherId,
  [c.teacherName, c.teacherUsername, 'ID ' + c.teacherId].filter(Boolean).join(' · ')])))
const teacherClasses = computed(() => classes.value.filter(c => !teacher.value || c.teacherId === teacher.value))
const filtered = computed(() => teacherClasses.value.filter(c => !group.value || c.id === group.value))
watch(teacher, () => { group.value = undefined })
function openClass(id: number) {
  void router.push((props.readOnly ? '/super-admin/classes/' : '/teacher/classes/') + id)
}
function switchTab(name: string | number) {
  void router.replace({ path: '/teacher/classes', query: name === 'classes' ? {} : { tab: name } })
}
const bindingClass = ref<ClassInfo>()
watch(tab, () => { bindingClass.value = undefined })
const loading = ref(false)
const saving = ref(false)
const visible = ref(false)
const editingId = ref<number | null>(null)
const classes = ref<ClassInfo[]>([])
const types = ref<ClassType[]>([])
const form = reactive({ className: '', classTypeId: 0, description: '' })

async function load() {
  loading.value = true
  try {
    classes.value = await listClassesApi()
  } finally {
    loading.value = false
  }
}
function openCreate() {
  editingId.value = null
  form.className = ''
  form.classTypeId = types.value[0]?.id || 0
  form.description = ''
  visible.value = true
}
function openEdit(row: ClassInfo) {
  editingId.value = row.id
  form.className = row.className
  form.classTypeId = row.classTypeId || 0
  form.description = row.description || ''
  visible.value = true
}
async function save() {
  if (!form.className.trim() || !form.classTypeId) { ElMessage.warning('请输入班级名称并选择班级类型'); return }
  saving.value = true
  try {
    if (editingId.value) await updateClassApi(editingId.value, form)
    else await createClassApi(form)
    ElMessage.success('保存成功')
    visible.value = false
    await load()
  } finally {
    saving.value = false
  }
}
async function remove(id: number) {
  await ElMessageBox.confirm('确定删除这个班级吗？', '删除确认')
  await deleteClassApi(id)
  ElMessage.success('已删除')
  await load()
}
onMounted(async () => { if (!props.readOnly) types.value = await listTypesApi(); await load() })
</script>

<style scoped>
.filters { display:flex; align-items:center; gap:12px; padding:16px; flex-wrap:wrap; margin-bottom:16px; }
</style>
