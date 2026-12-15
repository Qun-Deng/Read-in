<script setup lang="ts">
import { ref } from 'vue'
import { memorySources, type MemoryContext } from './memoryApi'

const props = defineProps<{ id: number }>()
const context = ref<MemoryContext>()
const pending = ref(false)
const failed = ref(false)
const open = ref(false)
async function load(earlier = false) {
  if (pending.value) return
  pending.value = true
  failed.value = false
  try {
    const previous = earlier ? context.value?.messages : undefined
    const data = await memorySources(props.id, previous?.[0]?.id)
    context.value = { ...data, messages: [...data.messages, ...(previous ?? [])] }
  } catch {
    failed.value = true
  } finally {
    pending.value = false
  }
}
function toggle() {
  open.value = !open.value
  context.value = undefined
  if (open.value) void load()
}
</script>

<template>
  <div class="mt-2 text-xs leading-5 text-[#525D56]">
    <button :disabled="pending" class="focus-ring underline underline-offset-4" :aria-expanded="open" @click="toggle">
      {{ open ? '收起来源' : '来源书与原会话' }}
    </button>
    <div v-if="open" class="mt-2 max-h-72 space-y-2 overflow-auto">
      <p v-if="pending" role="status">正在加载…</p>
      <p v-if="failed" role="alert">读取失败 <button class="underline" @click="load(!!context)">重试</button></p>
      <template v-if="context">
        <a v-for="book in context.books" :key="book.id" :href="'/books/' + book.id" class="underline">《{{ book.title }}》</a>
        <p v-if="!context.books.length">无可用来源书</p>
        <p v-if="!context.messages.length">原会话已删除或未记录</p>
        <button v-if="context.hasMore && !failed" class="block underline" :disabled="pending" @click="load(true)">更早的对话</button>
        <p v-for="message in context.messages" :key="message.id" class="whitespace-pre-line break-words border-l-2 pl-2">
          <strong>{{ message.role === 'USER' ? '我' : '伴读' }}：</strong>{{ message.content }}
        </p>
      </template>
    </div>
  </div>
</template>
