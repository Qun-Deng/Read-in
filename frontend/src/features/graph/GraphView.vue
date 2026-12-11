<script setup lang="ts">
import { computed, ref, watch } from 'vue'
import { ArrowUpRight, LoaderCircle, Maximize2, RefreshCw, Sparkles, Unlink, Waypoints } from 'lucide-vue-next'
import { useQuery, useQueryClient } from '@tanstack/vue-query'

import { ApiError } from '@/shared/api/api-error'
import ConfirmModal from '@/shared/components/ConfirmModal.vue'

import KnowledgeGraphCanvas from './KnowledgeGraphCanvas.vue'
import {
  communityAssistantLocation,
  communityColor,
  DEFAULT_CONCEPTS,
  edgeAssistantLocation,
  getGraph,
  NODE_TYPE_LABELS,
  nodeAssistantLocation,
  nodeLocation,
  rebuildGraphCommunities,
  RELATION_LABELS,
  removeLink,
  type GraphCommunity,
  type GraphEdge,
  type GraphNode,
} from './graphApi'

const props = defineProps<{
  /** Omit for the whole library. */
  bookId?: number
}>()

const CONCEPT_OPTIONS = [20, DEFAULT_CONCEPTS, 80] as const
const concepts = ref<number>(DEFAULT_CONCEPTS)
const selectedId = ref<string | null>(null)
const activeCommunityId = ref<number | null>(null)
const rebuilding = ref(false)
const rebuildError = ref('')
const canvas = ref<InstanceType<typeof KnowledgeGraphCanvas> | null>(null)
const queryClient = useQueryClient()

const graphQuery = useQuery({
  queryKey: computed(() => ['graph', props.bookId ?? 'all', concepts.value]),
  queryFn: () => getGraph({ bookId: props.bookId, concepts: concepts.value }),
})
const graph = computed(() => graphQuery.data.value)
watch(() => props.bookId, () => {
  selectedId.value = null
  activeCommunityId.value = null
})

const communities = computed<GraphCommunity[]>(() => graph.value?.communities ?? [])
const communitiesById = computed(() => new Map(communities.value.map((community) => [community.id, community])))
const activeCommunity = computed(() => (activeCommunityId.value !== null
  ? communitiesById.value.get(activeCommunityId.value) ?? null
  : null))
const selectedNodeCommunity = computed(() => (selectedNode.value?.communityId != null
  ? communitiesById.value.get(selectedNode.value.communityId) ?? null
  : null))

function selectCommunity(id: number | null): void {
  activeCommunityId.value = id
  selectedId.value = null
}

function conceptNodeIdByLabel(label: string): string | null {
  const found = (graph.value?.nodes ?? []).find((node) => node.type === 'CONCEPT' && node.label === label)
  return found?.id ?? null
}

async function rebuildCommunities(): Promise<void> {
  if (rebuilding.value) return
  rebuilding.value = true
  rebuildError.value = ''
  try {
    await rebuildGraphCommunities()
    await queryClient.invalidateQueries({ queryKey: ['graph'] })
  } catch (error) {
    rebuildError.value = error instanceof ApiError ? error.message : '主题簇重算失败，请稍后重试'
  } finally {
    rebuilding.value = false
  }
}

const nodesById = computed(() => new Map((graph.value?.nodes ?? []).map((node) => [node.id, node])))
const isEmpty = computed(() => graph.value !== undefined && graph.value.nodes.length === 0)
const canvasLabel = computed(() => {
  const nodes = graph.value?.nodes ?? []
  const count = (type: GraphNode['type']) => nodes.filter((node) => node.type === type).length
  return props.bookId === undefined
    ? `互文图谱：${count('BOOK')} 本书，${count('CONCEPT')} 个概念`
    : `本书图谱：${count('CONCEPT')} 个概念，${count('NOTE') + count('REFLECTION')} 条笔记与札记`
})
const topConcepts = computed(() => (graph.value?.nodes ?? [])
  .filter((node) => node.type === 'CONCEPT')
  .sort((a, b) => b.weight - a.weight)
  .slice(0, 16))
const legend = computed(() => {
  const present = new Set((graph.value?.nodes ?? []).map((node) => node.type))
  return (['BOOK', 'CONCEPT', 'NOTE', 'REFLECTION', 'PASSAGE'] as const).filter((type) => present.has(type))
})

const selectedNode = computed(() => (selectedId.value ? nodesById.value.get(selectedId.value) ?? null : null))
const selectedEdge = computed(() => (selectedId.value && !selectedNode.value
  ? graph.value?.edges.find((edge) => edge.id === selectedId.value) ?? null
  : null))

interface Neighbour { node: GraphNode; edge: GraphEdge }
const neighbours = computed<Neighbour[]>(() => {
  const node = selectedNode.value
  if (!node || !graph.value) return []
  return graph.value.edges.flatMap((edge) => {
    const otherId = edge.source === node.id ? edge.target : edge.target === node.id ? edge.source : null
    const other = otherId ? nodesById.value.get(otherId) : undefined
    return other ? [{ node: other, edge }] : []
  }).sort((a, b) => Number(b.edge.type === 'RELATES') - Number(a.edge.type === 'RELATES') || b.node.weight - a.node.weight)
})

function place(node: GraphNode): string {
  return [node.bookTitle, node.chapterTitle].filter(Boolean).join(' · ')
}

const removing = ref<GraphEdge | null>(null)
const removeBusy = ref(false)
const removeError = ref('')

async function confirmRemove(): Promise<void> {
  const edge = removing.value
  if (!edge?.linkId || removeBusy.value) return
  removeBusy.value = true
  removeError.value = ''
  try {
    await removeLink(edge.linkId)
    removing.value = null
    if (selectedId.value === edge.id) selectedId.value = null
    await queryClient.invalidateQueries({ queryKey: ['graph'] })
    await queryClient.invalidateQueries({ queryKey: ['note-links'] })
  } catch (error) {
    removeError.value = error instanceof ApiError ? error.message : '移除失败，请稍后重试'
  } finally {
    removeBusy.value = false
  }
}
</script>

<template>
  <section class="text-[#1A1918]">
    <div class="flex flex-wrap items-center gap-x-4 gap-y-2 text-[11px] text-[#7A7770]">
      <ul v-if="legend.length" class="flex flex-wrap items-center gap-x-3 gap-y-1" aria-label="图例">
        <li v-for="type in legend" :key="type" class="flex items-center gap-1.5">
          <span class="graph-legend-mark" :data-type="type" aria-hidden="true" />{{ NODE_TYPE_LABELS[type] }}
        </li>
        <li class="flex items-center gap-1.5"><span class="h-0.5 w-4 bg-[#5F7F6A]" aria-hidden="true" />补充</li>
        <li class="flex items-center gap-1.5"><span class="h-0 w-4 border-t-2 border-dashed border-[#9B5146]" aria-hidden="true" />对照</li>
        <li class="flex items-center gap-1.5"><span class="h-0.5 w-4 bg-[#4F6D8B]" aria-hidden="true" />延伸</li>
      </ul>
      <div class="ml-auto flex items-center gap-2">
        <label class="flex items-center gap-1.5">
          概念数
          <select v-model.number="concepts" class="focus-ring rounded border border-[#E5E2DC] bg-transparent px-1.5 py-1 text-[11px]">
            <option v-for="option in CONCEPT_OPTIONS" :key="option" :value="option">{{ option }}</option>
          </select>
        </label>
        <button
          v-if="bookId === undefined && graph && !isEmpty"
          type="button"
          class="focus-ring flex items-center gap-1 rounded border border-[#E5E2DC] px-2 py-1 hover:text-[#1A1918] disabled:opacity-50"
          :disabled="rebuilding"
          data-testid="graph-rebuild-communities"
          @click="rebuildCommunities"
        >
          <RefreshCw :size="12" :class="{ 'animate-spin': rebuilding }" aria-hidden="true" />
          {{ rebuilding ? '聚类中…' : '聚类主题' }}
        </button>
        <button type="button" class="focus-ring flex items-center gap-1 rounded border border-[#E5E2DC] px-2 py-1 hover:text-[#1A1918]" :disabled="!graph || isEmpty" @click="canvas?.fit()">
          <Maximize2 :size="12" aria-hidden="true" />适配视图
        </button>
      </div>
    </div>

    <p v-if="rebuildError" role="alert" class="mt-2 text-xs text-[#8B4940]">{{ rebuildError }}</p>

    <div v-if="communities.length" class="mt-3 flex flex-wrap items-center gap-1.5" role="group" aria-label="思想主题簇" data-testid="graph-communities">
      <button
        type="button"
        class="focus-ring rounded-full border px-2.5 py-1 text-[11px] transition-colors"
        :class="activeCommunityId === null
          ? 'border-[#1A1918] bg-[#1A1918] text-white'
          : 'border-[#E5E2DC] text-[#5F5C56] hover:border-[#C9C4BA]'"
        @click="selectCommunity(null)"
      >
        全部主题
      </button>
      <button
        v-for="community in communities"
        :key="community.id"
        type="button"
        class="focus-ring inline-flex items-center gap-1.5 rounded-full border px-2.5 py-1 text-[11px] transition-colors"
        :class="activeCommunityId === community.id
          ? 'border-[#B8894A] bg-[#F3EBDD] text-[#7A5A2E]'
          : 'border-[#E5E2DC] text-[#3F3D39] hover:border-[#B8894A]'"
        @click="selectCommunity(activeCommunityId === community.id ? null : community.id)"
      >
        <span class="size-2 rounded-full" :style="{ backgroundColor: communityColor(community.communityIndex) }" aria-hidden="true" />
        <span>{{ community.title }}</span>
        <span class="text-[10px] text-[#8C8881]">{{ community.bookCount }}本</span>
      </button>
    </div>

    <p v-if="graph && graph.pendingSources > 0" class="mt-3 text-xs text-[#8C8881]" data-testid="graph-pending">
      还有 {{ graph.pendingSources }} 条笔记或札记正在整理进图谱。
    </p>
    <p v-if="graph?.truncated" class="mt-1 text-xs text-[#8C8881]">只显示了最常出现的部分概念，可调大概念数查看更多。</p>

    <div v-if="graphQuery.isPending.value" class="mt-6 flex h-[420px] items-center justify-center rounded border border-[#E5E2DC] text-xs text-[#8C8881]">
      <LoaderCircle :size="16" class="mr-2 animate-spin" aria-hidden="true" />正在铺开图谱
    </div>
    <div v-else-if="graphQuery.isError.value" role="alert" class="mt-6 rounded border border-[#E5E2DC] p-6 text-sm text-[#8B4940]">
      图谱加载失败，请稍后重试。
    </div>
    <div v-else-if="isEmpty" class="mt-6 flex flex-col items-center rounded border border-dashed border-[#D8D4CC] px-6 py-14 text-center" data-testid="graph-empty">
      <Waypoints :size="22" class="text-[#B8894A]" aria-hidden="true" />
      <p class="mt-3 font-serif text-lg">图谱还是一片空白</p>
      <p class="mt-2 max-w-sm text-xs leading-5 text-[#7A7770]">
        {{ bookId === undefined
          ? '在书里划线、写批注或读后札记，反复出现的概念和彼此呼应的段落会在这里连成网。'
          : '在这本书里划线、写批注或读后札记，书中的概念和前后呼应的段落会在这里连起来。' }}
      </p>
    </div>
    <div v-else-if="graph" class="mt-4 grid gap-4 lg:grid-cols-[minmax(0,1fr)_340px]">
      <div class="h-[440px] overflow-hidden rounded border border-[#E5E2DC] bg-[#FCFBF9] sm:h-[580px] lg:h-[calc(100dvh-270px)] lg:min-h-[500px]">
        <KnowledgeGraphCanvas
          ref="canvas"
          :graph="graph"
          :selected-id="selectedId"
          :active-community-id="activeCommunityId"
          :label="canvasLabel"
          @select="selectedId = $event"
        />
      </div>

      <aside class="rounded border border-[#E5E2DC] p-4 text-sm lg:max-h-[calc(100dvh-270px)] lg:min-h-[500px] lg:overflow-y-auto" aria-live="polite" data-testid="graph-detail">
        <template v-if="selectedNode">
          <p class="text-[10px] tracking-[0.16em] text-[#8C8881]">{{ NODE_TYPE_LABELS[selectedNode.type] }}</p>
          <h3 class="mt-2 font-serif text-base leading-6">{{ selectedNode.label }}</h3>
          <button
            v-if="selectedNodeCommunity"
            type="button"
            class="focus-ring mt-2 inline-flex items-center gap-1.5 rounded-full border border-[#E8D9BF] bg-[#FBF6EC] px-2 py-0.5 text-[11px] text-[#7A5A2E] hover:border-[#B8894A]"
            @click="selectCommunity(selectedNodeCommunity.id)"
          >
            <span class="size-2 rounded-full" :style="{ backgroundColor: communityColor(selectedNodeCommunity.communityIndex) }" aria-hidden="true" />
            主题簇：{{ selectedNodeCommunity.title }}
          </button>
          <p v-if="place(selectedNode) && selectedNode.type !== 'BOOK'" class="mt-1 text-[11px] text-[#8C8881]">{{ place(selectedNode) }}</p>
          <div class="mt-3 flex flex-wrap items-center gap-3">
            <RouterLink v-if="nodeLocation(selectedNode)" :to="nodeLocation(selectedNode)!" class="focus-ring inline-flex items-center gap-1 text-xs text-[#4F6D8B] hover:underline">
              {{ selectedNode.type === 'BOOK' ? '打开本书图谱' : selectedNode.type === 'REFLECTION' ? '查看札记' : '回到原文' }}
              <ArrowUpRight :size="12" aria-hidden="true" />
            </RouterLink>
            <RouterLink
              :to="nodeAssistantLocation(selectedNode)"
              class="focus-ring inline-flex items-center gap-1 rounded border border-[#E8D9BF] bg-[#FBF6EC] px-2 py-1 text-xs text-[#7A5A2E] hover:border-[#B8894A] hover:bg-[#F3EBDD]"
              data-testid="graph-node-ask"
            >
              <Sparkles :size="11" aria-hidden="true" />问伴读
            </RouterLink>
          </div>
          <h4 v-if="neighbours.length" class="mt-5 text-[11px] text-[#8C8881]">相连的 {{ neighbours.length }} 项</h4>
          <ul class="mt-2 space-y-2">
            <li v-for="item in neighbours" :key="item.edge.id" class="rounded border border-[#EFECE6] p-2.5">
              <button type="button" class="focus-ring block w-full text-left" @click="selectedId = item.node.id">
                <span class="text-[10px] text-[#8C8881]">
                  {{ NODE_TYPE_LABELS[item.node.type] }}<template v-if="item.edge.relationType"> · {{ RELATION_LABELS[item.edge.relationType] }}</template>
                  <template v-else-if="item.edge.type === 'RELATES'"> · {{ item.edge.weight }} 处呼应</template>
                </span>
                <span class="mt-0.5 block text-xs leading-5">{{ item.node.label }}</span>
              </button>
              <p v-if="item.edge.explanation" class="mt-1.5 text-[11px] leading-5 text-[#6B6862]">{{ item.edge.explanation }}</p>
              <button v-if="item.edge.linkId" type="button" class="focus-ring mt-1.5 flex items-center gap-1 text-[11px] text-[#8B4940]" @click="removing = item.edge">
                <Unlink :size="11" aria-hidden="true" />移除关联
              </button>
            </li>
          </ul>
        </template>
        <template v-else-if="selectedEdge">
          <p class="text-[10px] tracking-[0.16em] text-[#8C8881]">
            {{ selectedEdge.relationType ? RELATION_LABELS[selectedEdge.relationType] : selectedEdge.type === 'RELATES' ? `${selectedEdge.weight} 处呼应` : '提及' }}
          </p>
          <div class="mt-3 space-y-2">
            <button v-for="end in [selectedEdge.source, selectedEdge.target]" :key="end" type="button" class="focus-ring block w-full rounded border border-[#EFECE6] p-2.5 text-left" @click="selectedId = end">
              <span class="text-[10px] text-[#8C8881]">{{ NODE_TYPE_LABELS[nodesById.get(end)!.type] }}</span>
              <span class="mt-0.5 block text-xs leading-5">{{ nodesById.get(end)!.label }}</span>
            </button>
          </div>
          <p v-if="selectedEdge.explanation" class="mt-3 text-xs leading-5 text-[#5F5C56]">{{ selectedEdge.explanation }}</p>
          <div class="mt-3 flex flex-wrap items-center gap-3">
            <RouterLink
              :to="edgeAssistantLocation(selectedEdge, nodesById.get(selectedEdge.source), nodesById.get(selectedEdge.target))"
              class="focus-ring inline-flex items-center gap-1 rounded border border-[#E8D9BF] bg-[#FBF6EC] px-2.5 py-1 text-xs text-[#7A5A2E] hover:border-[#B8894A] hover:bg-[#F3EBDD]"
              data-testid="graph-edge-ask"
            >
              <Sparkles :size="11" aria-hidden="true" />与伴读深聊这段关联
            </RouterLink>
            <button v-if="selectedEdge.linkId" type="button" class="focus-ring flex items-center gap-1 text-xs text-[#8B4940]" @click="removing = selectedEdge">
              <Unlink :size="12" aria-hidden="true" />移除关联
            </button>
          </div>
        </template>
        <template v-else-if="activeCommunity">
          <div data-testid="graph-community-detail">
            <p class="flex items-center gap-1.5 text-[10px] tracking-[0.16em] text-[#8C8881]">
              <span class="size-2 rounded-full" :style="{ backgroundColor: communityColor(activeCommunity.communityIndex) }" aria-hidden="true" />
              思想主题簇 · {{ activeCommunity.bookCount }} 本书 · {{ activeCommunity.conceptCount }} 个概念
            </p>
            <h3 class="mt-2 font-serif text-base leading-6">{{ activeCommunity.title }}</h3>
            <p class="mt-2 text-xs leading-5 text-[#5F5C56]">{{ activeCommunity.summary }}</p>
            <RouterLink
              :to="communityAssistantLocation(activeCommunity)"
              class="focus-ring mt-3 inline-flex items-center gap-1.5 rounded border border-[#B8894A] bg-[#FBF6EC] px-2.5 py-1.5 text-xs text-[#7A5A2E] hover:bg-[#F3EBDD]"
              data-testid="graph-community-ask"
            >
              <Sparkles :size="12" aria-hidden="true" />与伴读助手深聊该脉络
            </RouterLink>
            <h4 v-if="activeCommunity.bookTitles.length" class="mt-5 text-[11px] text-[#8C8881]">涉及书籍</h4>
            <p v-if="activeCommunity.bookTitles.length" class="mt-1.5 text-xs leading-5 text-[#3F3D39]">
              {{ activeCommunity.bookTitles.map((t) => `《${t}》`).join('、') }}
            </p>
            <h4 v-if="activeCommunity.concepts.length" class="mt-4 text-[11px] text-[#8C8881]">簇内概念</h4>
            <div class="mt-2 flex flex-wrap gap-1.5">
              <button
                v-for="label in activeCommunity.concepts"
                :key="label"
                type="button"
                class="focus-ring rounded-full border border-[#E5E2DC] px-2.5 py-1 text-xs hover:border-[#B8894A]"
                @click="conceptNodeIdByLabel(label) && (selectedId = conceptNodeIdByLabel(label))"
              >
                {{ label }}
              </button>
            </div>
          </div>
        </template>
        <template v-else>
          <p class="text-xs leading-5 text-[#7A7770]">点选图中的书、概念或笔记，查看它连着什么。</p>
          <h4 v-if="topConcepts.length" class="mt-5 text-[11px] text-[#8C8881]">常见概念</h4>
          <div class="mt-2 flex flex-wrap gap-1.5">
            <button
              v-for="concept in topConcepts"
              :key="concept.id"
              type="button"
              class="focus-ring rounded-full border border-[#E5E2DC] px-2.5 py-1 text-xs hover:border-[#B8894A]"
              @click="selectedId = concept.id"
            >
              {{ concept.label }}<span class="ml-1 text-[10px] text-[#9A968F]">{{ concept.weight }}</span>
            </button>
          </div>
        </template>
      </aside>
    </div>

    <ConfirmModal
      :open="removing !== null"
      title="移除这条关联？"
      description="移除后，这两段内容不会再被自动连在一起。"
      confirm-label="移除"
      :busy="removeBusy"
      :error="removeError"
      @cancel="removing = null"
      @confirm="confirmRemove"
    />
  </section>
</template>

<style scoped>
.graph-legend-mark {
  display: inline-block;
  width: 9px;
  height: 9px;
}
.graph-legend-mark[data-type='BOOK'] { background: #1A1918; border-radius: 2px; }
.graph-legend-mark[data-type='CONCEPT'] { background: #B8894A; border-radius: 9999px; }
.graph-legend-mark[data-type='NOTE'] { background: #6E8B74; border-radius: 9999px; width: 7px; height: 7px; }
.graph-legend-mark[data-type='REFLECTION'] { background: #9A6B52; clip-path: polygon(50% 0, 100% 100%, 0 100%); }
.graph-legend-mark[data-type='PASSAGE'] { background: #A9A49B; transform: rotate(45deg); width: 7px; height: 7px; }
</style>
