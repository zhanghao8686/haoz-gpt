import { mount } from '@vue/test-utils'
import { describe, expect, it } from 'vitest'
import CitationSourceDrawer from './CitationSourceDrawer.vue'

describe('引用来源抽屉', () => {
  it('展示可定位元数据和历史消息保存的完整来源正文', () => {
    const wrapper = mount(CitationSourceDrawer, {
      props: {
        open: true,
        citation: {
          documentName: '员工手册.pdf',
          headingPath: '休假制度 / 年假',
          pageNumber: 3,
          chunkNumber: 2,
          content: '**年假为 5 天**。',
        },
      },
    })

    expect(wrapper.get('[data-testid="citation-source-drawer"]').text())
      .toContain('员工手册.pdf')
    expect(wrapper.text()).toContain('休假制度 / 年假')
    expect(wrapper.text()).toContain('第 3 页')
    expect(wrapper.text()).toContain('第 2 个分片')
    expect(wrapper.get('.citation-source-drawer__content strong').text()).toBe('年假为 5 天')
  })
})
