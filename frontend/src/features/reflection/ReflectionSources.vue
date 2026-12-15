<script setup lang="ts">
import { ref } from 'vue'
import { getSources, type ReflectionSource } from './reflectionApi'

const props = defineProps<{ id: number }>()
const open = ref(false)
const items = ref<Partial<ReflectionSource>[]>([])
const loading = ref(false)
const failed = ref(false)
async function load() {
  items.value = []
  failed.value = false
  loading.value = true
  try { items.value = await getSources(props.id) }
  catch { failed.value = true }
  finally { loading.value = false }
}
function toggle() {
  open.value = !open.value
  if (open.value) void load()
}
</script>

<template>
  <div class="mt-3 text-xs leading-5 text-[#55534E]">
    <button :disabled="loading" class="focus-ring text-[#365f50] underline underline-offset-4" :aria-expanded="open" @click="toggle">
      {{ open ? '收起来源' : '查看来源' }}
    </button>
    <template v-if="open">
      <p v-if="loading" role="status">正在核对来源…</p>
      <p v-else-if="failed" role="alert">无法加载来源 <button class="underline" @click="load">重试</button></p>
      <p v-else-if="!items.length">这篇札记没有关联来源</p>
      <div v-for="(source, i) in items" :key="i" class="mt-2 border-l-2 border-[#B6C8BD] pl-3">
        <template v-if="source.bookId && source.type">
          <p>[{{ source.label }}] {{ source.type === 'PASSAGE' ? '原文' : source.type === 'NOTE' ? '划线与批注' : '札记' }} · 《{{ source.bookTitle }}》 {{ source.chapterTitle }}</p>
          <p v-if="source.excerpt" class="my-1 break-words">{{ source.excerpt }}</p>
          <RouterLink v-if="source.type === 'REFLECTION'" class="underline" :to="{ name: 'book', params: { bookId: source.bookId }, query: { tab: 'reflections', reflection: source.refId } }">查看札记</RouterLink>
          <RouterLink v-else-if="source.cfi || source.spineIndex" class="underline"
            :to="{ name: 'reader', params: { bookId: source.bookId }, query: source.cfi ? { cfi: source.cfi } : { spine: source.spineIndex } }">
            {{ source.cfi ? '回看原文' : '回看原文（章级定位）' }}
          </RouterLink>
          <span v-else>暂无可用位置</span>
        </template>
        <p v-else>来源已失效</p>
      </div>
    </template>
  </div>
</template>
