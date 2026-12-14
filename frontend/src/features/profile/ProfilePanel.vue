<script setup lang="ts">
import { computed, ref } from 'vue'
import {
  ArrowUpRight,
  ChartColumn,
  LoaderCircle,
  Pencil,
  Plus,
  RefreshCw,
  Trash2,
  UserRound,
  Waypoints,
} from 'lucide-vue-next'
import { useQuery, useQueryClient } from '@tanstack/vue-query'

import { ApiError } from '@/shared/api/api-error'
import ConfirmModal from '@/shared/components/ConfirmModal.vue'
import PreferenceEditor from './PreferenceEditor.vue'
import {
  createPreference,
  deletePreference,
  profileQuery,
  refreshProfile,
  updatePreference,
  type PreferencePayload,
  type ProfileFacet,
  type ReaderProfile,
} from './profileApi'
import {
  confidencePercent,
  EVIDENCE_TYPE_LABELS,
  evidenceTarget,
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
const queryClient = useQueryClient()
const editorOpen = ref(false)
const editingFacet = ref<ProfileFacet | null>(null)
const saving = ref(false)
const formError = ref('')
const deleteTarget = ref<ProfileFacet | null>(null)
const deleting = ref(false)
const deleteError = ref('')
const notice = ref('')
const refreshing = ref(false)
const refreshMessage = ref('')
const refreshTone = ref<'success' | 'error'>('success')
let refreshRequestId: string | null = null
const errorMessage = computed(() => (
  error.value instanceof ApiError
    ? error.value.userMessage
    : '读者画像暂时无法加载'
))

function apiMessage(cause: unknown, fallback: string): string {
  if (!(cause instanceof ApiError)) return fallback
  if (cause.code === 0) return '网络连接中断，请稍后重试'
  if (cause.code === 404) return '这条偏好已不存在'
  if (cause.code === 409 && /equivalent profile preference/i.test(cause.message)) {
    return '相同类型、内容和态度已经存在'
  }
  if (cause.code === 409 && /too many explicit profile preferences/i.test(cause.message)) {
    return '最多可保存 50 条明确偏好'
  }
  return cause.userMessage || fallback
}

function refreshErrorMessage(cause: unknown): string {
  if (!(cause instanceof ApiError)) return '画像刷新失败，请稍后重试'
  if (cause.code === 0) return '网络连接中断，可重试本次刷新'
  if (cause.code === 409) return '画像正在刷新，请稍后重试'
  if (cause.code === 503) return '画像服务尚未配置'
  if (cause.code === 504) return '画像推断超时，请重试'
  return cause.userMessage || '画像刷新失败，请稍后重试'
}

function openCreate(): void {
  editingFacet.value = null
  formError.value = ''
  editorOpen.value = true
}

function openEdit(facet: ProfileFacet): void {
  editingFacet.value = facet
  formError.value = ''
  editorOpen.value = true
}

function closeEditor(): void {
  if (saving.value) return
  editorOpen.value = false
  editingFacet.value = null
  formError.value = ''
}

async function savePreference(payload: PreferencePayload): Promise<void> {
  if (saving.value) return
  saving.value = true
  formError.value = ''
  notice.value = ''
  try {
    if (editingFacet.value) {
      await updatePreference(editingFacet.value.id, payload)
      notice.value = '偏好已更新'
    } else {
      await createPreference(payload)
      notice.value = '偏好已添加'
    }
    await refetch()
    editorOpen.value = false
    editingFacet.value = null
  } catch (cause) {
    formError.value = apiMessage(cause, '偏好保存失败，请稍后重试')
  } finally {
    saving.value = false
  }
}

function requestDelete(facet: ProfileFacet): void {
  deleteTarget.value = facet
  deleteError.value = ''
  notice.value = ''
}

async function confirmDelete(): Promise<void> {
  if (!deleteTarget.value || deleting.value) return
  deleting.value = true
  deleteError.value = ''
  try {
    const updated = await deletePreference(deleteTarget.value.id)
    queryClient.setQueryData<ReaderProfile>(['reader-profile'], updated)
    deleteTarget.value = null
    notice.value = '偏好已删除'
  } catch (cause) {
    deleteError.value = apiMessage(cause, '删除失败，请稍后重试')
  } finally {
    deleting.value = false
  }
}

async function refreshInferred(): Promise<void> {
  if (refreshing.value) return
  refreshing.value = true
  refreshMessage.value = ''
  refreshRequestId ??= crypto.randomUUID()
  try {
    const updated = await refreshProfile(refreshRequestId)
    queryClient.setQueryData<ReaderProfile>(['reader-profile'], updated)
    refreshRequestId = null
    refreshTone.value = 'success'
    refreshMessage.value = '推断画像已刷新'
  } catch (cause) {
    refreshTone.value = 'error'
    refreshMessage.value = refreshErrorMessage(cause)
  } finally {
    refreshing.value = false
  }
}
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
          <h3 id="explicit-profile-heading" class="font-serif text-xl">明确偏好</h3>
          <p class="mt-2 text-xs text-[#8C8881]">
            画像版本 {{ profile.version }} · {{ formatProfileDate(profile.updatedAt) }}
          </p>
        </div>
        <div class="flex items-center gap-4">
          <button type="button" class="focus-ring inline-flex h-9 items-center gap-2 rounded bg-[#1A1918] px-4 text-xs text-white" @click="openCreate">
            <Plus :size="14" aria-hidden="true" />
            新增偏好
          </button>
          <RouterLink to="/progress?tab=stats" class="focus-ring inline-flex items-center gap-1.5 text-xs text-[#7A7770] hover:text-[#1A1918]">
            <ChartColumn :size="14" aria-hidden="true" />
            阅读统计
          </RouterLink>
        </div>
      </div>

      <p v-if="notice" class="mt-4 border-l-2 border-[#1A1918] pl-3 text-xs text-[#7A7770]" role="status">{{ notice }}</p>

      <div v-if="profile.explicitPreferences.length" class="mt-5 border-t border-[#E5E2DC]">
        <article
          v-for="facet in profile.explicitPreferences"
          :key="facet.id"
          class="grid gap-3 border-b border-[#E5E2DC] py-4 grid-cols-[110px_minmax(0,1fr)_60px_auto] items-center"
        >
          <p class="text-[11px] tracking-[0.08em] text-[#8C8881]">{{ FACET_TYPE_LABELS[facet.type] }}</p>
          <p class="min-w-0 break-words font-serif text-xl">{{ facet.value }}</p>
          <span
            class="w-fit border border-[#D8D4CC] px-2 py-1 text-[10px]"
            :class="facet.stance === 'LIKE' ? 'text-[#3E5141]' : facet.stance === 'DISLIKE' ? 'text-[#8B4940]' : 'text-[#7A7770]'"
          >
            {{ STANCE_LABELS[facet.stance] }}
          </span>
          <div class="flex items-center gap-1 justify-end">
            <button
              type="button"
              class="focus-ring grid size-8 place-items-center text-[#8C8881] hover:text-[#1A1918]"
              :aria-label="`编辑偏好 ${facet.value}`"
              @click="openEdit(facet)"
            >
              <Pencil :size="14" aria-hidden="true" />
            </button>
            <button
              type="button"
              class="focus-ring grid size-8 place-items-center text-[#9A968F] hover:text-[#8B4940]"
              :aria-label="`删除偏好 ${facet.value}`"
              @click="requestDelete(facet)"
            >
              <Trash2 :size="14" aria-hidden="true" />
            </button>
          </div>
        </article>
      </div>
      <div v-else-if="!editorOpen" class="mt-6 flex items-start gap-3 border-l-2 border-[#D8D4CC] pl-4">
        <UserRound class="mt-0.5 shrink-0 text-[#8C8881]" :size="18" aria-hidden="true" />
        <div>
          <p class="text-sm">还没有明确偏好</p>
          <p class="mt-1 text-xs leading-5 text-[#7A7770]">可以从主题、类型或阅读目标开始补充。</p>
        </div>
      </div>

      <PreferenceEditor
        v-if="editorOpen"
        :key="editingFacet?.id ?? 'new'"
        :initial="editingFacet"
        :busy="saving"
        :server-error="formError"
        @submit="savePreference"
        @cancel="closeEditor"
      />
    </section>

    <section class="mt-8" aria-labelledby="inferred-profile-heading">
      <div class="flex flex-wrap items-end justify-between gap-4">
        <div>
          <h3 id="inferred-profile-heading" class="font-serif text-xl">推断画像</h3>
          <p class="mt-2 text-xs text-[#8C8881]">来自阅读、笔记、书目与已保存回声</p>
        </div>
        <div class="flex flex-wrap items-center gap-4">
          <button
            type="button"
            class="focus-ring inline-flex h-9 items-center gap-2 rounded border border-[#D8D4CC] px-3 text-xs disabled:opacity-60"
            :disabled="refreshing"
            @click="refreshInferred"
          >
            <RefreshCw :size="14" :class="{ 'animate-spin': refreshing }" aria-hidden="true" />
            {{ refreshing ? '正在刷新' : '刷新推断' }}
          </button>
          <RouterLink :to="{ name: 'progress', query: { tab: 'graph' } }" class="focus-ring inline-flex items-center gap-1.5 text-xs text-[#7A7770] hover:text-[#1A1918]">
            <Waypoints :size="14" aria-hidden="true" />
            互文图谱
          </RouterLink>
        </div>
      </div>

      <p
        v-if="refreshMessage"
        class="mt-4 border-l-2 pl-3 text-xs"
        :class="refreshTone === 'error' ? 'border-[#8B4940] text-[#8B4940]' : 'border-[#1A1918] text-[#7A7770]'"
        role="status"
      >
        {{ refreshMessage }}
      </p>

      <div v-if="profile.inferredFacets.length" class="mt-5 border-t border-[#E5E2DC]">
        <article
          v-for="facet in profile.inferredFacets"
          :key="facet.id"
          class="border-b border-[#E5E2DC] py-5"
        >
          <div class="grid gap-3 grid-cols-[120px_minmax(0,1fr)]">
            <div>
              <p class="text-[11px] tracking-[0.08em] text-[#8C8881]">{{ FACET_TYPE_LABELS[facet.type] }}</p>
              <p v-if="confidencePercent(facet.confidence) !== null" class="mt-2 text-[10px] tabular-nums text-[#9A968F]">
                置信度 {{ confidencePercent(facet.confidence) }}%
              </p>
              <p v-if="facet.lastObservedAt" class="mt-1 text-[10px] text-[#9A968F]">
                最近观察 {{ formatProfileDate(facet.lastObservedAt) }}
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
                <template
                  v-for="evidence in facet.evidence"
                  :key="`${evidence.type}-${evidence.sourceId}`"
                >
                  <RouterLink
                    v-if="evidenceTarget(evidence)"
                    :to="evidenceTarget(evidence)!"
                    class="inline-flex max-w-full items-center gap-1 border border-[#E5E2DC] px-2 py-1 text-[10px] leading-4 text-[#7A7770] hover:border-[#B9B4AB] [overflow-wrap:anywhere]"
                  >
                    <span>{{ EVIDENCE_TYPE_LABELS[evidence.type] }} · {{ evidence.label }}</span>
                    <ArrowUpRight class="shrink-0" :size="10" aria-hidden="true" />
                  </RouterLink>
                  <span
                    v-else
                    class="inline-flex max-w-full items-center border border-[#E5E2DC] px-2 py-1 text-[10px] leading-4 text-[#7A7770] [overflow-wrap:anywhere]"
                  >
                    {{ EVIDENCE_TYPE_LABELS[evidence.type] }} · {{ evidence.label }}
                  </span>
                </template>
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

  <ConfirmModal
    :open="Boolean(deleteTarget)"
    title="删除这条偏好？"
    :description="deleteTarget ? `“${deleteTarget.value}”将不再作为明确偏好参与画像与计划。` : ''"
    confirm-label="删除"
    :busy="deleting"
    :error="deleteError"
    @cancel="deleteTarget = null"
    @confirm="confirmDelete"
  />
</template>
