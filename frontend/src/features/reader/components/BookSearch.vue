<script setup lang="ts">
import { nextTick, onBeforeUnmount, onMounted, ref, watch } from 'vue'
import { ArrowDown, ArrowUp, List, LoaderCircle, Search, X } from 'lucide-vue-next'
import type { EpubEngine, RelocateEvent } from '../engine/EpubEngine'
import type { TextHit } from '../engine/bookSearch'

const props = defineProps<{ engine: EpubEngine; origin: RelocateEvent; night: boolean }>()
const emit = defineEmits<{ finish: [commit: boolean] }>()
const dialog = ref<HTMLDialogElement>()
const field = ref<HTMLInputElement>()
const query = ref('')
const whole = ref(false)
const hits = ref<TextHit[]>([])
const pending = ref(false)
const moving = ref(false)
const preview = ref(false)
const expanded = ref(true)
const selected = ref(-1)
const warning = ref('')
const error = ref('')

watch([query, whole], ([text, full], _, cleanup) => {
  selected.value = -1
  expanded.value = true
  hits.value = []
  warning.value = ''
  pending.value = !!text.trim()
  if (!pending.value) return
  const abort = new AbortController()
  const timer = window.setTimeout(async () => {
    try {
      const result = await props.engine.search(text, full ? null : props.origin, abort.signal)
      if (abort.signal.aborted) return
      hits.value = result.hits
      if (result.truncated) warning.value = '仅列出前 200 处匹配'
      else if (result.incomplete) warning.value = '部分正文无法定位，结果可能不完整'
    } catch {
      if (!abort.signal.aborted) warning.value = '未能完成检索，请重试'
    } finally {
      if (!abort.signal.aborted) pending.value = false
    }
  }, 200)
  cleanup(() => {
    window.clearTimeout(timer)
    abort.abort()
  })
})

async function locate(index: number) {
  const hit = hits.value[index]
  if (moving.value || !hit) return
  moving.value = true
  preview.value = true
  error.value = ''
  try {
    await props.engine.previewAt(hit.cfi, true)
    selected.value = index
    expanded.value = false
  } catch {
    selected.value = -1
    error.value = '定位失败，请选择其他结果或返回原页'
  } finally {
    moving.value = false
  }
}

function step(delta: number) {
  const n = hits.value.length
  if (!n) return
  void locate(selected.value < 0 ? (delta === 1 ? 0 : n - 1) : (selected.value + delta + n) % n)
}

async function restore() {
  if (!preview.value) return true
  moving.value = true
  try {
    await props.engine.previewAt(props.origin.cfi, false)
    preview.value = false
    error.value = ''
    selected.value = -1
    return true
  } catch {
    error.value = '原页恢复失败，请重试'
    return false
  } finally {
    moving.value = false
  }
}

async function toggleScope(full: boolean) {
  if (moving.value || full === whole.value) return
  if (await restore()) whole.value = full
}

async function close() {
  if (!moving.value && await restore()) emit('finish', false)
}

function handleKey(event: KeyboardEvent) {
  if (event.isComposing) return
  if (event.key === 'Enter' && event.target !== field.value) return
  if (!['ArrowDown', 'ArrowUp', 'Enter'].includes(event.key)) return
  event.preventDefault()
  step(event.key === 'ArrowUp' || event.shiftKey ? -1 : 1)
}

onMounted(async () => {
  dialog.value?.showModal()
  await nextTick()
  field.value?.focus()
})
onBeforeUnmount(() => {
  props.engine.clearSearchMark()
  dialog.value?.close()
})
</script>

<template>
  <dialog ref="dialog" aria-label="书内搜索" class="fixed inset-auto right-4 top-2 z-50 m-0 w-[424px] rounded-lg border p-0 shadow-lg backdrop:bg-transparent"
    :class="night ? 'border-[#4a4845] bg-[#252628] text-[#eeeae2]' : 'border-[#D9D8D2] bg-[#FCFBF9] text-[#252623]'"
    @cancel.prevent="close" @click.self="close" @keydown="handleKey">
    <div class="flex items-center gap-1 p-2 text-sm">
      <Search class="ml-2 shrink-0 opacity-65" :size="16" />
      <input ref="field" v-model="query" :readonly="moving" type="text" aria-label="搜索正文" placeholder="搜索正文" maxlength="100"
        class="h-8 min-w-0 flex-1 bg-transparent px-2 outline-none" @input="expanded = true" />
      <span role="status" class="shrink-0 text-xs tabular-nums opacity-70">
        <LoaderCircle v-if="pending || moving" :size="14" class="animate-spin" />
        <template v-else-if="query.trim()">{{ selected >= 0 ? (selected + 1) + ' / ' : '' }}{{ hits.length }}</template>
      </span>
      <button type="button" title="上一处" aria-label="上一处" :disabled="!hits.length || moving" @click="step(-1)"><ArrowUp :size="16" /></button>
      <button type="button" title="下一处" aria-label="下一处" :disabled="!hits.length || moving" @click="step(1)"><ArrowDown :size="16" /></button>
      <button type="button" title="匹配列表" aria-label="匹配列表" :aria-expanded="expanded" :disabled="moving" @click="expanded = !expanded"><List :size="16" /></button>
      <button type="button" title="关闭搜索" aria-label="关闭搜索" :disabled="moving" @click="close"><X :size="16" /></button>
    </div>
    <div v-if="expanded" class="border-t border-current/10">
      <div class="flex items-center gap-2 px-4 py-2 text-xs">
        <button v-for="scope in [false, true]" :key="String(scope)" type="button" class="rounded px-3" :aria-pressed="whole === scope" :disabled="moving" @click="toggleScope(scope)">{{ scope ? '整本书' : '已读防剧透' }}</button>
        <span v-if="whole" class="opacity-75">可能包含未读内容</span>
      </div>
      <p v-if="warning" class="px-4 pb-3 text-xs">{{ warning }}</p>
      <p v-else-if="query.trim() && !pending && !hits.length" class="px-4 py-6 text-center text-sm opacity-75">当前范围内没有找到匹配内容</p>
      <ol class="thin-scrollbar max-h-[48vh] divide-y divide-current/10 overflow-y-auto">
        <li v-for="(hit, i) in hits" :key="hit.cfi">
          <button type="button" :disabled="moving" class="block w-full px-4 py-3 text-left hover:bg-current/5" @click="locate(i)">
            <span class="block truncate text-xs opacity-70">{{ hit.title }}</span>
            <span class="mt-1 line-clamp-2 break-words font-serif text-sm leading-6">{{ hit.before }}<mark class="bg-[#f1d88e] text-[#352910]">{{ hit.match }}</mark>{{ hit.after }}</span>
          </button>
        </li>
      </ol>
    </div>
    <p v-if="error" role="alert" class="p-3 text-xs">{{ error }}</p>
    <div v-if="preview" class="flex items-center justify-between gap-3 border-t border-current/10 p-3 text-xs">
      <span class="min-w-0 flex-1 truncate">{{ hits[selected]?.title ?? '预览中' }}</span>
      <button type="button" class="underline underline-offset-4" :disabled="moving" @click="close">返回原页</button>
      <button type="button" class="rounded bg-[#365F50] px-3 text-white" :disabled="moving || selected < 0" @click="emit('finish', true)">从这里继续读</button>
    </div>
  </dialog>
</template>

<style scoped>
button { min-height: 30px; }
button[title] { display: grid; width: 28px; place-items: center; border-radius: 4px; }
button[title]:hover { background: #82847722; }
button[aria-pressed=true] { background: #365f50; color: white; }
button:disabled { opacity: 0.45; }
</style>
