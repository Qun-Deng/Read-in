import { describe, expect, it } from 'vitest'
import { mount } from '@vue/test-utils'

import MarkdownContent from './MarkdownContent.vue'

describe('MarkdownContent', () => {
  it('renders formatted markdown elements without raw asterisks and emits citation clicks', async () => {
    const wrapper = mount(MarkdownContent, {
      props: {
        content: '### 主题梳理\n\n**一、战争作为日常**[N1]——「战争」与 `前线`。\n\n- 要点一[R2]\n- <script>alert(1)</script>',
        resolveCitation: (label: string) =>
          label === 'N1' ? { ariaLabel: '依据 N1：西线无战事' } : undefined,
        hideUnknownCitations: true,
      },
    })

    expect(wrapper.find('h3').text()).toBe('主题梳理')
    expect(wrapper.find('strong').text()).toContain('一、战争作为日常')
    expect(wrapper.text()).not.toContain('**')
    expect(wrapper.find('code').text()).toBe('前线')
    // Raw HTML is rendered as escaped text, never injected as a script element
    expect(wrapper.find('script').exists()).toBe(false)
    expect(wrapper.text()).toContain('<script>alert(1)</script>')
    // Unknown citation hidden when hideUnknownCitations=true
    expect(wrapper.text()).not.toContain('[R2]')

    const citeButton = wrapper.get('button[aria-label="依据 N1：西线无战事"]')
    await citeButton.trigger('click')
    expect(wrapper.emitted('citationClick')).toEqual([['N1']])
  })
})
