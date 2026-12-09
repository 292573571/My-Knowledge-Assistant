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

describe('ChatInput 统一「+」菜单', () => {
  beforeEach(() => {
    mocks.ocrChatImage.mockReset()
    global.URL.createObjectURL = vi.fn(() => 'blob:mock')
    global.URL.revokeObjectURL = vi.fn()
  })

  it('点「+」打开主菜单，含截图提问 / 模式 / 模型 / 联网搜索四项', async () => {
    const wrapper = mountInput()
    expect(wrapper.find('.chat-plus-popover').exists()).toBe(false)

    await wrapper.find('.chat-plus-trigger').trigger('click')

    expect(wrapper.find('.chat-plus-popover').exists()).toBe(true)
    const labels = wrapper.findAll('.chat-plus-item-label').map(node => node.text())
    expect(labels).toContain('截图提问')
    expect(labels).toContain('模式')
    expect(labels).toContain('模型')
    expect(labels).toContain('联网搜索')
  })

  it('联网搜索项默认关闭，点击后回传开启状态', async () => {
    const wrapper = mountInput()
    await wrapper.find('.chat-plus-trigger').trigger('click')
    const item = wrapper.findAll('.chat-plus-item').find(node => node.text().includes('联网搜索'))

    expect(item.text()).toContain('已关闭')
    await item.trigger('click')

    expect(wrapper.emitted('update:webSearch')[0][0]).toBe(true)
  })

  it('联网搜索开启时在输入区给出状态提示', () => {
    const wrapper = mount(ChatInput, {
      props: {
        mode: 'AUTO',
        modeLabels: { AUTO: '自动' },
        currentModel: { name: '当前模型', model: 'deepseek' },
        webSearch: true
      }
    })

    expect(wrapper.text()).toContain('联网搜索已开启')
  })

  it('截图提问项触发文件选择并关闭菜单', async () => {
    const wrapper = mountInput()
    const fileInput = wrapper.find('input[type="file"]')
    const clickSpy = vi.spyOn(fileInput.element, 'click')

    await wrapper.find('.chat-plus-trigger').trigger('click')
    const screenshotItem = wrapper.findAll('.chat-plus-item').find(node => node.text().includes('截图提问'))
    await screenshotItem.trigger('click')

    expect(clickSpy).toHaveBeenCalledTimes(1)
    expect(wrapper.find('.chat-plus-popover').exists()).toBe(false)
  })

  it('模式子面板可选择并发 update:mode，选后关闭菜单', async () => {
    const wrapper = mountInput()
    await wrapper.find('.chat-plus-trigger').trigger('click')
    const modeItem = wrapper.findAll('.chat-plus-item').find(node => node.text().includes('模式'))
    await modeItem.trigger('click')

    expect(wrapper.find('.chat-plus-subheader').text()).toContain('模式')
    const options = wrapper.findAll('.chat-plus-item')
    const autoOption = options.find(node => node.text().includes('自动'))
    await autoOption.trigger('click')

    expect(wrapper.emitted('update:mode')[0][0]).toBe('AUTO')
    expect(wrapper.find('.chat-plus-popover').exists()).toBe(false)
  })

  it('模型子面板可选择并发 update:modelId', async () => {
    const wrapper = mount(ChatInput, {
      props: {
        mode: 'AUTO',
        modeLabels: { AUTO: '自动' },
        modelId: null,
        currentModel: { name: '当前模型', model: 'deepseek' },
        modelOptions: [{ id: 9, name: '备用模型', model: 'fallback-model' }]
      }
    })
    await wrapper.find('.chat-plus-trigger').trigger('click')
    const modelItem = wrapper.findAll('.chat-plus-item').find(node => node.text().includes('模型'))
    await modelItem.trigger('click')

    expect(wrapper.find('.chat-plus-subheader').text()).toContain('模型')
    const fallback = wrapper.findAll('.chat-plus-item').find(node => node.text().includes('备用模型'))
    await fallback.trigger('click')

    expect(wrapper.emitted('update:modelId')[0][0]).toBe(9)
    expect(wrapper.find('.chat-plus-popover').exists()).toBe(false)
  })

  it('子面板返回按钮回到主菜单', async () => {
    const wrapper = mountInput()
    await wrapper.find('.chat-plus-trigger').trigger('click')
    const modeItem = wrapper.findAll('.chat-plus-item').find(node => node.text().includes('模式'))
    await modeItem.trigger('click')
    expect(wrapper.find('.chat-plus-subheader').exists()).toBe(true)

    await wrapper.find('.chat-plus-back').trigger('click')
    expect(wrapper.find('.chat-plus-subheader').exists()).toBe(false)
    const labels = wrapper.findAll('.chat-plus-item-label').map(node => node.text())
    expect(labels).toContain('截图提问')
  })
})
