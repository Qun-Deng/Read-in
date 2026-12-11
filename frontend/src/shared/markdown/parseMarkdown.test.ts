import { describe, expect, it } from 'vitest'

import { parseInline, parseMarkdown } from './parseMarkdown'

describe('parseMarkdown', () => {
  it('parses CJK bold text adjacent to punctuation and spaced bold headings', () => {
    expect(parseInline('谈的是**这本书内部的主题群**。')).toEqual([
      { type: 'text', text: '谈的是' },
      { type: 'strong', children: [{ type: 'text', text: '这本书内部的主题群' }] },
      { type: 'text', text: '。' },
    ])

    expect(parseInline('**一、战争作为一种日常秩序**——「战争」')).toEqual([
      { type: 'strong', children: [{ type: 'text', text: '一、战争作为一种日常秩序' }] },
      { type: 'text', text: '——「战争」' },
    ])

    expect(parseInline('** 标题 **')).toEqual([
      { type: 'strong', children: [{ type: 'text', text: '标题' }] },
    ])
  })

  it('parses headings, lists, blockquotes, code blocks, tables and rules', () => {
    const md = [
      '## 核心主题',
      '',
      '- **第一簇**：战争与日常[N1]',
      '- *第二簇*：`孤独`与寂静',
      '',
      '1. 先看结构',
      '2. 再看张力',
      '',
      '> 这是一段引文[R1]',
      '',
      '| 维度 | 表现 |',
      '| --- | --- |',
      '| 外部 | 战争机器 |',
      '',
      '```ts',
      'const x = 1',
      '```',
      '',
      '---',
    ].join('\n')

    const blocks = parseMarkdown(md)
    expect(blocks.map((b) => b.type)).toEqual([
      'heading',
      'list',
      'list',
      'blockquote',
      'table',
      'code',
      'hr',
    ])
    expect(blocks[0]).toMatchObject({ type: 'heading', level: 2 })
    expect(blocks[1]).toMatchObject({ type: 'list', ordered: false })
    expect(blocks[2]).toMatchObject({ type: 'list', ordered: true, start: 1 })
    expect(blocks[4]).toMatchObject({ type: 'table' })
    expect(blocks[5]).toMatchObject({ type: 'code', lang: 'ts', content: 'const x = 1' })
  })

  it('parses citations inside bold text and rejects unsafe javascript links', () => {
    expect(parseInline('**孤独[N1]** 与 [危险](javascript:alert(1)) 及 [安全](https://example.com)')).toEqual([
      {
        type: 'strong',
        children: [
          { type: 'text', text: '孤独' },
          { type: 'citation', label: 'N1' },
        ],
      },
      { type: 'text', text: ' 与 [危险](javascript:alert(1)) 及 ' },
      { type: 'link', text: '安全', href: 'https://example.com' },
    ])
  })

  it('handles unclosed streaming syntax without throwing', () => {
    const blocks = parseMarkdown('正在输出**未闭合加粗\n```js\nconsole.log(1)')
    expect(blocks).toHaveLength(2)
    expect(blocks[0]).toMatchObject({ type: 'paragraph' })
    expect(blocks[1]).toMatchObject({ type: 'code', lang: 'js', content: 'console.log(1)' })
  })
})
