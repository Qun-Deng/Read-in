import { flushPromises, mount } from '@vue/test-utils'
import { QueryClient, VueQueryPlugin } from '@tanstack/vue-query'
import { beforeEach, describe, expect, it, vi } from 'vitest'

import { listBooks } from '@/features/book/book-api'
import { ApiError } from '@/shared/api/api-error'
import { ignoreEcho, listEchoes, saveEcho, type CrossBookEcho } from './echoApi'
import EchoPage from './EchoPage.vue'

vi.mock('@/features/book/book-api', () => ({ listBooks: vi.fn() }))
vi.mock('./echoApi', async (importOriginal) => ({
  ...await importOriginal<typeof import('./echoApi')>(),
  listEchoes: vi.fn(),
  saveEcho: vi.fn(),
  ignoreEcho: vi.fn(),
}))

const echo: CrossBookEcho = {
  id: 11,
  status: 'PENDING',
  candidateType: 'CHUNK',
  relationType: 'COMPLEMENT',
  explanation: '两端都在讨论反馈如何推动系统学习。',
  source: {
    noteId: 21,
    chunkId: null,
    bookId: 7,
    bookTitle: 'The Reading Life',
    cfiRange: 'epubcfi(/6/4)',
    chapterTitle: '第三章',
    spineIndex: null,
    quoteText: '反馈让系统获得适应能力。',
    content: '这与组织学习有关。',
  },
  candidate: {
    noteId: null,
    chunkId: 34,
    bookId: 9,
    bookTitle: 'Organizations',
    cfiRange: null,
    chapterTitle: 'Learning',
    spineIndex: 4,
    quoteText: '组织通过持续反馈完成学习。',
    content: '组织通过持续反馈完成学习，并在下一次行动中修正路径。',
  },
  createdAt: '2026-12-06T08:00:00Z',
  savedAt: null,
  ignoredUntil: null,
}

function mountPage() {
  const queryClient = new QueryClient({
    defaultOptions: { queries: { retry: false } },
  })
  return mount(EchoPage, {
    global: {
      plugins: [[VueQueryPlugin, { queryClient }]],
      stubs: {
        AppSidebar: true, MobileNav: true,
        RouterLink: { props: ['to'], template: '<a><slot /></a>' },
      },
    },
  })
}

describe('EchoPage', () => {
  beforeEach(() => {
    vi.resetAllMocks()
    vi.mocked(listEchoes).mockResolvedValue([echo])
    vi.mocked(saveEcho).mockResolvedValue({ ...echo, status: 'SAVED' })
    vi.mocked(ignoreEcho).mockResolvedValue({
      ...echo,
      status: 'IGNORED',
      ignoredUntil: '2027-01-05T08:00:00Z',
    })
    vi.mocked(listBooks).mockResolvedValue({
      records: [{
        id: 7,
        title: 'The Reading Life',
        author: null,
        fileName: 'reading.epub',
        fileSize: 1000,
        status: 'READING',
        createdAt: '2026-12-06T08:00:00Z',
      }],
      page: 1,
      size: 100,
      total: 1,
      pages: 1,
    })
  })

  it('renders both evidence sides and the saved association entry point', async () => {
    const wrapper = mountPage()
    await flushPromises()

    expect(wrapper.get('h1').text()).toBe('跨书回声')
    expect(wrapper.text()).toContain('The Reading Life')
    expect(wrapper.text()).toContain('Organizations')
    expect(wrapper.text()).toContain(echo.explanation)
    expect(wrapper.text()).toContain('另一本书中的原文')
    expect(wrapper.text()).toContain('保存关联')
    expect(wrapper.text()).toContain('忽略 30 天')
    expect(wrapper.findAll('a').map((link) => link.text())).toEqual(
      expect.arrayContaining(['打开原文', '打开关联位置']),
    )
  })

  it('saves an echo and shows a confirmation', async () => {
    const wrapper = mountPage()
    await flushPromises()

    const saveButton = wrapper.findAll('button').find((button) => button.text().includes('保存关联'))
    await saveButton!.trigger('click')
    await flushPromises()

    expect(saveEcho).toHaveBeenCalledWith(11)
    expect(wrapper.text()).toContain('已保存为跨书关联')
  })

  it('ignores an echo with its cooldown result', async () => {
    const wrapper = mountPage()
    await flushPromises()

    const ignoreButton = wrapper.findAll('button').find((button) => button.text().includes('忽略 30 天'))
    await ignoreButton!.trigger('click')
    await flushPromises()

    expect(ignoreEcho).toHaveBeenCalledWith(11)
    expect(wrapper.text()).toContain('已忽略')
    expect(wrapper.text()).toContain('冷却至')
  })

  it('loads saved associations from the second review tab', async () => {
    const wrapper = mountPage()
    await flushPromises()

    const savedTab = wrapper.findAll('[role="tab"]').find((tab) => tab.text() === '已保存')
    await savedTab!.trigger('click')
    await flushPromises()

    expect(vi.mocked(listEchoes).mock.calls.at(-1)?.[0]).toMatchObject({
      status: 'SAVED',
    })
  })

  it('submits only one review action while a request is in flight', async () => {
    let resolveSave!: (value: CrossBookEcho) => void
    vi.mocked(saveEcho).mockImplementation(() => new Promise((resolve) => {
      resolveSave = resolve
    }))
    const wrapper = mountPage()
    await flushPromises()

    const saveButton = wrapper.findAll('button').find((button) => (
      button.text().includes('保存关联')
    ))!
    await saveButton.trigger('click')
    await saveButton.trigger('click')

    expect(saveEcho).toHaveBeenCalledTimes(1)
    resolveSave({ ...echo, status: 'SAVED' })
    await flushPromises()
  })

  it('shows the server message when saving fails', async () => {
    vi.mocked(saveEcho).mockRejectedValue(new ApiError('保存服务暂时不可用', 503, 503))
    const wrapper = mountPage()
    await flushPromises()

    const saveButton = wrapper.findAll('button').find((button) => (
      button.text().includes('保存关联')
    ))!
    await saveButton.trigger('click')
    await flushPromises()

    expect(wrapper.get('[role="status"]').text()).toContain('保存服务暂时不可用')
  })
})
