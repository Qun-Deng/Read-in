import type { Component } from 'vue'
import { BookOpen, ChartColumn, Feather, LayoutDashboard, Sparkles, Waypoints } from 'lucide-vue-next'

export type NavKey = 'home' | 'assistant' | 'bookshelf' | 'reflections' | 'graph' | 'progress'
/** Pages reachable from the shell; settings lives behind the account avatar, not in NAV_ITEMS. */
export type ShellKey = NavKey | 'settings'

export interface NavItem {
  key: NavKey
  label: string
  icon: Component
  to: string
}

/** Single source of truth for the primary navigation, desktop and mobile alike. */
export const NAV_ITEMS: readonly NavItem[] = [
  { key: 'home', label: '仪表盘', icon: LayoutDashboard, to: '/' },
  { key: 'assistant', label: '伴读助手', icon: Sparkles, to: '/assistant' },
  { key: 'bookshelf', label: '我的书架', icon: BookOpen, to: '/books' },
  { key: 'reflections', label: '读后札记', icon: Feather, to: '/reflections' },
  { key: 'graph', label: '互文图谱', icon: Waypoints, to: '/graph' },
  { key: 'progress', label: '阅读进程', icon: ChartColumn, to: '/progress' },
]
