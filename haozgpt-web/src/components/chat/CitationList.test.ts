import { mount } from '@vue/test-utils'
import { describe, expect, it } from 'vitest'
import CitationList from './CitationList.vue'

describe('引用文件列表', () => {
  it('同一文件的多个分片只展示一个文件，并在点击时返回全部分片', async () => {
    const firstChunk = {
      documentId: 1,
      documentName: '员工手册.md',
      chunkId: 11,
      chunkNumber: 1,
      contentPreview: '正式员工适用固定期限劳动合同。',
    }
    const secondChunk = {
      documentId: 1,
      documentName: '员工手册.md',
      chunkId: 12,
      chunkNumber: 2,
      contentPreview: '实习生适用实习协议。',
    }
    const wrapper = mount(CitationList, {
      props: {
        citations: [firstChunk, secondChunk, {
          documentId: 2,
          documentName: '福利制度.md',
          chunkId: 21,
          chunkNumber: 1,
        }],
        groupByDocument: true,
      },
    })

    expect(wrapper.findAll('li')).toHaveLength(2)
    expect(wrapper.text().match(/员工手册\.md/g)).toHaveLength(1)
    expect(wrapper.text()).toContain('2 个分片')

    await wrapper.findAll('button')[0]?.trigger('click')

    expect(wrapper.emitted('select')?.[0]?.[0]).toEqual(firstChunk)
    expect(wrapper.emitted('select')?.[0]?.[1]).toEqual([firstChunk, secondChunk])
  })
})
