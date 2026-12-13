<script setup lang="ts">
import { onMounted, ref } from 'vue'
import { Save, Trash2 } from 'lucide-vue-next'
import { apiRequest } from '@/shared/api/http'

interface Settings { enabled: boolean; model: string; keySuffix: string | null }
const emit = defineEmits<{ updated: [] }>()
const url = '/settings/deepseek'
const saved = ref<Settings | null>(null)
const model = ref('deepseek-flash')
const key = ref('')
const busy = ref(false)
const error = ref('')
const notice = ref('')

function apply(data: Settings) {
  saved.value = data
  model.value = data.model
  key.value = ''
}

async function load() {
  busy.value = true
  error.value = ''
  try {
    apply(await apiRequest<Settings>({ method: 'GET', url }))
  } catch {
    error.value = '无法读取模型设置'
  } finally {
    busy.value = false
  }
}

async function change(remove = false) {
  if (busy.value) return
  busy.value = true
  error.value = notice.value = ''
  try {
    if (remove) {
      await apiRequest({ method: 'DELETE', url })
      apply({ enabled: false, keySuffix: null, model: 'deepseek-flash' })
      notice.value = '密钥已移除，已恢复系统模型'
      emit('updated')
    } else {
      apply(await apiRequest<Settings>({ method: 'PUT', url, data: { model: model.value, apiKey: key.value.trim() || null } }))
      notice.value = 'DeepSeek 配置已保存'
      emit('updated')
    }
  } catch {
    error.value = remove ? '移除失败，请重试' : '保存失败，请检查密钥后重试'
  } finally {
    busy.value = false
  }
}
onMounted(load)
</script>

<template>
  <section id="deepseek" class="scroll-mt-6 border-b border-[#E5E2DC] py-7" aria-labelledby="deepseek-heading">
    <h2 id="deepseek-heading" class="font-serif text-2xl">AI 模型</h2>
    <p v-if="saved" class="mt-2 text-sm text-[#5F5C56]">
      当前：{{ saved.enabled ? 'DeepSeek · ' + saved.model : '系统默认模型' }}
    </p>
    <p v-if="error" role="alert" class="mt-3 text-sm text-[#8B4940]">{{ error }}</p>
    <button v-if="!saved && error" type="button" class="focus-ring mt-2 text-sm underline" @click="load">重新加载</button>
    <p v-else-if="!saved" role="status" class="mt-2 text-sm">正在读取设置…</p>
    <form v-else class="mt-4 max-w-2xl" @submit.prevent="change()">
      <fieldset :disabled="busy" class="grid gap-3 sm:grid-cols-2">
        <label class="grid gap-1 text-xs">DeepSeek 模型
          <select v-model="model" class="focus-ring h-10 rounded border border-[#E5E2DC] bg-white px-2 text-sm">
            <option value="deepseek-flash">DeepSeek Flash</option><option value="deepseek-v4-pro">DeepSeek V4 Pro</option>
          </select>
        </label>
        <label class="grid gap-1 text-xs">DeepSeek API Key
          <input v-model="key" type="password" autocomplete="new-password" spellcheck="false" maxlength="512" minlength="12"
            :required="!saved.enabled" :placeholder="saved.enabled ? '已保存 · 尾号 ' + saved.keySuffix : '输入 API Key'"
            class="focus-ring h-10 min-w-0 rounded border border-[#E5E2DC] px-2 text-sm" />
        </label>
        <p class="text-xs text-[#7A7770] sm:col-span-2">启用后，AI 请求中的对话、相关书摘和笔记将发送至 DeepSeek，费用由该密钥承担。向量检索仍使用系统服务。</p>
        <div class="flex flex-wrap gap-3 sm:col-span-2">
          <button class="focus-ring inline-flex items-center gap-2 rounded border px-3 py-2 text-sm disabled:opacity-50" :disabled="!key.trim() && (!saved.enabled || model === saved.model)">
            <Save :size="14" aria-hidden="true" />{{ saved.enabled ? '保存修改' : '启用 DeepSeek' }}
          </button>
          <button v-if="saved.enabled" type="button" class="focus-ring inline-flex items-center gap-2 text-sm" @click="change(true)">
            <Trash2 :size="14" aria-hidden="true" />移除密钥并恢复默认
          </button>
        </div>
      </fieldset>
    </form>
    <p v-if="notice" role="status" class="mt-2 text-xs">{{ notice }}</p>
  </section>
</template>
