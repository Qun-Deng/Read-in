<script setup lang="ts">
import { computed, nextTick, onMounted } from 'vue'
import { LogOut, Minus, Plus } from 'lucide-vue-next'
import { useRoute } from 'vue-router'

import { useAuthSession } from '@/features/auth/useAuthSession'
import MemoryPanel from '@/features/memory/MemoryPanel.vue'
import DeepSeekSettings from './DeepSeekSettings.vue'
import ProfilePanel from '@/features/profile/ProfilePanel.vue'
import { READER_FONT_MAX, READER_FONT_MIN, READER_THEME_OPTIONS } from '@/features/reader/readerThemes'
import { useReaderPreferences } from '@/features/reader/useReaderPreferences'
import { useReflectionPromptSetting } from '@/features/reflection/reflectionPrompts'
import AppShell from '@/shared/components/AppShell.vue'
import PageHeader from '@/shared/components/PageHeader.vue'

const route = useRoute()
const { session, logout } = useAuthSession()
const { theme, fontPx, setTheme, setFontPx } = useReaderPreferences()
const { enabled: reflectionPrompts, setEnabled: setReflectionPrompts } = useReflectionPromptSetting()

const displayName = computed(() => session.user?.nickname || session.user?.username || '读者')

onMounted(async () => {
  // The page scrolls inside AppShell, so router scrollBehavior cannot reach hash targets.
  if (!route.hash) return
  await nextTick()
  document.getElementById(route.hash.slice(1))?.scrollIntoView({ block: 'start' })
})
</script>

<template>
  <AppShell active="settings">
    <PageHeader eyebrow="SETTINGS" title="个人设置" />

    <section id="account" class="scroll-mt-6 border-b border-[#E5E2DC] py-7" aria-labelledby="account-heading">
      <h2 id="account-heading" class="font-serif text-2xl">账号信息</h2>
      <div class="mt-5 flex flex-wrap items-center justify-between gap-4">
        <div class="flex min-w-0 items-center gap-4">
          <span class="grid size-12 shrink-0 place-items-center rounded-full bg-[#1A1918] text-sm text-[#FCFBF9]" aria-hidden="true">
            {{ displayName.slice(0, 1).toUpperCase() }}
          </span>
          <div class="min-w-0">
            <p class="truncate text-base">{{ displayName }}</p>
            <p class="mt-1 truncate text-xs text-[#8C8881]">@{{ session.user?.username }}</p>
          </div>
        </div>
        <button
          type="button"
          class="focus-ring inline-flex h-9 items-center gap-2 rounded border border-[#E5E2DC] px-4 text-xs text-[#5F5C56] hover:border-[#1A1918] hover:text-[#1A1918]"
          @click="logout"
        >
          <LogOut :size="14" aria-hidden="true" />
          退出登录
        </button>
      </div>
    </section>

    <DeepSeekSettings />

    <section id="reader" class="scroll-mt-6 border-b border-[#E5E2DC] py-7" aria-labelledby="reader-heading">
      <h2 id="reader-heading" class="font-serif text-2xl">阅读器默认</h2>
      <p class="mt-2 text-xs text-[#8C8881]">保存在本设备上，阅读器内的调整也会同步到这里。</p>
      <div class="mt-5 grid gap-6 sm:grid-cols-2">
        <div>
          <p class="text-xs text-[#7A7770]">字号</p>
          <div class="mt-3 flex items-center gap-3">
            <button type="button" class="focus-ring grid size-9 place-items-center rounded border border-[#E5E2DC] disabled:opacity-40" :disabled="fontPx <= READER_FONT_MIN" aria-label="缩小默认字号" @click="setFontPx(fontPx - 1)">
              <Minus :size="15" aria-hidden="true" />
            </button>
            <span class="w-14 text-center text-sm tabular-nums" aria-live="polite">{{ fontPx }}px</span>
            <button type="button" class="focus-ring grid size-9 place-items-center rounded border border-[#E5E2DC] disabled:opacity-40" :disabled="fontPx >= READER_FONT_MAX" aria-label="放大默认字号" @click="setFontPx(fontPx + 1)">
              <Plus :size="15" aria-hidden="true" />
            </button>
          </div>
        </div>
        <div>
          <p class="text-xs text-[#7A7770]">主题</p>
          <div class="mt-3 flex flex-wrap gap-2" role="radiogroup" aria-label="默认阅读主题">
            <button
              v-for="option in READER_THEME_OPTIONS"
              :key="option.value"
              type="button"
              role="radio"
              class="focus-ring inline-flex h-9 items-center gap-2 rounded border px-3 text-xs"
              :class="theme === option.value ? 'border-[#1A1918] text-[#1A1918]' : 'border-[#E5E2DC] text-[#7A7770]'"
              :aria-checked="theme === option.value"
              @click="setTheme(option.value)"
            >
              <span class="size-3.5 rounded-full border border-[#D8D4CC]" :style="{ backgroundColor: option.color }" aria-hidden="true" />
              {{ option.label }}
            </button>
          </div>
        </div>
      </div>
      <label class="mt-6 flex cursor-pointer items-start justify-between gap-6">
        <span>
          <span class="block text-sm">读完章节时提示写札记</span>
          <span class="mt-1 block text-xs text-[#8C8881]">每章、每本书只问一次，可随时忽略。</span>
        </span>
        <input
          type="checkbox"
          role="switch"
          class="focus-ring mt-1 size-4 shrink-0 accent-[#1A1918]"
          :checked="reflectionPrompts"
          @change="setReflectionPrompts(($event.target as HTMLInputElement).checked)"
        />
      </label>
    </section>

    <section id="preferences" class="scroll-mt-6 border-b border-[#E5E2DC] py-7" aria-labelledby="preferences-heading">
      <h2 id="preferences-heading" class="font-serif text-2xl">阅读偏好</h2>
      <p class="mt-2 text-xs text-[#8C8881]">你明确告诉我们的偏好，以及从阅读行为中推断、附带依据的画像。</p>
      <ProfilePanel />
    </section>

    <section id="memories" class="scroll-mt-6 pt-7" aria-labelledby="memories-heading">
      <h2 id="memories-heading" class="font-serif text-2xl">伴读记忆</h2>
      <p class="mt-2 text-xs text-[#8C8881]">伴读助手从历史对话中沉淀的跨会话记忆；你的显式偏好始终优先，可随时遗忘任意条目。</p>
      <MemoryPanel />
    </section>
  </AppShell>
</template>
