import { beforeEach, describe, expect, it } from 'vitest'

import { detectReflectionPrompt, useReflectionPrompts, useReflectionPromptSetting } from './reflectionPrompts'

const at = (spineIndex: number, chapterTitle: string, percentage: number) => ({ cfi: 'x', spineIndex, chapterTitle, percentage })

describe('detectReflectionPrompt', () => {
  it('prompts for the chapter just finished when turning into the next one', () => {
    expect(detectReflectionPrompt(at(3, '第二章', 30), at(4, '第三章', 31))).toEqual({ kind: 'chapter', spineIndex: 3, chapterTitle: '第二章' })
  })

  it('ignores the first location, jumps, backwards moves and untitled sections', () => {
    expect(detectReflectionPrompt(null, at(4, '第三章', 31))).toBeNull()
    expect(detectReflectionPrompt(at(3, '第二章', 30), at(7, '第六章', 60))).toBeNull()
    expect(detectReflectionPrompt(at(4, '第三章', 31), at(3, '第二章', 30))).toBeNull()
    expect(detectReflectionPrompt(at(1, '', 0), at(2, '第一章', 2))).toBeNull()
  })

  it('prompts for the whole book on reaching the end', () => {
    expect(detectReflectionPrompt(at(12, '尾声', 97), at(12, '尾声', 99.5))).toEqual({ kind: 'book' })
    expect(detectReflectionPrompt(at(12, '尾声', 99.5), at(12, '尾声', 100))).toBeNull()
  })
})

describe('useReflectionPrompts', () => {
  beforeEach(() => localStorage.clear())

  it('asks once per chapter, remembered across sessions', () => {
    const first = useReflectionPrompts(4)
    first.observe(at(3, '第二章', 30), at(4, '第三章', 31))
    expect(first.prompt.value).toEqual({ kind: 'chapter', spineIndex: 3, chapterTitle: '第二章' })
    first.dismiss()
    first.observe(at(3, '第二章', 30), at(4, '第三章', 31))
    expect(first.prompt.value).toBeNull()

    const again = useReflectionPrompts(4)
    again.observe(at(3, '第二章', 30), at(4, '第三章', 31))
    expect(again.prompt.value).toBeNull()
    useReflectionPrompts(5).observe(at(3, '第二章', 30), at(4, '第三章', 31))
  })

  it('stays quiet when turned off in settings', () => {
    useReflectionPromptSetting().setEnabled(false)
    const prompts = useReflectionPrompts(4)
    prompts.observe(at(3, '第二章', 30), at(4, '第三章', 31))
    expect(prompts.prompt.value).toBeNull()
    expect(useReflectionPromptSetting().enabled.value).toBe(false)
  })
})
