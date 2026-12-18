<script setup lang="ts">
import { computed, nextTick, onBeforeUnmount, ref, shallowRef } from 'vue'
import { useQueryClient } from '@tanstack/vue-query'
import { ArrowLeft, ArrowUp, BookOpen, Check, Feather, Library, LoaderCircle, Square } from 'lucide-vue-next'
import {
  closeReadingLink, confirmAgentProposal, streamReadingAgent,
  type ReadingAgentDone, type ReadingAgentRequest, type ReadingLink,
} from '@/features/agent/agentApi'
import TurnUsageMeta from '@/features/agent/TurnUsageMeta.vue'
import { ApiError } from '@/shared/api/api-error'
import MarkdownContent from '@/shared/markdown/MarkdownContent.vue'
import ReflectionEditor from '@/features/reflection/ReflectionEditor.vue'
import { confirmEdited } from '@/features/reflection/reflectionApi'

export interface LinkOrigin {
  bookId: number
  requestId: string
  excerpt: string
  question: string
}

const props = defineProps<{ origin: LinkOrigin }>()
const emit = defineEmits<{ back: [] }>()
const cache = useQueryClient()
const turns = ref<{ step: ReadingLink['step'], question: string, answer: ReadingAgentDone }[]>([])
const last = computed(() => turns.value.at(-1))
const session = ref<number>()
const target = ref<number>()
const include = ref(false)
const lastIncluded = ref(false)
const question = ref(props.origin.question || '我以前读过的书里，有没有类似的人物或观点？')
const active = shallowRef<AbortController>()
const retry = shallowRef<ReadingAgentRequest>()
const progress = ref('')
const error = ref('')
const saving = ref(false)
const saved = ref(false)
const editing = ref(false)
const scroller = ref<HTMLElement>()
const candidates = computed(() => turns.value[0]?.answer.citations.filter(c =>
  c.bookId !== props.origin.bookId && c.type === 'PASSAGE') ?? [])
const proposal = computed(() => last.value?.answer.actions?.find(a => a.type === 'DRAFT_REFLECTION'))
const canCompare = computed(() => Boolean(target.value) && !proposal.value)
const includeRequest = /(?:结合|参考|使用|带上|加上|看看|对照)(?:一下)?(?:我(?:的)?)?(?:这两处的)?(?:划线|摘录)/
const excludeRequest = /(?:不|别|无须|无需|去掉|排除|忽略|不要).{0,10}(?:划线|摘录)|只看原文/
const draftRequest = /^(?:请|帮我|请帮我)?(?:把(?:这些|刚才的内容|它们|上面的比较))?(?:整理|生成|写|保存)(?:成|一篇|成一篇|为|为一篇|成一条)?(?:读书)?札记(?:草稿)?[。！!]?$/u
let closed = false

async function toBottom() {
  await nextTick()
  if (scroller.value) scroller.value.scrollTop = scroller.value.scrollHeight
}

function leave() {
  if (closed) return
  closed = true
  active.value?.abort()
  if (session.value) void closeReadingLink(session.value).catch(() => undefined)
}
onBeforeUnmount(leave)

function back() {
  leave()
  emit('back')
}

async function run(request: ReadingAgentRequest) {
  if (active.value || closed) return
  const controller = new AbortController()
  active.value = controller
  error.value = ''
  retry.value = undefined
  progress.value = '正在核对原文…'
  void toBottom()
  try {
    const result = await streamReadingAgent(request, controller.signal, {
      onMeta: meta => { session.value = meta.sessionId },
      onText: () => {},
      onStep: step => { progress.value = step.summary || step.label },
    })
    if (controller.signal.aborted) return
    session.value = result.sessionId
    const step = request.readingLink!.step
    turns.value.push({ step, question: request.question, answer: result })
    if (step === 'DISCOVER' && candidates.value.length === 1) target.value = candidates.value[0]!.bookId
    if (step === 'COMPARE') lastIncluded.value = request.readingLink!.useHighlights
    question.value = ''
    void cache.invalidateQueries({ queryKey: ['assistant-sessions'] })
    void cache.invalidateQueries({ queryKey: ['assistant-conversation', result.sessionId] })
  } catch (cause) {
    if (controller.signal.aborted) return
    const status = cause instanceof ApiError ? cause.code : 0
    if (status === 0 || status === 504) retry.value = request
    error.value = status === 409 || status === 410 ? '这次联想已结束，请返回本书重新发起。'
      : '暂时没能完成联想，请返回本书重试。'
  } finally {
    active.value = undefined
    progress.value = ''
    void toBottom()
  }
}

function submit(draft = false) {
  if (active.value || error.value || proposal.value) return
  const text = question.value.trim()
  const first = !last.value
  if (!first && !canCompare.value) return
  const makeDraft = last.value?.step === 'COMPARE' && (draft || draftRequest.test(text))
  if (makeDraft && lastIncluded.value !== include.value) return
  const step = first ? 'DISCOVER' : makeDraft ? 'DRAFT' : 'COMPARE'
  if (first && !text) return
  if (step === 'COMPARE') {
    if (excludeRequest.test(text)) include.value = false
    else if (includeRequest.test(text)) include.value = true
  }
  void run({
    sessionId: session.value, requestId: crypto.randomUUID(), replyTo: last.value?.answer.requestId,
    question: draft ? '整理成一篇札记草稿。' : text || (include.value ? '结合我的划线比较一下。' : '比较这两处原文的异同。'),
    scope: { level: 'LIBRARY', spoilerGuard: false },
    readingLink: {
      step, originRequestId: props.origin.requestId, sourceBookId: props.origin.bookId,
      targetBookId: target.value, allowShelf: true, useHighlights: makeDraft ? lastIncluded.value : !first && include.value,
    },
  })
}

function confirmed() {
  editing.value = false
  saved.value = true
  for (const key of ['reflections', 'materials', 'home']) void cache.invalidateQueries({ queryKey: [key] })
}

function actionIndex() {
  return last.value!.answer.actions!.findIndex(a => a.type === 'DRAFT_REFLECTION')
}

async function saveEdited(content: string) {
  const result = await confirmEdited(last.value!.answer.requestId, actionIndex(), proposal.value!.payload!, content)
  return result.resourceId
}

async function save() {
  const action = proposal.value
  const answer = last.value?.answer
  if (!action?.payload || !answer?.requestId || action.receipt || saving.value || saved.value) return
  saving.value = true
  error.value = ''
  try {
    await confirmAgentProposal(action.type, action.payload, answer.requestId, actionIndex())
    confirmed()
  } catch (e) {
    error.value = e instanceof ApiError && e.code === 409
      ? '草稿已失效，请返回本书重新联想。' : '暂时未能确认保存，请重试。'
  } finally {
    saving.value = false
  }
}
</script>

<template>
  <section class="flex min-h-0 flex-1 flex-col" aria-label="跨书联想" data-testid="linked-reading">
    <header class="flex shrink-0 items-center gap-3 border-b border-[#e5e2dc] px-5 py-3">
      <button type="button" class="focus-ring inline-flex items-center gap-1 py-1 text-xs" :disabled="saving" @click="back">
        <ArrowLeft :size="15" />返回本书
      </button>
      <span class="ml-auto inline-flex items-center gap-1 text-xs text-[#406a55]"><Library :size="15" />跨书联想</span>
    </header>
    <div ref="scroller" class="min-h-0 flex-1 space-y-5 overflow-y-auto px-5 py-5 [overflow-wrap:anywhere]">
      <div>
        <p class="mb-2 text-xs text-[#777168]">从本书原文出发</p>
        <blockquote class="line-clamp-4 border-l-2 border-[#50806a] pl-3 font-serif text-sm leading-6">{{ origin.excerpt }}</blockquote>
      </div>
      <div v-if="!last && !active" class="space-y-4">
        <label class="block text-sm">
          想找哪些联系？
          <textarea v-model="question" maxlength="500" rows="3" class="focus-ring mt-2 block w-full resize-none rounded border border-[#d8d4cc] bg-transparent px-3 py-2 text-sm leading-6" />
        </label>
        <p class="text-sm leading-6 text-[#5f5c56]">
          本书只用上面的引文。其他读过的书会检索全书，可能包含未读内容。联想将单独保存在书架对话中，不会自动读取个人划线。
        </p>
        <div class="flex flex-wrap items-center gap-3">
          <button type="button" class="focus-ring rounded bg-[#365f50] px-4 py-2.5 text-sm text-white disabled:opacity-50"
            :disabled="!question.trim() || !!error" @click="submit()">允许并查找</button>
          <button type="button" class="focus-ring px-3 py-2 text-sm" @click="back">取消</button>
        </div>
      </div>
      <article v-for="turn in turns" :key="turn.answer.requestId" class="space-y-3">
        <p class="border-r-2 border-[#d8d4cc] pr-3 text-right text-sm">{{ turn.question }}</p>
        <MarkdownContent :content="turn.answer.content" size="compact" />
        <details v-if="turn.answer.citations.length" class="text-xs leading-5 text-[#625e56]">
          <summary class="cursor-pointer text-[#365f50]">查看依据 · {{ turn.answer.citations.length }} 条</summary>
          <blockquote v-for="ref in turn.answer.citations" :key="ref.label"
            class="mt-2 border-l-2 border-[#b7c8bc] pl-3">
            <span class="block text-[#365f50]">[{{ ref.label }}] {{ ref.type === 'NOTE' ? '我的划线' : '原文' }} · {{ ref.bookTitle }} {{ ref.chapterTitle }}</span>
            {{ ref.excerpt }}
            <a v-if="ref.bookId && (ref.cfi || ref.spineIndex)" class="block underline" target="_blank" rel="noopener"
              :href="'/read/' + ref.bookId + (ref.cfi ? '?cfi=' + encodeURIComponent(ref.cfi) : '?spine=' + ref.spineIndex)">
              {{ ref.cfi ? '回看原文' : '回看原文（章级定位）' }}
            </a>
          </blockquote>
        </details>
        <TurnUsageMeta v-if="turn.answer.usage" :usage="turn.answer.usage" />
      </article>
      <fieldset v-if="last?.step === 'DISCOVER' && candidates.length && !active" class="space-y-2">
        <legend class="pb-1 text-xs text-[#777168]">选择要对照的书</legend>
        <label v-for="candidate in candidates" :key="candidate.bookId"
          class="flex cursor-pointer items-center gap-2 rounded border px-3 py-2.5 text-sm"
          :class="target === candidate.bookId ? 'border-[#6f937e] bg-[#f0f5f1]' : 'border-[#e5e2dc]'">
          <input v-model="target" type="radio" name="linked-book" class="accent-[#365f50]" :value="candidate.bookId">
          <BookOpen class="shrink-0" :size="15" />
          <span>{{ candidate.bookTitle }}<span v-if="candidate.chapterTitle" class="ml-1 text-xs text-[#777168]">· {{ candidate.chapterTitle }}</span></span>
        </label>
      </fieldset>
      <p v-if="active" role="status" class="flex items-center gap-2 text-sm"><LoaderCircle class="animate-spin" :size="15" />{{ progress }}</p>
      <p v-if="error" role="alert" class="text-sm text-[#924b39]">{{ error }}
        <button v-if="retry" type="button" class="focus-ring ml-1 underline" @click="run(retry)">重试原请求</button>
      </p>
    </div>
    <footer v-if="active || proposal || (last && candidates.length && !error)" class="shrink-0 space-y-3 border-t border-[#e5e2dc] px-5 py-4">
      <button v-if="active" type="button" class="focus-ring inline-flex items-center gap-2 text-sm" @click="back">
        <Square :size="14" />停止并返回本书
      </button>
      <template v-else-if="proposal">
        <p v-if="saved || proposal.receipt" role="status" class="inline-flex items-center gap-2 text-sm text-[#365f50]"><Check :size="16" />札记已保存到本书</p>
        <p v-else-if="!last?.answer.requestId || !proposal.payload" role="alert" class="text-sm text-[#924b39]">缺少原提案，无法保存。</p>
        <div v-else class="flex flex-wrap items-center gap-3">
          <p class="w-full text-xs text-[#777168]">{{ proposal.summary }}</p>
          <button type="button" class="focus-ring py-2 text-sm underline" :disabled="saving" @click="editing = true">编辑草稿</button>
          <ReflectionEditor v-if="editing && last" :book-id="origin.bookId"
            :book-title="last.answer.citations.find(c => c.bookId === origin.bookId)?.bookTitle || '本书'"
            :draft="{ key: 'linked.' + last.answer.requestId, initial: String(proposal.payload?.content ?? ''), submit: saveEdited }"
            @confirmed="confirmed" @close="editing = false">
            <template #sources>
              <p v-for="item in last.answer.citations" :key="item.label">[{{ item.label }}] {{ item.type === 'NOTE' ? '划线' : '原文' }} · {{ item.bookTitle }}：{{ item.excerpt }}</p>
            </template>
          </ReflectionEditor>
          <button type="button" class="focus-ring rounded bg-[#365f50] px-4 py-2 text-sm text-white" :disabled="saving" @click="save">{{ saving ? '保存中…' : '确认保存札记' }}</button>
          <button type="button" class="focus-ring py-2 text-sm" :disabled="saving" @click="back">放弃草稿</button>
        </div>
      </template>
      <template v-else>
        <div class="flex flex-wrap items-center justify-between gap-2">
          <label class="inline-flex items-center gap-2 text-xs">
            <input v-model="include" class="accent-[#365f50]" type="checkbox" />结合这两处的划线
          </label>
          <span v-if="last?.step === 'COMPARE' && include !== lastIncluded" class="text-xs text-[#777168]">范围已变更，请重新比较</span>
          <button v-else-if="last?.step === 'COMPARE'" class="focus-ring inline-flex items-center gap-1 text-xs text-[#365f50]"
            type="button" @click="submit(true)"><Feather :size="14" />整理成札记</button>
        </div>
        <form class="flex items-center gap-2" @submit.prevent="submit()">
          <input v-model="question" class="focus-ring min-w-0 flex-1 rounded border border-[#d8d4cc] bg-transparent px-3 py-2 text-sm"
            aria-label="跨书追问" maxlength="500" placeholder="比较这两处原文的异同">
          <button class="focus-ring inline-flex items-center gap-1 rounded bg-[#1a1918] px-3 py-2 text-sm text-white disabled:opacity-50"
            :disabled="!canCompare || (last?.step === 'COMPARE' && include !== lastIncluded && draftRequest.test(question.trim()))" type="submit">
            <ArrowUp :size="14" />{{ last?.step === 'COMPARE' && include === lastIncluded ? '追问' : '比较' }}
          </button>
        </form>
      </template>
    </footer>
  </section>
</template>
