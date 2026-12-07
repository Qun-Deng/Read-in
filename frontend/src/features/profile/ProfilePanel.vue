<script setup lang="ts">
import { computed } from 'vue'
import {
  ArrowUpRight,
  ChartColumn,
  LoaderCircle,
  UserRound,
  Waves,
} from 'lucide-vue-next'
import { useQuery } from '@tanstack/vue-query'

import { ApiError } from '@/shared/api/api-error'
import { profileQuery } from './profileApi'
import {
  confidencePercent,
  EVIDENCE_TYPE_LABELS,
  FACET_TYPE_LABELS,
  formatProfileDate,
  STANCE_LABELS,
} from './profileView'

const {
  data: profile,
  error,
  isError,
  isPending,
  refetch,
} = useQuery(profileQuery())
const errorMessage = computed(() => (
  error.value instanceof ApiError
    ? error.value.message
    : '读者画像暂时无法加载'
))
</script>

<template>
  <div v-if="isPending" class="grid min-h-[520px] place-items-center" role="status">
    <div class="text-center">
      <LoaderCircle class="mx-auto animate-spin text-[#7A7770]" :size="24" aria-hidden="true" />
      <p class="mt-3 text-xs tracking-[0.08em] text-[#7A7770]">正在整理画像</p>
    </div>
  </div>

  <div v-else-if="isError" class="grid min-h-[520px] place-items-center text-center" role="alert">
    <div>
      <p class="font-serif text-2xl">读者画像暂时无法加载</p>
      <p class="mt-3 text-sm text-[#7A7770]">{{ errorMessage }}</p>
      <button type="button" class="focus-ring mt-6 rounded bg-[#1A1918] px-5 py-2.5 text-sm text-white" @click="refetch()">
        重新加载
      </button>
    </div>
  </div>

  <template v-else-if="profile">
    <section class="mt-7 border-b border-[#E5E2DC] pb-8" aria-labelledby="explicit-profile-heading">
      <div class="flex flex-wrap items-end justify-between gap-4">
        <div>
          <h2 id="explicit-profile-heading" class="font-serif text-2xl">明确偏好</h2>
          <p class="mt-2 text-xs text-[#8C8881]">
            画像版本 {{ profile.version }} · {{ formatProfileDate(profile.updatedAt) }}
          </p>
        </div>
        <RouterLink to="/stats" class="focus-ring inline-flex items-center gap-1.5 text-xs text-[#7A7770] hover:text-[#1A1918]">
          <ChartColumn :size="14" aria-hidden="true" />
          阅读统计
        </RouterLink>
      </div>

      <div v-if="profile.explicitPreferences.length" class="mt-5 border-t border-[#E5E2DC]">
        <article
          v-for="facet in profile.explicitPreferences"
          :key="facet.id"
          class="grid gap-2 border-b border-[#E5E2DC] py-4 sm:grid-cols-[120px_minmax(0,1fr)_72px] sm:items-center"
        >
          <p class="text-[11px] tracking-[0.08em] text-[#8C8881]">{{ FACET_TYPE_LABELS[facet.type] }}</p>
          <p class="min-w-0 break-words font-serif text-xl">{{ facet.value }}</p>
          <span
            class="w-fit border border-[#D8D4CC] px-2 py-1 text-[10px]"
            :class="facet.stance === 'LIKE' ? 'text-[#3E5141]' : facet.stance === 'DISLIKE' ? 'text-[#8B4940]' : 'text-[#7A7770]'"
          >
            {{ STANCE_LABELS[facet.stance] }}
          </span>
        </article>
      </div>
      <div v-else class="mt-6 flex items-start gap-3 border-l-2 border-[#D8D4CC] pl-4">
        <UserRound class="mt-0.5 shrink-0 text-[#8C8881]" :size="18" aria-hidden="true" />
        <div>
          <p class="text-sm">还没有明确偏好</p>
          <p class="mt-1 text-xs leading-5 text-[#7A7770]">可以从主题、类型或阅读目标开始补充。</p>
        </div>
      </div>
    </section>

    <section class="mt-8" aria-labelledby="inferred-profile-heading">
      <div class="flex flex-wrap items-end justify-between gap-4">
        <div>
          <h2 id="inferred-profile-heading" class="font-serif text-2xl">推断画像</h2>
          <p class="mt-2 text-xs text-[#8C8881]">来自阅读、笔记、书目与已保存回声</p>
        </div>
        <RouterLink to="/echoes" class="focus-ring inline-flex items-center gap-1.5 text-xs text-[#7A7770] hover:text-[#1A1918]">
          <Waves :size="14" aria-hidden="true" />
          跨书回声
        </RouterLink>
      </div>

      <div v-if="profile.inferredFacets.length" class="mt-5 border-t border-[#E5E2DC]">
        <article
          v-for="facet in profile.inferredFacets"
          :key="facet.id"
          class="border-b border-[#E5E2DC] py-5"
        >
          <div class="grid gap-3 sm:grid-cols-[120px_minmax(0,1fr)]">
            <div>
              <p class="text-[11px] tracking-[0.08em] text-[#8C8881]">{{ FACET_TYPE_LABELS[facet.type] }}</p>
              <p v-if="confidencePercent(facet.confidence) !== null" class="mt-2 text-[10px] tabular-nums text-[#9A968F]">
                置信度 {{ confidencePercent(facet.confidence) }}%
              </p>
            </div>
            <div class="min-w-0">
              <div class="flex flex-wrap items-baseline gap-x-3 gap-y-1">
                <p class="min-w-0 break-words font-serif text-xl">{{ facet.statement || facet.value }}</p>
                <span class="text-[10px] text-[#7A7770]">{{ STANCE_LABELS[facet.stance] }}</span>
              </div>
              <div
                v-if="confidencePercent(facet.confidence) !== null"
                class="mt-3 h-1 w-full max-w-[280px] bg-[#EEEAE3]"
                role="progressbar"
                aria-label="推断置信度"
                aria-valuemin="0"
                aria-valuemax="100"
                :aria-valuenow="confidencePercent(facet.confidence) ?? 0"
              >
                <div class="h-full bg-[#777168]" :style="{ width: `${confidencePercent(facet.confidence)}%` }" />
              </div>
              <div v-if="facet.evidence.length" class="mt-4 flex flex-wrap gap-2">
                <span
                  v-for="evidence in facet.evidence"
                  :key="`${evidence.type}-${evidence.sourceId}`"
                  class="max-w-full border border-[#E5E2DC] px-2 py-1 text-[10px] leading-4 text-[#7A7770] [overflow-wrap:anywhere]"
                >
                  {{ EVIDENCE_TYPE_LABELS[evidence.type] }} · {{ evidence.label }}
                </span>
              </div>
            </div>
          </div>
        </article>
      </div>
      <div v-else class="mt-6 flex items-start justify-between gap-5 border-l-2 border-[#D8D4CC] pl-4">
        <div>
          <p class="text-sm">还没有形成稳定的推断画像</p>
          <p class="mt-1 text-xs leading-5 text-[#7A7770]">继续阅读并留下笔记后，这里会逐步成形。</p>
        </div>
        <ArrowUpRight class="shrink-0 text-[#9A968F]" :size="18" aria-hidden="true" />
      </div>
    </section>
  </template>
</template>
