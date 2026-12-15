<script setup lang="ts">
import { computed } from 'vue'
import { useQuery } from '@tanstack/vue-query'
import { Unlink } from 'lucide-vue-next'
import { linksBetween, nodeLocation, NODE_TYPE_LABELS, RELATION_LABELS, type GraphEdge, type GraphNode } from './graphApi'

const props = defineProps<{ edge: GraphEdge; source?: GraphNode; target?: GraphNode }>()
const emit = defineEmits<{ select: [id: string]; remove: [edge: GraphEdge] }>()
const aggregate = computed(() => props.edge.type === 'RELATES' && !props.edge.linkId)
const { data, isError, isPending, refetch } = useQuery({
  queryKey: computed(() => ['link-pairs', props.source?.bookId, props.target?.bookId]),
  enabled: computed(() => aggregate.value && !!props.source?.bookId && !!props.target?.bookId),
  queryFn: () => linksBetween(props.source!.bookId!, props.target!.bookId!),
})
const pairs = computed(() => aggregate.value ? data.value ?? [] : [{
  id: props.edge.linkId, sourceNote: props.source, target: props.target,
  explanation: props.edge.explanation, relationType: props.edge.relationType,
}])
</script>

<template>
  <div class="mt-3 space-y-4 text-xs leading-5">
    <p v-if="!source || !target">关联来源已失效</p>
    <p v-else-if="aggregate && isError" role="alert">来源加载失败 <button class="underline" @click="refetch()">重试</button></p>
    <p v-else-if="aggregate && isPending">正在核对来源…</p>
    <p v-else-if="!pairs.length">关联已移除或来源失效</p>
    <template v-else>
      <section v-for="pair in pairs" :key="pair.id ?? edge.id" class="border-t border-[#E5E2DC] pt-3">
        <div class="grid grid-cols-2 gap-4" data-testid="relation-sources">
          <div v-for="node in [pair.sourceNote, pair.target]" :key="node?.id" class="min-w-0 break-words">
            <template v-if="node">
              <p class="text-[#68655F]">{{ NODE_TYPE_LABELS[node.type] }} · {{ node.bookTitle || '全书架' }}</p>
              <p v-if="node.chapterTitle" class="text-[#68655F]">{{ node.chapterTitle }}</p>
              <p v-if="aggregate" class="my-1 font-serif text-sm">{{ node.label }}</p>
              <button v-else type="button" class="focus-ring my-1 block text-left font-serif text-sm hover:underline" @click="emit('select', node.id)">{{ node.label }}</button>
              <RouterLink v-if="nodeLocation(node)" :to="nodeLocation(node)!" class="focus-ring text-[#365F50] underline">
                {{ node.type === 'REFLECTION' ? '查看札记' : node.type === 'BOOK' ? '打开本书图谱' : node.type === 'PASSAGE' ? '回原文（章级定位）' : '回到原文' }}
              </RouterLink>
              <span v-else-if="node.type !== 'CONCEPT'" class="text-[#7A7770]">暂无可用位置</span>
            </template>
          </div>
        </div>
        <p class="mt-3 text-[#5F5C56]">
          <strong v-if="pair.relationType">{{ RELATION_LABELS[pair.relationType] }}：</strong>
          {{ pair.explanation || (edge.type === 'MENTIONS' ? '正文中提及了这个概念' : '暂无关联说明') }}
        </p>
        <button v-if="aggregate && pair.id" class="focus-ring mt-2 inline-flex items-center gap-1 text-[#8B4940]"
          @click="emit('remove', { ...edge, linkId: pair.id })"><Unlink :size="12" />移除关联</button>
      </section>
    </template>
  </div>
</template>
