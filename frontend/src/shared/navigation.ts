import type { Component } from 'vue'
import { BookOpen, ChartColumn, House, Sparkles } from 'lucide-vue-next'

export type NavKey = 'home' | 'assistant' | 'bookshelf' | 'progress'
/** Pages reachable from the shell; settings lives behind the account avatar, not in NAV_ITEMS. */
export type ShellKey = NavKey | 'settings'

export interface NavItem {
  key: NavKey
  label: string
  icon: Component
  to: string
}

export const NAV_ITEMS: readonly NavItem[] = [
  { key: 'home', label: '首页', icon: House, to: '/' },
  { key: 'assistant', label: '伴读助手', icon: Sparkles, to: '/assistant' },
  { key: 'bookshelf', label: '我的书架', icon: BookOpen, to: '/books' },
  { key: 'progress', label: '阅读进程', icon: ChartColumn, to: '/progress' },
]
