<template>
  <span class="reply-text">
    <template v-for="(part, index) in parts" :key="index">
      <strong v-if="part.bold">{{ part.text }}</strong>
      <template v-else>{{ part.text }}</template>
    </template>
  </span>
</template>

<script setup>
import { computed } from 'vue'

const props = defineProps({ content: { type: String, default: '' } })

// 将模型回复中的 Markdown 加粗片段交给 Vue 渲染，其余内容保持普通文本。
const parts = computed(() => {
  const text = props.content || ''
  const result = []
  const bold = /\*\*([^*\n]+)\*\*/g
  let start = 0
  for (const match of text.matchAll(bold)) {
    if (match.index > start) result.push({ text: text.slice(start, match.index), bold: false })
    result.push({ text: match[1], bold: true })
    start = match.index + match[0].length
  }
  if (start < text.length || !result.length) result.push({ text: text.slice(start), bold: false })
  return result
})
</script>

<style scoped>
.reply-text { white-space: pre-wrap; }
</style>
