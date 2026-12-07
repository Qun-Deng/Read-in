import type { Component } from 'vue'
import { BookOpen, CalendarDays, ChartColumn, NotebookPen, Waves } from 'lucide-vue-next'

export type NavKey = 'bookshelf' | 'notes' | 'echoes' | 'stats' | 'plan'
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
  { key: 'notes', label: '全部笔记', icon: NotebookPen, to: '/notes' },
  { key: 'echoes', label: '跨书回声', icon: Waves, to: '/echoes' },
  { key: 'stats', label: '阅读统计', icon: ChartColumn, to: '/stats' },
  { key: 'plan', label: '阅读计划', icon: CalendarDays, to: '/plan' },
]
