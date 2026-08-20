import { mount } from '@vue/test-utils'
import { describe, expect, it, vi } from 'vitest'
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

  it('复制完成回答时写入原始文本并反馈复制成功', async () => {
    const writeText = vi.fn(async () => undefined)
    Object.defineProperty(navigator, 'clipboard', {
      configurable: true,
      value: { writeText },
    })
    const wrapper = mount(ChatMessageList, {
      props: {
        messages: [{
          id: 'assistant-2',
          role: 'assistant',
          content: '**年假为 5 天**',
          status: 'completed',
          citations: [],
        }],
      },
    })

    await wrapper.get('[data-testid="copy-message-assistant-2"]').trigger('click')

    expect(writeText).toHaveBeenCalledWith('**年假为 5 天**')
    expect(wrapper.get('[data-testid="copy-message-assistant-2"]').attributes('title'))
      .toBe('已复制')
  })

  it('引用只展示页码、标题路径和一基分片号，不展示数据库主键或占位文案', () => {
    const wrapper = mount(ChatMessageList, {
      props: {
        messages: [{
          id: 'assistant-3',
          role: 'assistant',
          content: '回答',
          status: 'completed',
          citations: [{
            documentName: '员工手册.pdf',
            chunkId: 998,
            position: 0,
            pageNumber: 3,
            chunkNumber: 2,
            indexVersion: 7,
            contentPreview: '来源摘要',
          }],
        }],
      },
    })

    expect(wrapper.text()).toContain('第 3 页')
    expect(wrapper.text()).toContain('第 2 个分片')
    expect(wrapper.text()).not.toContain('998')
    expect(wrapper.text()).not.toContain('来源位置待补充')
  })
})
