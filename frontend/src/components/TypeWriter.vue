<script setup lang="ts">
// 拿到完整文字後在本地做打字機效果（不做 SSE 串流）
import { onBeforeUnmount, onMounted, ref, watch } from 'vue'

import { reduceMotion } from '@/motion'

const props = withDefaults(defineProps<{ text: string; speed?: number }>(), { speed: 55 })
const emit = defineEmits<{ done: [] }>()

const shown = ref('')
let timer: number | undefined

// 照「看起來是一個字」來切：表情符號由好幾個碼組成，切在中間會先冒出破碎的字
function split(text: string): string[] {
  if (!('Segmenter' in Intl)) return Array.from(text)
  return Array.from(new Intl.Segmenter('zh-Hant').segment(text), (s) => s.segment)
}

function start() {
  window.clearInterval(timer)
  shown.value = ''
  const letters = split(props.text)
  const startedAt = performance.now()
  timer = window.setInterval(() => {
    // 看過了多久，不是數第幾次：分頁放在背景時計時器一秒才響一次，回來要跟得上
    const i = Math.floor((performance.now() - startedAt) / props.speed)
    shown.value = letters.slice(0, i).join('')
    if (i >= letters.length) {
      window.clearInterval(timer)
      emit('done')
    }
  }, props.speed)
}

onMounted(start)
watch(() => props.text, start)
onBeforeUnmount(() => window.clearInterval(timer))
</script>

<template>
  <!-- 畫面安靜時游標不閃，字照樣一個一個出來：那是樹回話的節奏，不是裝飾 -->
  <span>{{ shown }}<span v-if="shown.length < text.length" class="cursor" :class="{ quiet: reduceMotion }"></span></span>
</template>

<style scoped>
.cursor {
  display: inline-block;
  width: 3px;
  height: 17px;
  background: currentColor;
  margin-left: 3px;
  vertical-align: middle;
  animation: ts-cursor 1s steps(1) infinite;
}

.cursor.quiet {
  animation: none;
}
</style>
