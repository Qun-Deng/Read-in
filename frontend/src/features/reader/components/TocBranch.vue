<script setup lang="ts">
import type { TocItem } from '../engine/EpubEngine'

defineProps<{
  item: TocItem
  depth: number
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
      class="focus-ring block w-full py-2.5 pr-3 text-left text-sm leading-5 text-[#5F5C56] hover:bg-[#F3F1EC] hover:text-[#1A1918]"
      :style="{ paddingLeft: `${14 + depth * 16}px` }"
      @click="emit('select', item)"
    >
      {{ item.label }}
    </button>
    <ul v-if="item.children.length">
      <TocBranch v-for="child in item.children" :key="child.id" :item="child" :depth="depth + 1" @select="emit('select', $event)" />
    </ul>
  </li>
</template>
