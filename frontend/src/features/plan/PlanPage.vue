<script setup lang="ts">
import AppShell from '@/shared/components/AppShell.vue'
import PageHeader from '@/shared/components/PageHeader.vue'

import PlanPanel from './PlanPanel.vue'
</script>

<template>
  <AppShell active="plan">
    <PageHeader eyebrow="READING PLAN" title="阅读计划">版本、证据与下一步安排</PageHeader>
    <PlanPanel />
  </AppShell>
</template>
