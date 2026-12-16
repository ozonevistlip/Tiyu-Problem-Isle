<template>
  <div class="binding" v-loading="busy">
    <p>{{ current ? '当前绑定 · ' + current : '尚未绑定分组' }}
      <router-link to="/teacher/classes?tab=acgo">管理 ACGO 团队</router-link>
    </p>
    <div class="choices" v-if="teams.length">
      <el-select v-model="team" placeholder="选择已绑定团队" @change="recommend">
        <el-option v-for="t in teams" :key="t.teamId" :label="t.name + ' · ' + t.teamId" :value="t.teamId" />
      </el-select>
      <el-select v-model="group" filterable placeholder="选择 ACGO 分组">
        <el-option v-for="g in groups" :key="g.id" :value="g.id"
          :label="g.name + ' · ' + g.count + ' 人' + (hint && g.name.endsWith(hint) ? '（尾号推荐）' : '')" />
      </el-select>
      <el-button :disabled="!group || !changed" type="primary" plain @click="save">确认绑定</el-button>
    </div>
    <p v-if="current && changed">尚未保存，下方数据仍属于当前绑定。</p>
  </div>
</template>
<script setup lang="ts">
import { computed, onMounted, ref } from 'vue'
import { ElMessageBox, ElMessage } from 'element-plus'
import request from '@/utils/request'
interface Team { teamId:string; name:string; state:string; groups:{id:string; name:string; count:number}[] }
interface Binding { teamId:string; groupId:string; recommendation:string }
const props = defineProps<{classId:number}>()
const emit = defineEmits<{ (e:'saved'):void; (e:'bound', teamId?:string):void }>()
const path = '/teacher/classes/' + props.classId + '/practice/binding'
const teams = ref<Team[]>([]), bound = ref<Binding>(), busy = ref(false)
const team = ref(''), group = ref('')
const hint = computed(() => bound.value?.recommendation)
const groups = computed(() => teams.value.find(t => t.teamId === team.value)?.groups || [])
const changed = computed(() => team.value !== bound.value?.teamId || group.value !== bound.value?.groupId)
const current = computed(() => {
  const t = teams.value.find(t => t.teamId === bound.value?.teamId)
  return t ? t.name + ' / ' + (t.groups.find(g => g.id === bound.value?.groupId)?.name || '分组已变化，请重新选择') : ''
})
function recommend() {
  const matches = groups.value.filter(g => hint.value && g.name.endsWith(hint.value))
  group.value = matches.length === 1 ? matches[0].id : ''
}
async function load() {
  const [data, binding] = await Promise.all([request.get<{teams:Team[]}>('/teacher/acgo/teams'),request.get<Binding>(path)])
  teams.value = data.teams.filter(t => t.state === 'APPROVED')
  bound.value = binding
  emit('bound', binding.teamId || undefined)
  team.value = binding.teamId || (teams.value.length === 1 ? teams.value[0].teamId : '')
  if (binding.groupId) group.value = binding.groupId
  else recommend()
}
async function save() {
  if (current.value && !await ElMessageBox.confirm('切换后会关闭原绑定的自动采集，旧记录保留。新分组需要重新开启采集。','更换分组').catch(() => false)) return
  busy.value = true
  try {
    await request.put(path,{teamId:team.value,groupId:group.value})
    emit('saved')
    await load()
    ElMessage.success('已绑定，请开启采集')
  } finally { busy.value = false }
}
onMounted(load)
</script>
<style scoped>
.choices { display:flex; gap:12px; flex-wrap:wrap }
.choices :deep(.el-select) { flex:1; min-width:200px }
.binding p { margin:0 0 12px; font-size:14px }
a { margin-left:12px; color:var(--el-color-primary) }
</style>
