<script setup lang="ts">
import type { MarkdownInline } from './parseMarkdown'

export interface ResolvedCitation {
  ariaLabel: string
}

const props = defineProps<{
  nodes: MarkdownInline[]
  resolveCitation?: (label: string) => ResolvedCitation | undefined
  hideUnknownCitations?: boolean
}>()

const emit = defineEmits<{
  citationClick: [label: string]
}>()
</script>

<template>
  <template v-for="(node, index) in props.nodes" :key="index">
    <template v-if="node.type === 'text'">{{ node.text }}</template>
    <br v-else-if="node.type === 'break'" />
    <strong v-else-if="node.type === 'strong'" class="font-semibold text-[#1A1918]">
      <MarkdownInlineNodes
        :nodes="node.children"
        :resolve-citation="props.resolveCitation"
        :hide-unknown-citations="props.hideUnknownCitations"
        @citation-click="emit('citationClick', $event)"
      />
    </strong>
    <em v-else-if="node.type === 'em'" class="italic">
      <MarkdownInlineNodes
        :nodes="node.children"
        :resolve-citation="props.resolveCitation"
        :hide-unknown-citations="props.hideUnknownCitations"
        @citation-click="emit('citationClick', $event)"
      />
    </em>
    <del v-else-if="node.type === 'del'" class="text-[#8C8881] line-through">
      <MarkdownInlineNodes
        :nodes="node.children"
        :resolve-citation="props.resolveCitation"
        :hide-unknown-citations="props.hideUnknownCitations"
        @citation-click="emit('citationClick', $event)"
      />
    </del>
    <code
      v-else-if="node.type === 'code'"
      class="rounded bg-[#F3F1EC] px-1.5 py-0.5 font-mono text-[0.86em] text-[#3F3D39]"
    >{{ node.text }}</code>
    <a
      v-else-if="node.type === 'link'"
      :href="node.href"
      target="_blank"
      rel="noopener noreferrer"
      class="text-[#7A5A2E] underline decoration-[#D8C5A3] underline-offset-4 hover:text-[#1A1918]"
    >{{ node.text }}</a>
    <template v-else-if="node.type === 'citation'">
      <button
        v-if="props.resolveCitation?.(node.label)"
        type="button"
        class="focus-ring mx-0.5 inline-block rounded bg-[#F3EBDD] px-1 align-super font-sans text-[10px] leading-4 text-[#7A5A2E] hover:bg-[#EADBC2]"
        :aria-label="props.resolveCitation(node.label)!.ariaLabel"
        @click="emit('citationClick', node.label)"
      >{{ node.label }}</button>
      <template v-else-if="!props.hideUnknownCitations">[{{ node.label }}]</template>
    </template>
  </template>
</template>
