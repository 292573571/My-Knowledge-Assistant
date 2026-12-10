// @vitest-environment jsdom
import { mount, flushPromises } from '@vue/test-utils'
import { describe, expect, it, vi, beforeEach } from 'vitest'

const mocks = vi.hoisted(() => ({
  fetchAdminFeedback: vi.fn(),
  createEvalCaseFromFeedback: vi.fn()
}))

vi.mock('../api/chatFeedbackApi', () => ({
  fetchAdminFeedback: mocks.fetchAdminFeedback,
  createEvalCaseFromFeedback: mocks.createEvalCaseFromFeedback
}))

import FeedbackReview from './FeedbackReview.vue'

const ITEMS = [
  { id: 1, messageId: 101, rating: -1, reason: '答非所问', question: '春兴精工最近怎么样',
    answer: '这是旧回答。', sourceFiles: ['财报.pdf'], updatedAt: '2026-12-10T08:00:00Z' },
  { id: 2, messageId: 102, rating: 1, reason: '', question: '什么是 RAG',
    answer: '检索增强生成。', sourceFiles: [], updatedAt: '2026-12-10T09:00:00Z' }
]

function mountPage() {
  return mount(FeedbackReview, {
    props: { workspace: { id: 'ws-1', name: '个人空间' }, currentUser: { systemRole: 'ADMIN' } }
  })
}

describe('FeedbackReview', () => {
  beforeEach(() => {
    mocks.fetchAdminFeedback.mockReset()
    mocks.createEvalCaseFromFeedback.mockReset()
  })

  it('挂载时按当前空间拉取反馈并渲染问答', async () => {
    mocks.fetchAdminFeedback.mockResolvedValue(ITEMS)
    const wrapper = mountPage()
    await flushPromises()

    expect(mocks.fetchAdminFeedback).toHaveBeenCalledWith('ws-1', null)
    expect(wrapper.text()).toContain('春兴精工最近怎么样')
    expect(wrapper.text()).toContain('这是旧回答。')
    expect(wrapper.text()).toContain('财报.pdf')
  })

  it('筛选差评时只保留 rating=-1 的条目', async () => {
    mocks.fetchAdminFeedback.mockResolvedValue(ITEMS)
    const wrapper = mountPage()
    await flushPromises()

    const tabs = wrapper.findAll('.feedback-tabs button')
    await tabs[1].trigger('click')

    expect(wrapper.text()).toContain('春兴精工最近怎么样')
    expect(wrapper.text()).not.toContain('什么是 RAG')
  })

  it('点击沉淀为评测题调用已有反馈沉淀接口', async () => {
    mocks.fetchAdminFeedback.mockResolvedValue(ITEMS)
    mocks.createEvalCaseFromFeedback.mockResolvedValue({ id: 'fb-1' })
    const wrapper = mountPage()
    await flushPromises()

    await wrapper.find('.feedback-item-foot button').trigger('click')
    await flushPromises()

    expect(mocks.createEvalCaseFromFeedback).toHaveBeenCalledWith(1)
    expect(wrapper.text()).toContain('已沉淀为评测草稿')
  })
})
