<script setup lang="ts">
import { X } from 'lucide-vue-next'

import type { TocItem } from '../engine/EpubEngine'
import TocBranch from './TocBranch.vue'

defineProps<{
  open: boolean
  items: TocItem[]
}>()

const emit = defineEmits<{
  close: []
  select: [item: TocItem]
}>()
</script>

<template>
  <Transition name="drawer">
    <div v-if="open" class="absolute inset-0 z-40 bg-[#1A1918]/20" @click.self="emit('close')">
      <aside class="flex h-full w-[340px] flex-col border-r border-[#E5E2DC] bg-[#FCFBF9] text-[#1A1918]">
        <div class="flex items-center justify-between border-b border-[#E5E2DC] px-5 py-4">
          <div>
            <p class="text-[10px] tracking-[0.18em] text-[#8C8881]">CONTENTS</p>
            <h2 class="mt-1 font-serif text-xl">目录</h2>
          </div>
          <button type="button" class="focus-ring grid size-8 place-items-center rounded text-[#7A7770] hover:text-[#1A1918]" aria-label="关闭目录" @click="emit('close')">
            <X :size="17" aria-hidden="true" />
          </button>
        </div>
        <nav class="flex-1 overflow-y-auto py-2" aria-label="书籍目录">
          <ul>
            <TocBranch v-for="item in items" :key="item.id" :item="item" :depth="0" @select="emit('select', $event)" />
          </ul>
          <p v-if="items.length === 0" class="px-5 py-8 text-center text-sm text-[#7A7770]">这本书没有可用目录</p>
        </nav>
      </aside>
    </div>
  </Transition>
</template>

<style scoped>
.drawer-enter-active,
.drawer-leave-active {
  transition: opacity 180ms ease;
}

.drawer-enter-active aside,
.drawer-leave-active aside {
  transition: transform 220ms ease;
}

.drawer-enter-from,
.drawer-leave-to {
  opacity: 0;
}

.drawer-enter-from aside,
.drawer-leave-to aside {
  transform: translateX(-100%);
}
</style>
