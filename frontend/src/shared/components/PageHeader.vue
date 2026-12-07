<script setup lang="ts">
defineProps<{
  eyebrow: string
  title: string
}>()
</script>

<template>
  <header class="flex flex-wrap items-end justify-between gap-x-6 gap-y-3 border-b border-[#E5E2DC] pb-5">
    <div class="min-w-0">
      <slot name="leading" />
      <p class="text-[10px] tracking-[0.2em] text-[#8C8881]">{{ eyebrow }}</p>
      <h1 class="mt-2 font-serif text-[28px] leading-none sm:text-[32px]">{{ title }}</h1>
    </div>
    <div v-if="$slots.default" class="pb-0.5 text-xs text-[#7A7770]">
      <slot />
    </div>
  </header>
</template>
