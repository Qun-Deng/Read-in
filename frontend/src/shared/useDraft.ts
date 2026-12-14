import { inject, ref, watch, type InjectionKey } from 'vue'

export const draftOwner: InjectionKey<() => number | undefined> = Symbol('draftOwner')

// Only retain unsent text in this tab, and never auto-submit recovered text.
export function useDraft(scope: () => string, original: () => string = () => '') {
  const owner = inject(draftOwner, () => undefined)()
  const text = ref('')
  const retained = ref(false)
  let key = ''
  let loading = false

  function clear() {
    retained.value = false
    if (!key) return
    try { sessionStorage.removeItem(key) } catch { /* No persistent storage. */ }
  }

  watch(scope, value => {
    loading = true
    key = owner ? 'readin.draft.' + owner + '.' + value : ''
    text.value = original()
    retained.value = false
    try {
      const saved = key ? sessionStorage.getItem(key) : null
      if (saved !== null) {
        text.value = saved
        retained.value = true
      }
    } catch { /* Editing remains available in memory. */ }
    loading = false
  }, { immediate: true, flush: 'sync' })

  watch(text, value => {
    if (loading || !key) return
    if (value === original()) return clear()
    try {
      sessionStorage.setItem(key, value)
      retained.value = true
    } catch { retained.value = false }
  }, { flush: 'sync' })
  return { text, retained, clear }
}
