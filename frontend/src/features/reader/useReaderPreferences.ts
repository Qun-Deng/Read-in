import { computed, ref } from 'vue'

export type ReaderTheme = 'paper' | 'sage' | 'night'

const STORAGE_KEY = 'readin.reader.preferences'

interface ReaderPreferences {
  theme: ReaderTheme
  fontSize: number
}

export function useReaderPreferences() {
  const stored = readPreferences()
  const theme = ref<ReaderTheme>(stored.theme)
  const fontSize = ref(stored.fontSize)

  const isNight = computed(() => theme.value === 'night')

  function setTheme(value: ReaderTheme): void {
    theme.value = value
    persist()
  }

  function increaseFont(): void {
    fontSize.value = Math.min(130, fontSize.value + 5)
    persist()
  }

  function decreaseFont(): void {
    fontSize.value = Math.max(75, fontSize.value - 5)
    persist()
  }

  function persist(): void {
    try {
      localStorage.setItem(STORAGE_KEY, JSON.stringify({
        theme: theme.value,
        fontSize: fontSize.value,
      } satisfies ReaderPreferences))
    } catch {
      // Reader preferences remain available in memory when storage is disabled.
    }
  }

  return {
    theme,
    fontSize,
    isNight,
    setTheme,
    increaseFont,
    decreaseFont,
  }
}

function readPreferences(): ReaderPreferences {
  try {
    const parsed = JSON.parse(localStorage.getItem(STORAGE_KEY) || '{}') as Partial<ReaderPreferences>
    const theme = parsed.theme === 'sage' || parsed.theme === 'night' ? parsed.theme : 'paper'
    const fontSize = Number.isFinite(parsed.fontSize)
      ? Math.min(130, Math.max(75, Number(parsed.fontSize)))
      : 100
    return { theme, fontSize }
  } catch {
    return { theme: 'paper', fontSize: 100 }
  }
}
