<script setup lang="ts">
import { readingQuotes } from './quotes'

const columnConfig = [
  { direction: 'up', duration: '52s', start: 0 },
  { direction: 'down', duration: '58s', start: 4 },
  { direction: 'up', duration: '55s', start: 8 },
] as const

const columns = columnConfig.map((config, index) => ({
  ...config,
  quotes: readingQuotes.slice(config.start, config.start + 4),
  featured: index === 1,
}))
</script>

<template>
  <section class="absolute inset-0 overflow-hidden" aria-label="经典阅读名言">
    <div class="quote-mask absolute inset-0">
      <div class="grid h-full grid-cols-3 gap-4 px-7 pb-36 pt-20 xl:gap-6 xl:px-10 xl:pt-24">
        <div
          v-for="(column, columnIndex) in columns"
          :key="columnIndex"
          class="quote-column relative min-h-0 overflow-hidden"
          data-testid="quote-column"
        >
          <div
            class="quote-track"
            :class="{ 'quote-track--down': column.direction === 'down' }"
            :style="{ '--quote-duration': column.duration }"
            data-testid="quote-track"
          >
            <div
              v-for="copy in 2"
              :key="copy"
              class="quote-stack"
              :aria-hidden="copy === 2"
            >
              <blockquote
                v-for="quote in column.quotes"
                :key="`${columnIndex}-${quote.author}-${copy}`"
                class="quote-card"
                :class="{ 'quote-card--featured': column.featured }"
              >
                <span class="pointer-events-none absolute right-4 top-2 font-serif text-[44px] leading-none text-white/[0.055]">”</span>
                <p class="relative font-serif text-[16px] leading-[1.68] tracking-[-0.012em] text-stone-100/90 xl:text-[17px]">
                  {{ quote.text }}
                </p>
                <footer class="relative mt-5">
                  <p class="flex items-center gap-2 text-[9px] font-medium uppercase tracking-[0.2em] text-stone-300/55">
                    <span class="h-px w-4 bg-clay-600/80" />
                    {{ quote.author }}
                  </p>
                  <p v-if="quote.work" class="mt-1.5 pl-6 text-[9px] tracking-[0.08em] text-stone-400/40">
                    {{ quote.work }}
                  </p>
                </footer>
              </blockquote>
            </div>
          </div>
        </div>
      </div>
    </div>

    <div class="pointer-events-none absolute inset-x-0 top-0 z-10 flex items-start justify-between px-10 pt-8">
      <p class="text-[9px] font-semibold uppercase tracking-[0.28em] text-stone-300/45">A private reading room</p>
      <p class="text-[9px] tracking-[0.16em] text-stone-300/30">Notes on reading · 01</p>
    </div>

    <div class="pointer-events-none absolute inset-x-0 bottom-0 z-20 bg-[linear-gradient(180deg,transparent_0%,rgba(24,24,23,0.74)_34%,#181817_100%)] px-10 pb-10 pt-24">
      <div class="flex items-end justify-between gap-8">
        <div>
          <p class="font-serif text-[26px] font-medium italic tracking-[-0.03em] text-stone-100">
            Read<span class="not-italic text-clay-600">/</span>In
          </p>
          <p class="mt-3 text-[11px] leading-6 tracking-[0.04em] text-stone-400/55">
            与每一页文字，建立长久的对话。
          </p>
        </div>
        <p class="max-w-[180px] text-right text-[9px] leading-5 tracking-[0.12em] text-stone-400/35">
          12 notes from writers, poets and readers
        </p>
      </div>
    </div>

    <ul class="sr-only">
      <li v-for="quote in readingQuotes" :key="`${quote.author}-${quote.text}`">
        {{ quote.text }}，{{ quote.author }}<template v-if="quote.work">，{{ quote.work }}</template>
      </li>
    </ul>
  </section>
</template>
