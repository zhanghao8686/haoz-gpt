import { mount } from '@vue/test-utils'
import { describe, expect, it } from 'vitest'
import ChatMessageList from './ChatMessageList.vue'

describe('聊天消息列表', () => {
  it('完成消息渲染安全 Markdown、引用和失败重试入口', async () => {
    const wrapper = mount(ChatMessageList, {
      props: {
        messages: [
          {
            id: 'assistant-1',
            role: 'assistant',
            content: '# 制度说明\n\n<script>alert(1)</script>',
            status: 'failed',
            error: '模型服务暂时不可用',
            requestId: 'request-7',
            citations: [{
              documentId: 1,
              documentName: '员工手册.pdf',
              chunkId: 2,
              indexVersion: 3,
              headingPath: '休假制度',
            }],
          },
        ],
      },
    })

    expect(wrapper.get('.chat-markdown').html()).toContain('<h1>制度说明</h1>')
    expect(wrapper.get('.chat-markdown').html()).not.toContain('<script')
    expect(wrapper.text()).toContain('员工手册.pdf')
    expect(wrapper.text()).toContain('request-7')

    await wrapper.get('[data-testid="retry-message-assistant-1"]').trigger('click')
    expect(wrapper.emitted('retry')).toEqual([['assistant-1']])
  })
})
