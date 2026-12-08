<template>
  <el-dialog v-model="visible" :title="title" width="min(92vw, 900px)" @close="clear">
    <video v-if="url" :src="url" controls autoplay playsinline @error="failed = true" />
    <p v-if="failed">无法播放视频，请检查文件格式或重新打开视频。</p>
    <p v-else-if="!url">视频加载中…</p>
  </el-dialog>
</template>

<script setup lang="ts">
import { ref } from 'vue'

const visible = ref(false), title = ref(''), url = ref(''), failed = ref(false)
let sequence = 0

function clear() {
  sequence++
  url.value = ''
  failed.value = false
}

async function play(name: string, load: () => Promise<string>) {
  clear()
  const current = sequence
  title.value = name
  visible.value = true
  try {
    const src = await load()
    if (current === sequence) url.value = src
  } catch {
    if (current === sequence) failed.value = true
  }
}

defineExpose({ play })
</script>

<style scoped>
video { display: block; width: 100%; max-height: 70vh; background: black; }
</style>
