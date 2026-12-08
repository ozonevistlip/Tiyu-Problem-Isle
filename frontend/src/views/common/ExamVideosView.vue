<template>
  <div class="page">
    <PageHeader title="赛考视频解析">
      <template v-if="admin" #actions>
        <el-button @click="newType">新增类型</el-button>
        <el-button type="primary" :disabled="!typeId || !year" @click="openUpload">新增视频</el-button>
      </template>
    </PageHeader>
    <section class="panel library">
      <div class="filters">
        <label>赛考类型
          <el-select v-model="typeId" clearable placeholder="全部类型">
            <el-option v-for="type in types" :key="type.id" :value="type.id" :label="type.name" />
          </el-select>
        </label>
        <label>年份
          <el-date-picker v-if="admin" v-model="year" type="year" value-format="YYYY" placeholder="全部年份" clearable />
          <el-select v-else v-model="year" clearable placeholder="全部年份">
            <el-option v-for="option in years" :key="option" :value="String(option)" :label="String(option)" />
          </el-select>
        </label>
      </div>
      <p v-if="admin && (!typeId || !year)">选择类型和年份后，即可新增视频。</p>
      <el-table :data="filtered" v-loading="loading" empty-text="暂无符合条件的视频">
        <el-table-column prop="title" label="视频名称" min-width="160" />
        <el-table-column label="赛考类型"><template #default="{ row }">{{ typeName(row.typeId) }}</template></el-table-column>
        <el-table-column prop="examYear" label="年份" width="85" />
        <el-table-column label="操作" :width="admin ? 130 : 76">
          <template #default="{ row }">
            <el-button link type="primary" @click="play(row)">观看</el-button>
            <el-button v-if="admin" link @click="rename(row)">改名</el-button>
          </template>
        </el-table-column>
      </el-table>
    </section>
    <el-dialog v-model="uploadVisible" title="新增赛考视频" width="min(92vw, 480px)" destroy-on-close
               :close-on-click-modal="!uploading" :close-on-press-escape="!uploading" :show-close="!uploading">
      <el-form label-position="top">
        <p>{{ typeName(typeId) }} · {{ year }} 年</p>
        <el-form-item label="视频文件（最大 500 MB）"><input type="file" accept="video/*" :disabled="uploading" @change="selectFile" /></el-form-item>
        <el-form-item label="视频名称"><el-input v-model="title" maxlength="150" :disabled="uploading" /></el-form-item>
      </el-form>
      <template #footer>
        <el-button :disabled="uploading" @click="uploadVisible = false">取消</el-button>
        <el-button type="primary" :loading="uploading" :disabled="!file || !title.trim()" @click="upload">上传</el-button>
      </template>
    </el-dialog>
    <VideoPlayerDialog ref="player" />
  </div>
</template>

<script setup lang="ts">
import { computed, onMounted, ref } from 'vue'
import { ElMessage, ElMessageBox } from 'element-plus'
import PageHeader from '@/components/PageHeader.vue'
import VideoPlayerDialog from '@/components/VideoPlayerDialog.vue'
import { useUserStore } from '@/stores/user'
import { addExamType, examStreamUrl, examTypes, examVideos, renameExamVideo, uploadExamVideo, type ExamType, type ExamVideo } from '@/api/examVideos'

const user = useUserStore()
const admin = computed(() => user.role === 'SUPER_ADMIN')
const types = ref<ExamType[]>([]), videos = ref<ExamVideo[]>([])
const typeId = ref<number>(), year = ref(''), loading = ref(true)
const file = ref<File>(), title = ref(''), uploadVisible = ref(false), uploading = ref(false)
const player = ref<InstanceType<typeof VideoPlayerDialog>>()
const years = computed(() => [...new Set(videos.value.map(video => video.examYear))].sort((a, b) => b - a))
const filtered = computed(() => videos.value.filter(v => (!typeId.value || v.typeId === typeId.value)
  && (!year.value || v.examYear === Number(year.value))))

function typeName(id?: number) { return types.value.find(type => type.id === id)?.name }
function play(video: ExamVideo) { player.value?.play(video.title, () => examStreamUrl(video.id)) }

onMounted(async () => {
  try { [types.value, videos.value] = await Promise.all([examTypes(), examVideos()]) }
  finally { loading.value = false }
})

async function promptName(label: string, initial: string, max: number) {
  const answer = await ElMessageBox.prompt(label, label, {
    inputValue: initial, confirmButtonText: '保存', cancelButtonText: '取消',
    inputValidator: value => !!value?.trim() && value.trim().length <= max || '请输入 1 至 ' + max + ' 个字符'
  }).catch(() => null)
  return answer?.value?.trim()
}

async function newType() {
  const name = await promptName('新增赛考类型', '', 100)
  if (!name) return
  const type = await addExamType(name)
  types.value.push(type)
  typeId.value = type.id
}

async function rename(video: ExamVideo) {
  const name = await promptName('修改视频名称', video.title, 150)
  if (!name || name === video.title) return
  await renameExamVideo(video.id, name)
  video.title = name
}

function openUpload() {
  file.value = undefined
  title.value = ''
  uploadVisible.value = true
}

function selectFile(event: Event) {
  const input = event.target as HTMLInputElement
  file.value = input.files?.[0]
  if (!file.value) return
  if (!file.value.size || file.value.size > 500 * 1024 * 1024) {
    input.value = ''
    file.value = undefined
    ElMessage.warning('请选择不超过 500 MB 的非空视频')
    return
  }
  if (!title.value.trim()) title.value = file.value.name.replace(/\.[^.]+$/, '').slice(0, 150)
}

async function upload() {
  if (!typeId.value || !year.value || !file.value || !title.value.trim() || uploading.value) return
  const data = new FormData()
  data.append('typeId', String(typeId.value))
  data.append('year', year.value)
  data.append('title', title.value.trim())
  data.append('file', file.value)
  uploading.value = true
  try {
    videos.value.unshift(await uploadExamVideo(data))
    uploadVisible.value = false
    ElMessage.success('视频已上传')
  } finally { uploading.value = false }
}
</script>

<style scoped>
.library { padding: 20px; }
.filters { display: flex; flex-wrap: wrap; gap: 16px; margin-bottom: 18px; }
.filters label { display: grid; gap: 6px; width: 190px; }
.filters :deep(.el-date-editor) { width: 100%; }
.library p { color: var(--text-muted); }
</style>
