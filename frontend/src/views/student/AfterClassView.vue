<template>
  <div class="page">
    <PageHeader title="课后学习" subtitle="每节课是独立文件夹，只显示老师为你指定的类别" />
    <div v-if="!selectedLesson" v-loading="loading" class="directory">
      <div class="folders">
        <button v-for="lesson in lessons" :key="lesson.id + '-' + lesson.tier" class="panel folder" @click="selectedLesson = lesson">
          <el-icon class="folder-icon"><FolderOpened /></el-icon>
          <strong>第 {{ lesson.lessonOrder }} 课 · {{ lesson.title }}</strong>
          <small v-if="lesson.tier">{{ tierNames[lesson.tier] }} · {{ lesson.materials.filter(m => m.kind === 'VIDEO').length }} 个视频</small>
        </button>
      </div>
      <el-empty v-if="!loading && !lessons.length" description="暂时没有可学习的课次" />
    </div>
    <section v-else>
      <div class="trail">
        <el-button link type="primary" @click="selectedLesson = undefined">返回课程目录</el-button>
        <span>/</span>
        <h2>第 {{ selectedLesson.lessonOrder }} 课 · {{ selectedLesson.title }}</h2>
      </div>
      <div class="videos">
        <button v-for="video in videos" :key="video.id" class="video-card" @click="play(video.id)">
          <VideoCover :id="video.id" />
          <strong>{{ video.title }}</strong>
        </button>
      </div>
      <el-empty v-if="!videos.length" description="本课暂未发布解析视频" />
      <article v-for="work in homework" :key="work.id" class="panel block">
        <strong>课后作业 · {{ work.title }}</strong>
        <p>{{ work.content }}</p>
      </article>
    </section>
    <el-dialog v-model="playerVisible" title="课后讲解视频" width="min(90vw, 900px)" @closed="closePlayer">
      <video v-if="videoUrl" :src="videoUrl" controls autoplay class="player" />
      <p v-else>视频加载中…</p>
    </el-dialog>
  </div>
</template>

<script setup lang="ts">
import { computed, onMounted, ref } from 'vue'
import { ElMessage } from 'element-plus'
import { FolderOpened } from '@element-plus/icons-vue'
import VideoCover from './VideoCover.vue'
import PageHeader from '@/components/PageHeader.vue'
import { tierNames, myLessonsApi, videoStreamUrl } from '@/api/learning'
import type { MyLesson } from '@/api/learning'

const lessons = ref<MyLesson[]>([])
const selectedLesson = ref<MyLesson>(), playerVisible = ref(false), videoUrl = ref('')
let playRequest = 0
const videos = computed(() => selectedLesson.value?.materials.filter(m => m.kind === 'VIDEO') ?? [])
const homework = computed(() => selectedLesson.value?.materials.filter(m => m.kind === 'HOMEWORK') ?? [])
const loading = ref(true)
onMounted(async () => {
  try {
    lessons.value = (await myLessonsApi()).filter(item => item.tier)
  } finally {
    loading.value = false
  }
})
async function play(id: number) {
  closePlayer(); const requestId = playRequest; playerVisible.value = true
  try { const url = await videoStreamUrl(id); if (requestId === playRequest && playerVisible.value) videoUrl.value = url }
  catch { if (requestId === playRequest) { playerVisible.value = false; ElMessage.error('视频无权查看或加载失败') } }
}
function closePlayer() { playRequest++; videoUrl.value = '' }
</script>

<style scoped>
.block { padding: 20px; margin-top: 18px; }
.directory { min-height: 120px; }
.trail { display:flex; align-items:center; gap:12px; margin:24px 0 16px; flex-wrap:wrap; }
h2 { margin:0; font-size:18px; }
article p { white-space:pre-wrap; overflow-wrap:anywhere; }
.videos { display:grid; grid-template-columns:repeat(auto-fill,minmax(min(240px,100%),1fr)); gap:24px 18px; }
.video-card { background:none; padding:0; border:0; text-align:left; cursor:pointer; color:var(--text-primary); font:inherit; }
.video-card strong { display:block; margin-top:10px; line-height:1.5; overflow-wrap:anywhere; }
.video-card:hover, .folder-icon { color:var(--color-primary); }
.player { width: 100%; max-height: 70vh; }
.folders { display: grid; grid-template-columns: repeat(auto-fill, minmax(180px, 1fr)); gap: 14px; margin-top: 18px; }
.folder { display: flex; flex-direction: column; align-items: flex-start; gap: 6px; padding: 20px; text-align: left; cursor: pointer; color: var(--text-primary); border: 1px solid var(--border-color); }
.folder:hover { border-color: var(--color-primary); }
.folder-icon { font-size: 30px; }
.folder small { color: var(--text-muted); }
</style>
