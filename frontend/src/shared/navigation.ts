import type { Component } from 'vue'
import { BookOpen, ChartColumn, NotebookPen, UserRound, Waves } from 'lucide-vue-next'

export type NavKey = 'bookshelf' | 'notes' | 'echoes' | 'stats' | 'profile'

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
  { key: 'profile', label: '画像与计划', icon: UserRound, to: '/profile' },
]
