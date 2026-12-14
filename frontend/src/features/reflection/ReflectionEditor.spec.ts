import { flushPromises, mount } from '@vue/test-utils'
import { expect, it, vi } from 'vitest'
import { draftOwner } from '@/shared/useDraft'
import ReflectionEditor from './ReflectionEditor.vue'
import { createReflection } from './reflectionApi'

vi.mock('./reflectionApi', async importOriginal => ({
  ...await importOriginal<typeof import('./reflectionApi')>(), createReflection: vi.fn(),
}))

function open(owner = 1, bookId = 7) {
  return mount(ReflectionEditor, {
    props: { bookId, bookTitle: '书' },
    global: { provide: { [draftOwner]: () => owner }, stubs: { teleport: true } },
  })
}

it('prompts on Escape, isolates drafts and clears them only on successful save', async () => {
  const first = open()
  await first.get('textarea').setValue('我的草稿')
  document.dispatchEvent(new KeyboardEvent('keydown', { key: 'Escape' }))
  await flushPromises()
  expect(first.text()).toContain('放弃未保存的札记')
  expect(first.emitted('close')).toBeUndefined()
  first.unmount()
  for (const other of [open(2), open(1, 8)]) {
    expect(other.get('textarea').element.value).toBe('')
    other.unmount()
  }
  const editing = open()
  expect(editing.get('textarea').element.value).toBe('我的草稿')
  vi.mocked(createReflection).mockRejectedValueOnce(new Error('offline'))
  document.dispatchEvent(new KeyboardEvent('keydown', { key: 'Enter', ctrlKey: true }))
  await flushPromises()
  editing.unmount()
  const restored = open()
  expect(restored.get('textarea').element.value).toBe('我的草稿')
  vi.mocked(createReflection).mockResolvedValueOnce({ id: 1 } as Awaited<ReturnType<typeof createReflection>>)
  document.dispatchEvent(new KeyboardEvent('keydown', { key: 'Enter', ctrlKey: true }))
  await flushPromises()
  expect(restored.emitted('saved')).toHaveLength(1)
  restored.unmount()
  const empty = open()
  expect(empty.get('textarea').element.value).toBe('')
  empty.unmount()
})
