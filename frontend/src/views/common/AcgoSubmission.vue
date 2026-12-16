<template>
  <a v-if="url" :href="url" target="_blank" rel="noopener noreferrer" :title="hint">
    {{ record.title || '题目 ' + record.question }} ↗
  </a>
  <span v-else>{{ record.title || '题目 ' + record.question }}</span>
  <small v-if="url && record.source === '作业'">多次提交请按时间选择版本</small>
</template>

<script setup lang="ts">
import { computed } from 'vue'
import { submissionUrl, type Attempt } from './acgoAttempt'

const props = defineProps<{ record: Attempt; memberId: string; teamId?: string }>()
const url = computed(() => submissionUrl(props.record, props.memberId, props.teamId))
const hint = computed(() => '在 ACGO 查看提交 · ' + props.record.day + ' ' + props.record.time)
</script>

<style scoped>
a { color:var(--el-color-primary); text-decoration:none; overflow-wrap:anywhere }
a:hover, a:focus-visible { text-decoration:underline }
small { display:block; color:var(--text-muted); line-height:1.5 }
</style>
