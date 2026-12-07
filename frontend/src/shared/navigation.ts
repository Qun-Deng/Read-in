import type { Component } from 'vue'
import { BookOpen, ChartColumn, Feather, Waves } from 'lucide-vue-next'

export type NavKey = 'bookshelf' | 'reflections' | 'echoes' | 'progress'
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
  { key: 'bookshelf', label: '我的书架', icon: BookOpen, to: '/' },
  { key: 'reflections', label: '读后札记', icon: Feather, to: '/reflections' },
  { key: 'echoes', label: '跨书回声', icon: Waves, to: '/echoes' },
  { key: 'progress', label: '阅读进程', icon: ChartColumn, to: '/progress' },
]
