<script setup lang="ts">
import { computed, ref } from 'vue'
import { Save, X } from 'lucide-vue-next'

import type {
  PreferencePayload,
  ProfileFacet,
  ProfileFacetType,
  ProfileStance,
} from './profileApi'
import { FACET_TYPE_LABELS, STANCE_LABELS } from './profileView'

const props = defineProps<{
  initial?: ProfileFacet | null
  busy?: boolean
  serverError?: string
}>()
const emit = defineEmits<{
  submit: [payload: PreferencePayload]
  cancel: []
}>()

const type = ref<ProfileFacetType>(props.initial?.type ?? 'TOPIC')
const value = ref(props.initial?.value ?? '')
const stance = ref<ProfileStance>(props.initial?.stance ?? 'LIKE')
const localError = ref('')
const typeOptions = Object.entries(FACET_TYPE_LABELS) as [ProfileFacetType, string][]
const stanceOptions = Object.entries(STANCE_LABELS) as [ProfileStance, string][]
const error = computed(() => localError.value || props.serverError || '')

function submit(): void {
  const normalized = value.value.trim()
  if (!normalized) {
    localError.value = '请填写偏好内容'
    return
  }
  if (normalized.length > 200) {
    localError.value = '偏好内容不能超过 200 个字符'
    return
  }
  localError.value = ''
  emit('submit', {
    type: type.value,
    value: normalized,
    stance: stance.value,
  })
}
</script>

<template>
  <form class="mt-5 border-y border-[#D8D4CC] py-5" @submit.prevent="submit">
    <div class="flex items-center justify-between gap-4">
      <h3 class="font-serif text-xl">{{ initial ? '编辑偏好' : '新增偏好' }}</h3>
      <button type="button" class="focus-ring grid size-8 place-items-center text-[#7A7770]" aria-label="取消编辑" :disabled="busy" @click="emit('cancel')">
        <X :size="16" aria-hidden="true" />
      </button>
    </div>

    <div class="mt-4 grid gap-4 md:grid-cols-[180px_minmax(0,1fr)_auto] md:items-end">
      <label class="block min-w-0">
        <span class="text-[11px] text-[#7A7770]">类型</span>
        <select v-model="type" class="focus-ring mt-2 h-10 w-full border border-[#E5E2DC] bg-transparent px-3 text-sm" :disabled="busy">
          <option v-for="[option, label] in typeOptions" :key="option" :value="option">{{ label }}</option>
        </select>
      </label>

      <label class="block min-w-0">
        <span class="text-[11px] text-[#7A7770]">内容</span>
        <input
          v-model="value"
          type="text"
          maxlength="200"
          autocomplete="off"
          class="focus-ring mt-2 h-10 w-full border border-[#E5E2DC] bg-transparent px-3 text-sm"
          placeholder="例如：社会议题"
          :disabled="busy"
        />
      </label>

      <fieldset class="min-w-0" :disabled="busy">
        <legend class="text-[11px] text-[#7A7770]">态度</legend>
        <div class="mt-2 flex rounded bg-[#F3F1EC] p-0.5">
          <button
            v-for="[option, label] in stanceOptions"
            :key="option"
            type="button"
            class="focus-ring rounded-sm px-3 py-2 text-xs text-[#7A7770]"
            :class="stance === option ? 'bg-[#1A1918] text-white' : ''"
            :aria-pressed="stance === option"
            @click="stance = option"
          >
            {{ label }}
          </button>
        </div>
      </fieldset>
    </div>

    <div class="mt-4 flex flex-wrap items-center justify-between gap-3">
      <p v-if="error" class="text-xs text-[#8B4940]" role="alert">{{ error }}</p>
      <span v-else class="text-[10px] text-[#9A968F]">{{ value.trim().length }}/200</span>
      <button type="submit" class="focus-ring inline-flex h-9 items-center gap-2 rounded bg-[#1A1918] px-4 text-xs text-white disabled:opacity-60" :disabled="busy">
        <Save :size="14" aria-hidden="true" />
        {{ busy ? '保存中' : '保存偏好' }}
      </button>
    </div>
  </form>
</template>
