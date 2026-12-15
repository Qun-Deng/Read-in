import type { HighlightColor } from '@/features/reader/engine/EpubEngine'

export const HIGHLIGHT_OPTIONS: {
  value: HighlightColor
  label: string
  swatch: string
  accent: string
}[] = [
  { value: 'YELLOW', label: '核心观点', swatch: '#E8BE4A', accent: '#C49524' },
  { value: 'BLUE', label: '概念定义', swatch: '#5E92C6', accent: '#3F72A6' },
  { value: 'GREEN', label: '实践方法', swatch: '#5FA876', accent: '#3F8657' },
  { value: 'RED', label: '存疑 / 反驳', swatch: '#D46A62', accent: '#B44B43' },
  { value: 'PURPLE', label: '佳句摘抄', swatch: '#A180CF', accent: '#8054B2' },
  { value: 'GRAY', label: '辅助理解', swatch: '#969BA1', accent: '#697078' },
]

export function highlightSwatch(color: HighlightColor): string {
  return HIGHLIGHT_OPTIONS.find((option) => option.value === color)?.swatch ?? '#E8BE4A'
}

export function highlightAccent(color: HighlightColor): string {
  return HIGHLIGHT_OPTIONS.find((option) => option.value === color)?.accent ?? '#C49524'
}
