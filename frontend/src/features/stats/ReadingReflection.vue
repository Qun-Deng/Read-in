<script setup lang="ts">
import { computed } from 'vue'
import { useMutation, useQueryClient } from '@tanstack/vue-query'
import { LoaderCircle, RefreshCw, Sparkles } from 'lucide-vue-next'

import { generateReview, patternsQuery, type ReviewPeriod } from '@/features/review/reviewApi'
import { ApiError } from '@/shared/api/api-error'

const props = defineProps<{ range: ReviewPeriod }>()
const cache = useQueryClient()
const { mutate, data, error, isPending } = useMutation({ mutationFn: generateReview, retry: false })
const label = computed(() => props.range.period === 'DAY' ? '日回顾' : '周回顾')
const message = computed(() => {
  const code = error.value instanceof ApiError ? error.value.code : 0
  if (code === 409) return '这段时间的回顾正在生成，请稍后再试。'
  if (code === 504) return '生成超时，请重试。'
  if (code === 503) return 'AI 服务暂不可用。'
  return '暂时无法生成回顾。'
})

function generate() {
  mutate(props.range, {
    onSuccess: (result, range) => {
      cache.setQueryData(patternsQuery(range).queryKey, result.patterns)
    },
  })
}
</script>

<template>
  <div class="mt-6" aria-live="polite">
    <div v-if="data?.reflection" class="border-l-2 border-[#1A1918] pl-5">
      <h3 class="flex items-center gap-2 text-xs text-[#7A7770]"><Sparkles :size="14" /> AI {{ label }}</h3>
      <p class="mt-2 max-w-prose whitespace-pre-wrap font-serif text-lg leading-relaxed [overflow-wrap:anywhere]">{{ data.reflection }}</p>
    </div>
    <div v-else class="flex flex-wrap items-center gap-3">
      <button type="button" :disabled="isPending"
        class="focus-ring flex items-center gap-2 rounded bg-[#1A1918] px-4 py-2.5 text-sm text-[#FCFBF9] hover:bg-[#393733] disabled:opacity-60"
        @click="generate">
        <LoaderCircle v-if="isPending" :size="15" class="animate-spin" />
        <RefreshCw v-else-if="error" :size="15" />
        <Sparkles v-else :size="15" />
        {{ isPending ? '正在生成' : error ? '重试' : '生成' }}{{ label }}
      </button>
      <span v-if="error" role="alert" class="text-sm text-[#7A7770]">{{ message }}</span>
    </div>
  </div>
</template>
