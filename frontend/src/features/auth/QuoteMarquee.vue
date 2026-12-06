<script setup lang="ts">
import { readingQuotes } from './quotes'

const rows = [
  { duration: '68s', delay: '-5s', reverse: false, quotes: readingQuotes.slice(0, 3) },
  { duration: '76s', delay: '-26s', reverse: true, quotes: readingQuotes.slice(3, 6) },
  { duration: '72s', delay: '-12s', reverse: false, quotes: readingQuotes.slice(6, 9) },
  { duration: '80s', delay: '-38s', reverse: true, quotes: readingQuotes.slice(9, 12) },
]
</script>

<template>
  <section class="quote-gallery relative flex h-full flex-col justify-between overflow-hidden bg-[#F3F1EC]" aria-label="经典阅读名言">
    <header class="px-12 pt-11">
      <p class="font-serif text-[36px] font-medium leading-none text-[#1A1918]">Read/In</p>
    </header>

    <div class="quote-rows grid gap-12 py-10">
      <div
        v-for="(row, index) in rows"
        :key="index"
        class="quote-row focus-ring"
        tabindex="0"
        :aria-label="`阅读摘录 ${index + 1}`"
        data-testid="quote-row"
      >
        <div
          class="quote-track"
          :class="{ 'quote-track--reverse': row.reverse }"
          :style="{ '--quote-duration': row.duration, '--quote-delay': row.delay }"
          data-testid="quote-track"
        >
          <div v-for="copy in 2" :key="copy" class="quote-stack" :aria-hidden="copy === 2 || undefined">
            <figure v-for="quote in row.quotes" :key="quote.text" class="quote-entry">
              <blockquote class="font-serif text-2xl leading-relaxed text-[#2C2A28]">{{ quote.text }}</blockquote>
              <figcaption class="text-xs leading-6 text-[#8C8881]" :title="quote.work">{{ quote.author }}</figcaption>
              <span class="quote-separator text-[#8C8881]" aria-hidden="true">·</span>
            </figure>
          </div>
        </div>
      </div>
    </div>

    <footer class="px-12 pb-11">
      <p class="text-xs leading-6 text-[#7A7770]">A quiet space for reading.</p>
    </footer>
  </section>
</template>

<style scoped>
.quote-row {
  overflow: hidden;
  padding-block: 8px;
  mask-image: linear-gradient(to right, transparent, black 12%, black 88%, transparent);
}

.quote-track {
  display: flex;
  width: max-content;
  animation: quote-flow var(--quote-duration) var(--quote-delay) linear infinite;
}

.quote-track--reverse {
  animation-direction: reverse;
}

.quote-stack,
.quote-entry {
  display: flex;
  flex: none;
  align-items: baseline;
  white-space: nowrap;
}

.quote-entry {
  gap: 28px;
  /* Include the trailing space in each copy so the loop seam stays identical. */
  padding-inline-end: 48px;
}

.quote-separator {
  margin-inline-start: 20px;
}

.quote-row:hover .quote-track,
.quote-row:focus-visible .quote-track {
  animation-play-state: paused;
}

@keyframes quote-flow {
  from { transform: translateX(0); }
  to { transform: translateX(-50%); }
}

@media (prefers-reduced-motion: reduce) {
  .quote-row {
    overflow-x: auto;
    mask-image: none;
    scrollbar-width: thin;
    scrollbar-color: #8C8881 #F3F1EC;
  }

  .quote-track {
    animation: none;
  }

  .quote-stack[aria-hidden="true"] {
    display: none;
  }
}
</style>
