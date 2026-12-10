<script setup lang="ts">
import { onBeforeUnmount, onMounted, ref, shallowRef, watch } from 'vue'
import type { Core, ElementDefinition, StylesheetJson } from 'cytoscape'

import { communityColor, type GraphNode, type KnowledgeGraph } from './graphApi'

const props = defineProps<{
  graph: KnowledgeGraph
  selectedId: string | null
  activeCommunityId?: number | null
  label: string
}>()

const emit = defineEmits<{
  select: [id: string | null]
}>()

const container = ref<HTMLElement | null>(null)
const cy = shallowRef<Core | null>(null)

const RELATION_COLORS = { COMPLEMENT: '#5F7F6A', CONTRAST: '#9B5146', EXTENDS: '#4F6D8B' } as const

const style: StylesheetJson = [
  {
    selector: 'node',
    style: {
      label: 'data(label)',
      'font-family': '"Noto Serif SC", "Songti SC", serif',
      'font-size': 11,
      color: '#3F3D39',
      'text-valign': 'bottom',
      'text-margin-y': 5,
      'text-wrap': 'ellipsis',
      'text-max-width': '120px',
      'text-background-color': '#FCFBF9',
      'text-background-opacity': 0.85,
      'text-background-padding': '2px',
      'border-width': 1,
      'border-color': '#FCFBF9',
      'overlay-opacity': 0,
    },
  },
  {
    selector: 'node[type = "BOOK"]',
    style: { shape: 'round-rectangle', width: 'data(size)', height: 'data(size)', 'background-color': '#1A1918', 'font-size': 12, 'font-weight': 600 },
  },
  {
    selector: 'node[type = "CONCEPT"]',
    style: { shape: 'ellipse', width: 'data(size)', height: 'data(size)', 'background-color': 'data(color)', 'font-size': 12 },
  },
  {
    selector: 'node[type = "NOTE"]',
    style: { shape: 'ellipse', width: 12, height: 12, 'background-color': '#6E8B74', 'font-size': 10, color: '#6B6862' },
  },
  {
    selector: 'node[type = "REFLECTION"]',
    style: { shape: 'round-triangle', width: 15, height: 15, 'background-color': '#9A6B52', 'font-size': 10, color: '#6B6862' },
  },
  {
    selector: 'node[type = "PASSAGE"]',
    style: { shape: 'diamond', width: 13, height: 13, 'background-color': '#A9A49B', 'font-size': 10, color: '#6B6862' },
  },
  {
    selector: 'edge',
    style: { width: 'data(width)', 'line-color': '#DDD8CF', 'curve-style': 'bezier', opacity: 0.9 },
  },
  ...(Object.entries(RELATION_COLORS).map(([relation, color]) => ({
    selector: `edge[relationType = "${relation}"]`,
    style: { 'line-color': color, 'line-style': relation === 'CONTRAST' ? 'dashed' : 'solid' },
  })) as StylesheetJson),
  {
    selector: 'edge[type = "RELATES"][!relationType]',
    style: { 'line-color': '#8C8881' },
  },
  { selector: '.faded', style: { opacity: 0.12 } },
  { selector: 'node.selected', style: { 'border-width': 3, 'border-color': '#1A1918' } },
  { selector: 'edge.selected', style: { 'line-color': '#1A1918', width: 3 } },
]

function nodeSize(node: GraphNode): number {
  if (node.type === 'BOOK') return Math.min(46, 24 + node.weight * 2)
  if (node.type === 'CONCEPT') return Math.min(44, 14 + Math.sqrt(node.weight) * 7)
  return 12
}

function elements(graph: KnowledgeGraph): ElementDefinition[] {
  const colorByCommunity = new Map<number, string>(
    (graph.communities ?? []).map((community) => [community.id, communityColor(community.communityIndex)]),
  )
  const nodes = graph.nodes.map((node) => ({
    data: {
      id: node.id,
      label: node.label,
      type: node.type,
      size: nodeSize(node),
      color: node.communityId != null ? (colorByCommunity.get(node.communityId) ?? '#B8894A') : '#B8894A',
      ...(node.communityId != null ? { communityId: node.communityId } : {}),
    },
  }))
  const known = new Set(graph.nodes.map((node) => node.id))
  const edges = graph.edges
    .filter((edge) => known.has(edge.source) && known.has(edge.target))
    .map((edge) => ({
      data: {
        id: edge.id,
        source: edge.source,
        target: edge.target,
        type: edge.type,
        ...(edge.relationType ? { relationType: edge.relationType } : {}),
        width: edge.type === 'RELATES' ? Math.min(6, 1.5 + edge.weight) : Math.min(4, 0.6 + edge.weight * 0.4),
      },
    }))
  return [...nodes, ...edges]
}

function applySelection(id: string | null, communityId: number | null = props.activeCommunityId ?? null): void {
  const core = cy.value
  if (!core) return
  core.elements().removeClass('faded selected')
  if (id) {
    const target = core.getElementById(id)
    if (target.empty()) return
    target.addClass('selected')
    const keep = target.isNode()
      ? target.closedNeighborhood()
      : core.collection().union(target).union(core.$id(id).connectedNodes())
    core.elements().not(keep).addClass('faded')
    return
  }
  if (communityId !== null) {
    const members = core.nodes().filter((node) => node.data('communityId') === communityId)
    if (members.empty()) return
    const keep = members.closedNeighborhood()
    core.elements().not(keep).addClass('faded')
  }
}

function layout(): void {
  cy.value?.layout({
    name: 'fcose',
    animate: false,
    randomize: true,
    quality: 'default',
    nodeRepulsion: () => 9000,
    idealEdgeLength: () => 90,
    nodeSeparation: 60,
    packComponents: true,
    fit: true,
    padding: 40,
  } as never).run()
}

onMounted(async () => {
  const [{ default: cytoscape }, { default: fcose }] = await Promise.all([import('cytoscape'), import('cytoscape-fcose')])
  cytoscape.use(fcose)
  if (!container.value) return
  const core = cytoscape({
    container: container.value,
    elements: elements(props.graph),
    style,
    minZoom: 0.2,
    maxZoom: 1.6,
    wheelSensitivity: 0.3,
  })
  core.on('tap', (event) => {
    emit('select', event.target === core ? null : (event.target.id() as string))
  })
  cy.value = core
  layout()
  applySelection(props.selectedId)
})

watch(() => props.graph, (graph) => {
  const core = cy.value
  if (!core) return
  core.elements().remove()
  core.add(elements(graph))
  layout()
  applySelection(props.selectedId)
})

watch(() => props.selectedId, (id) => {
  applySelection(id, props.activeCommunityId ?? null)
  const core = cy.value
  if (id && core) {
    const element = core.getElementById(id)
    if (element.nonempty() && element.isNode()) core.animate({ center: { eles: element } }, { duration: 250 })
  }
})

watch(() => props.activeCommunityId, (communityId) => {
  applySelection(props.selectedId, communityId ?? null)
})

function fit(): void {
  cy.value?.animate({ fit: { eles: cy.value.elements(), padding: 30 } }, { duration: 250 })
}

defineExpose({ fit })

onBeforeUnmount(() => cy.value?.destroy())
</script>

<template>
  <div ref="container" role="img" :aria-label="label" class="size-full" data-testid="graph-canvas" />
</template>
