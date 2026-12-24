<template>
  <span ref="box" class="cover">
    <canvas ref="canvas" aria-hidden="true" />
    <span v-if="failed" class="fallback">暂无封面</span>
    <el-icon><VideoPlay /></el-icon>
  </span>
</template>

<script setup lang="ts">
import { onMounted, onBeforeUnmount, ref } from 'vue'
import { VideoPlay } from '@element-plus/icons-vue'
import { videoStreamUrl } from '@/api/learning'

const props = defineProps<{ id: number }>()
const box = ref<HTMLElement>()
const canvas = ref<HTMLCanvasElement>()
const failed = ref(false)
let observer: IntersectionObserver
let media: HTMLVideoElement | undefined
let disposed = false

function release() {
  if (!media) return
  media.onloadeddata = media.onerror = null
  media.removeAttribute('src')
  media.load()
  media = undefined
}

async function preview() {
  try {
    const url = await videoStreamUrl(props.id)
    if (disposed) return
    const video = media = document.createElement('video')
    video.muted = true
    video.playsInline = true
    video.preload = 'auto'
    video.onerror = () => { failed.value = true; release() }
    // Draw the first decoded frame at time zero, then stop buffering.
    video.onloadeddata = () => {
      const target = canvas.value
      if (target && video.videoWidth) {
        target.width = Math.min(640, video.videoWidth)
        target.height = Math.round(target.width * video.videoHeight / video.videoWidth)
        target.getContext('2d')?.drawImage(video, 0, 0, target.width, target.height)
      } else failed.value = true
      release()
    }
    video.src = url
  } catch { failed.value = true; release() }
}
onMounted(() => {
  observer = new IntersectionObserver(entries => {
    if (!entries.some(entry => entry.isIntersecting)) return
    observer.disconnect()
    void preview()
  }, { rootMargin: '150px' })
  observer.observe(box.value!)
})
onBeforeUnmount(() => { disposed = true; observer.disconnect(); release() })
</script>

<style scoped>
.cover { display:grid; place-items:center; position:relative; aspect-ratio:16/9; overflow:hidden; border-radius:12px; background:#182334; color:white; }
canvas { position:absolute; width:100%; height:100%; object-fit:contain; }
.el-icon { font-size:38px; filter:drop-shadow(0 1px 4px #0009); transition:transform .2s; }
.cover:hover .el-icon { transform:scale(1.15); }
.fallback { position:absolute; bottom:10%; font-size:12px; }
</style>
