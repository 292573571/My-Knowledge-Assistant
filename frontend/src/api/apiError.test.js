// @vitest-environment jsdom
import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest'
import { AUTH_UNAUTHORIZED_EVENT, apiErrorFromResponse, formatApiError } from './apiError'

function response(status, body = {}) {
  return {
    status,
    headers: { get: () => null },
    text: async () => JSON.stringify(body)
  }
}

describe('apiErrorFromResponse auth handling', () => {
  beforeEach(() => {
    window.localStorage.setItem('personal-ai-workbench-token', 'stale-token')
  })

  afterEach(() => {
    window.localStorage.clear()
  })

  it('401 clears the legacy token and emits the global unauthorized event', async () => {
    const listener = vi.fn()
    window.addEventListener(AUTH_UNAUTHORIZED_EVENT, listener)

    const error = await apiErrorFromResponse(response(401, { error: '登录状态已失效，请重新登录' }), 'fallback')

    expect(error.status).toBe(401)
    expect(error.message).toBe('登录状态已失效，请重新登录')
    expect(window.localStorage.getItem('personal-ai-workbench-token')).toBeNull()
    expect(listener).toHaveBeenCalledTimes(1)
    window.removeEventListener(AUTH_UNAUTHORIZED_EVENT, listener)
  })

  it('403 keeps the session and only returns the permission error', async () => {
    const listener = vi.fn()
    window.addEventListener(AUTH_UNAUTHORIZED_EVENT, listener)

    const error = await apiErrorFromResponse(response(403, { error: '无权访问该空间' }), 'fallback')

    expect(error.status).toBe(403)
    expect(error.message).toBe('无权访问该空间')
    expect(window.localStorage.getItem('personal-ai-workbench-token')).toBe('stale-token')
    expect(listener).not.toHaveBeenCalled()
    window.removeEventListener(AUTH_UNAUTHORIZED_EVENT, listener)
  })

  it('500 does not trigger the auth flow', async () => {
    const listener = vi.fn()
    window.addEventListener(AUTH_UNAUTHORIZED_EVENT, listener)

    const error = await apiErrorFromResponse(response(500, { error: '服务异常' }), 'fallback')

    expect(error.status).toBe(500)
    expect(listener).not.toHaveBeenCalled()
    window.removeEventListener(AUTH_UNAUTHORIZED_EVENT, listener)
  })
})

describe('formatApiError 对 413 的处理', () => {
  it('透出后端给的可操作提示，不再改写成固定的 32000 字文案', () => {
    const error = { status: 413, message: '这次输入超出模型可处理长度，建议拆成多条提问，或先上传为文档后再提问。' }

    expect(formatApiError(error)).toBe(error.message)
    expect(formatApiError(error)).not.toContain('32000')
  })

  it('后端只回字段校验文案时，换成面向用户的说法', () => {
    const error = { status: 413, message: 'message 不能超过 60000 个字符' }

    expect(formatApiError(error)).toBe('问题内容过长，请删减后重试，或先上传为文档再提问。')
  })
})
