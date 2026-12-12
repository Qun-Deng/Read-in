<script setup lang="ts">
import type { TocItem } from '../engine/EpubEngine'

defineProps<{
  item: TocItem
  depth: number
  tocPageMap?: Record<string, number>
}>()

const emit = defineEmits<{
  select: [item: TocItem]
}>()

defineOptions({ name: 'TocBranch' })
</script>

<template>
  <li>
    <button
      type="button"
      class="focus-ring flex w-full items-baseline justify-between gap-3 py-2.5 pr-5 text-left text-sm leading-5 text-[#5F5C56] hover:bg-[#F3F1EC] hover:text-[#1A1918]"
      :style="{ paddingLeft: `${14 + depth * 16}px` }"
      @click="emit('select', item)"
    >
      <span class="min-w-0 wrap-anywhere">{{ item.label }}</span>
      <span
        v-if="tocPageMap && tocPageMap[item.href] > 0"
        class="shrink-0 text-[11px] text-[#9A968F] tabular-nums"
      >{{ tocPageMap[item.href] }}</span>
    </button>
    <ul v-if="item.children.length">
      <TocBranch
        v-for="child in item.children" :key="child.id" :item="child" :depth="depth + 1"
        :toc-page-map="tocPageMap" @select="emit('select', $event)"
      />
    </ul>
  </li>
</template>
