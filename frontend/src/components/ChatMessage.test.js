// @vitest-environment jsdom
import { mount, flushPromises } from '@vue/test-utils'
import { describe, expect, it, vi } from 'vitest'

const mocks = vi.hoisted(() => ({
  submitFeedback: vi.fn(),
  createWikiPage: vi.fn(),
  requestChatDraft: vi.fn(),
  fetchWikiDraftTask: vi.fn()
}))

vi.mock('../api/chatFeedbackApi', () => ({ submitMessageFeedback: mocks.submitFeedback }))
vi.mock('../api/wikiPageApi', () => ({
  createWikiPage: mocks.createWikiPage,
  requestChatDraft: mocks.requestChatDraft,
  fetchWikiDraftTask: mocks.fetchWikiDraftTask
}))

import ChatMessage from './ChatMessage.vue'

const ASSISTANT_MESSAGE = {
  id: 457,
  role: 'assistant',
  content: '这是一个有帮助的回答。',
  sources: [{ file: 'guide.md' }],
  createdAt: '2026-11-13T10:00:00Z'
}

function mountMessage(overrides = {}, props = {}) {
  return mount(ChatMessage, {
    props: {
      message: { ...ASSISTANT_MESSAGE, ...overrides },
      streaming: false,
      workspaceId: 'ws-1',
      conversationId: 'session-1',
      ...props
    }
  })
}

describe('ChatMessage 反馈', () => {
  it('对已落库的助手消息渲染 👍/👎', () => {
    const wrapper = mountMessage()
    expect(wrapper.find('.message-feedback').exists()).toBe(true)
    expect(wrapper.findAll('.feedback-button')).toHaveLength(2)
  })

  it('点 👍 调用反馈接口并显示完成', async () => {
    mocks.submitFeedback.mockResolvedValue({ id: 1, rating: 1 })
    const wrapper = mountMessage()
    await wrapper.findAll('.feedback-button')[0].trigger('click')
    await flushPromises()

    expect(mocks.submitFeedback).toHaveBeenCalledWith(457, 'session-1', 1, '')
    expect(wrapper.find('.feedback-done').exists()).toBe(true)
  })

  it('点 👎 展开理由输入框，提交时携带理由', async () => {
    mocks.submitFeedback.mockResolvedValue({ id: 1, rating: -1 })
    const wrapper = mountMessage()
    await wrapper.findAll('.feedback-button')[1].trigger('click')

    const textarea = wrapper.find('.feedback-reason textarea')
    expect(textarea.exists()).toBe(true)
    textarea.setValue('答非所问')
    await wrapper.find('.feedback-reason button').trigger('click')
    await flushPromises()

    expect(mocks.submitFeedback).toHaveBeenCalledWith(457, 'session-1', -1, '答非所问')
    expect(wrapper.find('.feedback-done').exists()).toBe(true)
  })

  it('流式中的消息不渲染反馈', () => {
    const wrapper = mountMessage({}, { streaming: true })
    expect(wrapper.find('.message-feedback').exists()).toBe(false)
  })

  it('没有 dbMessageId（历史消息缺 id / 缺会话）不渲染反馈', () => {
    const wrapper = mountMessage({ id: null }, { conversationId: '' })
    expect(wrapper.find('.message-feedback').exists()).toBe(false)
  })

  it('实时消息可从 learning.dbMessageId 拿到反馈目标', async () => {
    mocks.submitFeedback.mockResolvedValue({ id: 1, rating: 1 })
    const wrapper = mountMessage({ id: null, learning: { dbMessageId: 889 } })
    await wrapper.findAll('.feedback-button')[0].trigger('click')
    await flushPromises()

    expect(mocks.submitFeedback).toHaveBeenCalledWith(889, 'session-1', 1, '')
  })

  it('实时消息的 id 是 UUID 时，反馈必须用 learning.dbMessageId 而不是 UUID', async () => {
    mocks.submitFeedback.mockResolvedValue({ id: 1, rating: 1 })
    const uuid = '51a6f5a9-a574-49a9-90c9-e2086545a7a2'
    const wrapper = mountMessage({ id: uuid, learning: { dbMessageId: 962 } })
    await wrapper.findAll('.feedback-button')[0].trigger('click')
    await flushPromises()

    expect(mocks.submitFeedback).toHaveBeenCalledWith(962, 'session-1', 1, '')
    expect(mocks.submitFeedback).not.toHaveBeenCalledWith(uuid, 'session-1', 1, '')
  })

  it('只有 UUID 且没有 dbMessageId 时不渲染反馈（避免后端 400）', () => {
    const wrapper = mountMessage({ id: '51a6f5a9-a574-49a9-90c9-e2086545a7a2' })
    expect(wrapper.find('.message-feedback').exists()).toBe(false)
  })
})

describe('ChatMessage AI 整理为知识页', () => {
  it('提交问答生成任务，成功后 emit wiki-draft-ready 带 CHAT 溯源', async () => {
    mocks.requestChatDraft.mockResolvedValue({ taskId: 'task-1' })
    mocks.fetchWikiDraftTask.mockResolvedValue({ status: 'SUCCEEDED', title: '结构化笔记', contentMd: '## 摘要\n内容' })
    const wrapper = mountMessage({}, { question: '什么是 pgvector？' })

    const buttons = wrapper.findAll('.message-action')
    const aiButton = buttons.find(b => b.text().includes('AI 整理'))
    await aiButton.trigger('click')
    await flushPromises()

    expect(mocks.requestChatDraft).toHaveBeenCalledWith('ws-1', '什么是 pgvector？', '这是一个有帮助的回答。', ['guide.md'])
    const drafts = wrapper.emitted('wiki-draft-ready')
    expect(drafts).toHaveLength(1)
    expect(drafts[0][0]).toMatchObject({ title: '结构化笔记', sourceType: 'CHAT', sourceRef: '457' })
  })

  it('流式中的消息不渲染 AI 整理按钮', () => {
    const wrapper = mountMessage({}, { streaming: true })
    expect(wrapper.findAll('.message-action').some(b => b.text().includes('AI 整理'))).toBe(false)
  })
})
