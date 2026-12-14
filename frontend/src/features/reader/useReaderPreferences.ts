import { ref, watch } from 'vue'

import type { ReaderTheme } from './engine/EpubEngine'
import { READER_FONT_MAX, READER_FONT_MIN } from './readerThemes'

const STORAGE_KEY = 'readin.reader.preferences'

interface Preferences {
  theme: ReaderTheme
  fontPx: number
  lineHeight: number
  pageWidth: number
}

export function useReaderPreferences() {
  const stored = readPreferences()
  const theme = ref<ReaderTheme>(stored.theme)
  const fontPx = ref(stored.fontPx)
  const lineHeight = ref(stored.lineHeight)
  const pageWidth = ref(stored.pageWidth)
  watch([theme, fontPx, lineHeight, pageWidth], persist)

  function setTheme(value: ReaderTheme): void {
    theme.value = value
  }

  function setFontPx(value: number): void {
    fontPx.value = Math.min(READER_FONT_MAX, Math.max(READER_FONT_MIN, Math.round(value)))
  }

  function persist(): void {
    try {
      localStorage.setItem(STORAGE_KEY, JSON.stringify({
        theme: theme.value,
        fontPx: fontPx.value,
        lineHeight: lineHeight.value,
        pageWidth: pageWidth.value,
      } satisfies Preferences))
    } catch {
      // Preferences stay usable in memory if browser storage is blocked.
    }
  }

  return { theme, fontPx, setTheme, setFontPx, lineHeight, pageWidth }
}

function readPreferences(): Preferences {
  try {
    const parsed = JSON.parse(localStorage.getItem(STORAGE_KEY) || '{}') as Partial<Preferences>
    const theme = parsed.theme === 'paper' || parsed.theme === 'antique' || parsed.theme === 'night'
      ? parsed.theme
      : 'paper'
    const fontPx = Number.isFinite(parsed.fontPx)
      ? Math.min(READER_FONT_MAX, Math.max(READER_FONT_MIN, Number(parsed.fontPx)))
      : 18
    const lineHeight = Number(parsed.lineHeight)
    const pageWidth = Number(parsed.pageWidth)
    return {
      theme, fontPx,
      lineHeight: lineHeight >= 1.4 && lineHeight <= 2.4 ? lineHeight : 1.9,
      pageWidth: pageWidth >= 600 && pageWidth <= 940 ? pageWidth : 860,
    }
  } catch {
    return { theme: 'paper', fontPx: 18, lineHeight: 1.9, pageWidth: 860 }
  }
}
