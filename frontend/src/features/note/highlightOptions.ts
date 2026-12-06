import type { HighlightColor } from '@/features/reader/engine/EpubEngine'

export const HIGHLIGHT_OPTIONS: {
  value: HighlightColor
  label: string
  swatch: string
}[] = [
  { value: 'YELLOW', label: '核心观点', swatch: '#EAC54F' },
  { value: 'BLUE', label: '概念定义', swatch: '#689BD0' },
  { value: 'GREEN', label: '实践方法', swatch: '#6CB280' },
  { value: 'RED', label: '存疑 / 反驳', swatch: '#D86C6C' },
]

export function highlightSwatch(color: HighlightColor): string {
  return HIGHLIGHT_OPTIONS.find((option) => option.value === color)?.swatch ?? '#EAC54F'
}
