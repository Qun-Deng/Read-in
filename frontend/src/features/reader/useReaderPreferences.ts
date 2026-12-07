import { ref } from 'vue'

import type { ReaderTheme } from './engine/EpubEngine'
import { READER_FONT_MAX, READER_FONT_MIN } from './readerThemes'

const STORAGE_KEY = 'readin.reader.preferences'

interface Preferences {
  theme: ReaderTheme
  fontPx: number
}

export function useReaderPreferences() {
  const stored = readPreferences()
  const theme = ref<ReaderTheme>(stored.theme)
  const fontPx = ref(stored.fontPx)

  function setTheme(value: ReaderTheme): void {
    theme.value = value
    persist()
  }

  function setFontPx(value: number): void {
    fontPx.value = Math.min(READER_FONT_MAX, Math.max(READER_FONT_MIN, Math.round(value)))
    persist()
  }

  function persist(): void {
    try {
      localStorage.setItem(STORAGE_KEY, JSON.stringify({
        theme: theme.value,
        fontPx: fontPx.value,
      } satisfies Preferences))
    } catch {
      // Preferences stay usable in memory if browser storage is blocked.
    }
  }

  return { theme, fontPx, setTheme, setFontPx }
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
    return { theme, fontPx }
  } catch {
    return { theme: 'paper', fontPx: 18 }
  }
}
