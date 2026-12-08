// @vitest-environment jsdom
import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest'
import { AUTH_UNAUTHORIZED_EVENT, apiErrorFromResponse } from './apiError'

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
