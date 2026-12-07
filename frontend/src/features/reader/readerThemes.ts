import type { ReaderTheme } from './engine/EpubEngine'

export const READER_THEME_OPTIONS: readonly { value: ReaderTheme; label: string; color: string }[] = [
  { value: 'paper', label: '暖白纸', color: '#FCFBF9' },
  { value: 'antique', label: '复古米', color: '#F3F1EC' },
  { value: 'night', label: '暗夜墨', color: '#18181B' },
]

export const READER_FONT_MIN = 14
export const READER_FONT_MAX = 22
