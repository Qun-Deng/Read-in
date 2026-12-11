<script setup lang="ts">
import { computed } from 'vue'

import MarkdownInlineNodes, { type ResolvedCitation } from './MarkdownInlineNodes.vue'
import { parseMarkdown } from './parseMarkdown'

const props = withDefaults(defineProps<{
  content: string
  resolveCitation?: (label: string) => ResolvedCitation | undefined
  hideUnknownCitations?: boolean
  size?: 'default' | 'compact'
}>(), {
  hideUnknownCitations: false,
  size: 'default',
})

const emit = defineEmits<{
  citationClick: [label: string]
}>()

const blocks = computed(() => parseMarkdown(props.content))

const bodyTextClass = computed(() =>
  props.size === 'compact'
    ? 'font-serif text-sm leading-7 text-[#1A1918]'
    : 'font-serif text-[15px] leading-7 text-[#1A1918]',
)
</script>

<template>
  <div class="markdown-body space-y-3 [overflow-wrap:anywhere]" :class="bodyTextClass">
    <template v-for="(block, idx) in blocks" :key="idx">
      <h1
        v-if="block.type === 'heading' && block.level === 1"
        class="mt-5 first:mt-0 font-serif text-xl font-semibold leading-snug text-[#1A1918]"
      >
        <MarkdownInlineNodes
          :nodes="block.children"
          :resolve-citation="props.resolveCitation"
          :hide-unknown-citations="props.hideUnknownCitations"
          @citation-click="emit('citationClick', $event)"
        />
      </h1>
      <h2
        v-else-if="block.type === 'heading' && block.level === 2"
        class="mt-4 first:mt-0 font-serif text-lg font-semibold leading-snug text-[#1A1918]"
      >
        <MarkdownInlineNodes
          :nodes="block.children"
          :resolve-citation="props.resolveCitation"
          :hide-unknown-citations="props.hideUnknownCitations"
          @citation-click="emit('citationClick', $event)"
        />
      </h2>
      <h3
        v-else-if="block.type === 'heading' && block.level === 3"
        class="mt-3.5 first:mt-0 font-serif text-base font-semibold leading-snug text-[#1A1918]"
      >
        <MarkdownInlineNodes
          :nodes="block.children"
          :resolve-citation="props.resolveCitation"
          :hide-unknown-citations="props.hideUnknownCitations"
          @citation-click="emit('citationClick', $event)"
        />
      </h3>
      <h4
        v-else-if="block.type === 'heading'"
        class="mt-3 first:mt-0 font-sans text-xs font-semibold tracking-wide text-[#5F5C56]"
      >
        <MarkdownInlineNodes
          :nodes="block.children"
          :resolve-citation="props.resolveCitation"
          :hide-unknown-citations="props.hideUnknownCitations"
          @citation-click="emit('citationClick', $event)"
        />
      </h4>

      <p v-else-if="block.type === 'paragraph'" class="my-0">
        <MarkdownInlineNodes
          :nodes="block.children"
          :resolve-citation="props.resolveCitation"
          :hide-unknown-citations="props.hideUnknownCitations"
          @citation-click="emit('citationClick', $event)"
        />
      </p>

      <ol
        v-else-if="block.type === 'list' && block.ordered"
        :start="block.start"
        class="list-decimal space-y-1.5 pl-5 marker:font-sans marker:text-xs marker:text-[#8C8881]"
      >
        <li v-for="(item, itemIdx) in block.items" :key="itemIdx" class="pl-0.5">
          <MarkdownInlineNodes
            :nodes="item"
            :resolve-citation="props.resolveCitation"
            :hide-unknown-citations="props.hideUnknownCitations"
            @citation-click="emit('citationClick', $event)"
          />
        </li>
      </ol>

      <ul
        v-else-if="block.type === 'list'"
        class="list-disc space-y-1.5 pl-5 marker:text-[#B8894A]"
      >
        <li v-for="(item, itemIdx) in block.items" :key="itemIdx" class="pl-0.5">
          <MarkdownInlineNodes
            :nodes="item"
            :resolve-citation="props.resolveCitation"
            :hide-unknown-citations="props.hideUnknownCitations"
            @citation-click="emit('citationClick', $event)"
          />
        </li>
      </ul>

      <blockquote
        v-else-if="block.type === 'blockquote'"
        class="border-l-2 border-[#D8C5A3] bg-[#FBF8F3] px-3.5 py-2 text-[#4B4843]"
      >
        <template v-for="(qBlock, qIdx) in block.blocks" :key="qIdx">
          <p v-if="qBlock.type === 'paragraph'" class="my-1 first:mt-0 last:mb-0">
            <MarkdownInlineNodes
              :nodes="qBlock.children"
              :resolve-citation="props.resolveCitation"
              :hide-unknown-citations="props.hideUnknownCitations"
              @citation-click="emit('citationClick', $event)"
            />
          </p>
          <ul v-else-if="qBlock.type === 'list' && !qBlock.ordered" class="my-1 list-disc space-y-1 pl-5">
            <li v-for="(item, itemIdx) in qBlock.items" :key="itemIdx">
              <MarkdownInlineNodes
                :nodes="item"
                :resolve-citation="props.resolveCitation"
                :hide-unknown-citations="props.hideUnknownCitations"
                @citation-click="emit('citationClick', $event)"
              />
            </li>
          </ul>
          <ol v-else-if="qBlock.type === 'list'" :start="qBlock.start" class="my-1 list-decimal space-y-1 pl-5">
            <li v-for="(item, itemIdx) in qBlock.items" :key="itemIdx">
              <MarkdownInlineNodes
                :nodes="item"
                :resolve-citation="props.resolveCitation"
                :hide-unknown-citations="props.hideUnknownCitations"
                @citation-click="emit('citationClick', $event)"
              />
            </li>
          </ol>
          <p v-else-if="qBlock.type === 'heading'" class="my-1 font-semibold">
            <MarkdownInlineNodes
              :nodes="qBlock.children"
              :resolve-citation="props.resolveCitation"
              :hide-unknown-citations="props.hideUnknownCitations"
              @citation-click="emit('citationClick', $event)"
            />
          </p>
          <pre v-else-if="qBlock.type === 'code'" class="my-1.5 overflow-x-auto rounded bg-[#F3F1EC] p-2.5 font-mono text-xs leading-5 text-[#2C2A27]"><code>{{ qBlock.content }}</code></pre>
        </template>
      </blockquote>

      <div v-else-if="block.type === 'code'" class="overflow-hidden rounded border border-[#E5E2DC] bg-[#F5F3EE]">
        <div v-if="block.lang" class="border-b border-[#E5E2DC] px-3 py-1 font-sans text-[10px] uppercase tracking-wider text-[#8C8881]">
          {{ block.lang }}
        </div>
        <pre class="overflow-x-auto p-3 font-mono text-xs leading-6 text-[#2C2A27]"><code>{{ block.content }}</code></pre>
      </div>

      <div v-else-if="block.type === 'table'" class="overflow-x-auto rounded border border-[#E5E2DC]">
        <table class="w-full border-collapse text-left font-sans text-xs">
          <thead>
            <tr class="border-b border-[#E5E2DC] bg-[#F5F3EE] text-[#5F5C56]">
              <th v-for="(header, hIdx) in block.headers" :key="hIdx" class="px-3 py-2 font-medium">
                <MarkdownInlineNodes
                  :nodes="header"
                  :resolve-citation="props.resolveCitation"
                  :hide-unknown-citations="props.hideUnknownCitations"
                  @citation-click="emit('citationClick', $event)"
                />
              </th>
            </tr>
          </thead>
          <tbody>
            <tr v-for="(row, rIdx) in block.rows" :key="rIdx" class="border-b border-[#EFECE6] last:border-b-0">
              <td v-for="(cell, cIdx) in row" :key="cIdx" class="px-3 py-2 align-top text-[#3F3D39]">
                <MarkdownInlineNodes
                  :nodes="cell"
                  :resolve-citation="props.resolveCitation"
                  :hide-unknown-citations="props.hideUnknownCitations"
                  @citation-click="emit('citationClick', $event)"
                />
              </td>
            </tr>
          </tbody>
        </table>
      </div>

      <hr v-else-if="block.type === 'hr'" class="my-4 border-t border-[#E5E2DC]" />
    </template>
  </div>
</template>
