// @vitest-environment jsdom
import { mount, flushPromises } from '@vue/test-utils'
import { beforeEach, describe, expect, it, vi } from 'vitest'

const mocks = vi.hoisted(() => ({ ocrChatImage: vi.fn() }))

vi.mock('../api/learningAssistantApi', () => ({ ocrChatImage: mocks.ocrChatImage }))

import ChatInput from './ChatInput.vue'

function mountInput() {
  return mount(ChatInput, {
    props: {
      mode: 'AUTO',
      modeLabels: { AUTO: '自动' },
      currentModel: { name: '当前模型', model: 'deepseek' }
    }
  })
}

async function pasteImage(wrapper, file) {
  await wrapper.find('textarea').trigger('paste', {
    clipboardData: {
      items: [{ kind: 'file', type: 'image/png', getAsFile: () => file }]
    }
  })
  await flushPromises()
}

describe('ChatInput 截图问答', () => {
  beforeEach(() => {
    mocks.ocrChatImage.mockReset()
    global.URL.createObjectURL = vi.fn(() => 'blob:mock')
    global.URL.revokeObjectURL = vi.fn()
  })

  it('普通文本发送保持原有行为', async () => {
    const wrapper = mountInput()
    await wrapper.find('textarea').setValue('这段日志什么意思？')
    await wrapper.find('form').trigger('submit')

    expect(wrapper.emitted('send')[0][0]).toBe('这段日志什么意思？')
  })

  it('粘贴截图后识别文字并随消息发送', async () => {
    mocks.ocrChatImage.mockResolvedValue({ text: '报错内容', characters: 4, truncated: false })
    const wrapper = mountInput()

    await pasteImage(wrapper, new File(['fake'], 'shot.png', { type: 'image/png' }))

    expect(mocks.ocrChatImage).toHaveBeenCalledTimes(1)
    expect(wrapper.text()).toContain('已识别 4 字')

    await wrapper.find('form').trigger('submit')
    const sent = wrapper.emitted('send')[0][0]
    expect(sent).toContain('[图片文字]')
    expect(sent).toContain('报错内容')
  })

  it('识别失败时展示错误且不发送空消息', async () => {
    mocks.ocrChatImage.mockRejectedValue(new Error('图片中没有识别到文字'))
    const wrapper = mountInput()

    await pasteImage(wrapper, new File(['fake'], 'shot.png', { type: 'image/png' }))

    expect(wrapper.text()).toContain('图片中没有识别到文字')
    await wrapper.find('form').trigger('submit')
    expect(wrapper.emitted('send')).toBeUndefined()
  })
})
