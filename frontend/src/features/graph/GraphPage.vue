<script setup lang="ts">
import AppShell from '@/shared/components/AppShell.vue'
import PageHeader from '@/shared/components/PageHeader.vue'

import GraphView from './GraphView.vue'
</script>

<template>
  <AppShell active="graph">
    <PageHeader eyebrow="INTERTEXT" title="互文图谱">书与书之间，反复回来的那些念头</PageHeader>
    <GraphView class="mt-6" />
  </AppShell>
</template>
