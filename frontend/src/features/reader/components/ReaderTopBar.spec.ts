import { mount } from '@vue/test-utils'
import { expect, it } from 'vitest'

import ReaderTopBar from './ReaderTopBar.vue'

it('falls back to chapter pages or percentage until the book index is ready', async () => {
  const wrapper = mount(ReaderTopBar, {
    props: {
      bookTitle: '窗边的时间', fontPx: 18, theme: 'paper', parseStatus: null,
      canCompanion: true, percentage: 7.32,
    },
  })
  const progress = wrapper.get('[aria-label="阅读进度"]')
  expect(progress.text()).toBe('7.3%')
  const location = {
    cfi: 'epubcfi(/6/4)', percentage: 7.32, spineIndex: 2, chapterTitle: '雨声',
    chapterPage: 2, chapterTotalPages: 9,
  }
  await wrapper.setProps({ location })
  expect(progress.text()).toBe('本章 2 / 9 页 · 7.3%')
  await wrapper.setProps({ location: { ...location, page: 18, totalPages: 246 } })
  expect(progress.text()).toBe('第 18 / 246 页 · 7.3%')
  expect(progress.attributes('title')).toBe('本章 2 / 9 页')
})
