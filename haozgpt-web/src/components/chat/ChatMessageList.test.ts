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

  it('回答后的引用链接和底部引用文件都按文件去重', async () => {
    const wrapper = mount(ChatMessageList, {
      props: {
        messages: [{
          id: 'assistant-4',
          role: 'assistant',
          content: '正式员工和实习生适用不同管理规则。',
          status: 'completed',
          citations: [{
            documentId: 1,
            documentName: '员工手册.md',
            chunkId: 11,
            chunkNumber: 1,
            contentPreview: '正式员工适用固定期限劳动合同。',
          }, {
            documentId: 1,
            documentName: '员工手册.md',
            chunkId: 12,
            chunkNumber: 2,
            contentPreview: '实习生适用实习协议。',
          }],
        }],
      },
    })

    expect(wrapper.findAll('.chat-message__citation-links button')).toHaveLength(1)
    expect(wrapper.findAll('.citation-list li')).toHaveLength(1)
    expect(wrapper.text().match(/员工手册\.md/g)).toHaveLength(1)

    await wrapper.get('.chat-message__citation-links button').trigger('click')

    expect(wrapper.emitted('selectCitation')?.[0]?.[2]).toHaveLength(2)
  })

  it('运行中显示阶段 Loading、骨架和计时，完成后显示操作栏', async () => {
    const wrapper = mount(ChatMessageList, {
      props: {
        messages: [{
          id: 'assistant-loading',
          role: 'assistant',
          content: '',
          status: 'running',
          loadingStage: '正在检索知识库',
          startedAt: Date.now() - 1200,
          citations: [{
            documentId: 1,
            documentName: '员工手册.md',
            chunkId: 11,
            chunkNumber: 1,
          }],
        }],
      },
    })

    expect(wrapper.text()).toContain('正在检索知识库')
    expect(wrapper.find('[aria-label="回答加载中"]').exists()).toBe(true)
    expect(wrapper.text()).toContain('运行中')
    expect(wrapper.find('[data-testid="copy-message-assistant-loading"]').exists())
      .toBe(false)

    await wrapper.setProps({
      messages: [{
        id: 'assistant-loading',
        role: 'assistant',
        content: '固定发薪日为次月 10 日。',
        status: 'completed',
        durationMs: 12840,
        runId: 12,
        citations: [{
          documentId: 1,
          documentName: '员工手册.md',
          chunkId: 11,
          chunkNumber: 1,
        }],
      }],
    })

    expect(wrapper.text()).toContain('已处理')
    expect(wrapper.text()).toContain('12.8 s')
    expect(wrapper.find('[data-testid="copy-message-assistant-loading"]').exists())
      .toBe(true)
    expect(wrapper.find('[data-testid="retry-message-assistant-loading"]').exists())
      .toBe(true)

    await wrapper.get('[data-testid="run-detail-message-assistant-loading"]').trigger('click')
    expect(wrapper.emitted('openRunDetail')).toEqual([['assistant-loading', 12]])
  })
})
