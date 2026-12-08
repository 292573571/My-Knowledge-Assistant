import { ApiError, apiErrorFromException, apiErrorFromResponse } from './apiError'
import { authHeaders } from './authApi'
import { getActiveWorkspaceId } from './workspaceApi'

async function request(path, options = {}, fallback = '学习助手请求失败。') {
  try {
    // FormData 必须由浏览器自动带 boundary，不能手动设置 Content-Type。
    const isFormData = typeof FormData !== 'undefined' && options.body instanceof FormData
    const headers = isFormData
      ? options.headers
      : (options.body === undefined ? options.headers : { 'Content-Type': 'application/json', ...options.headers })
    const response = await fetch(path, {
      ...options,
      credentials: 'include',
      headers: authHeaders(headers)
    })
    if (!response.ok) throw await apiErrorFromResponse(response, fallback)
    return response.status === 204 ? null : response.json()
  } catch (error) {
    throw apiErrorFromException(error, fallback)
  }
}

function workspaceQuery() {
  return `?workspaceId=${encodeURIComponent(getActiveWorkspaceId())}`
}

export function fetchLearningSessions(pagination = null) {
  const query = workspaceQuery()
  const suffix = pagination ? `&page=${pagination.page ?? 0}&size=${pagination.size ?? 100}` : ''
  return request(`/api/learning-assistant/sessions${query}${suffix}`, {}, '学习会话加载失败。')
}

export function createLearningSession({ mode = 'AUTO', userLevel = 'BEGINNER' } = {}) {
  return request('/api/learning-assistant/sessions', {
    method: 'POST',
    body: JSON.stringify({ workspaceId: getActiveWorkspaceId(), mode, userLevel })
  }, '创建学习会话失败。')
}

export function fetchLearningSession(sessionId) {
  return request(`/api/learning-assistant/sessions/${encodeURIComponent(sessionId)}${workspaceQuery()}`, {}, '学习会话恢复失败。')
}

export function deleteLearningSession(sessionId) {
  return request(`/api/learning-assistant/sessions/${encodeURIComponent(sessionId)}${workspaceQuery()}`, {
    method: 'DELETE'
  }, '删除学习会话失败。')
}

async function errorFromFailedStream(response) {
  const contentType = response.headers.get('Content-Type') || ''
  if (!contentType.includes('text/event-stream')) {
    return apiErrorFromResponse(response, '学习助手回答失败。')
  }
  const text = await response.text().catch(() => '')
  const payload = parseSseDataPayload(text)
  return new ApiError({
    message: payload?.message || '学习助手回答失败。',
    status: response.status,
    requestId: response.headers.get('X-Request-Id') || '',
    retryable: payload?.retryable === true
  })
}

function parseSseDataPayload(text) {
  for (const line of text.split(/\r?\n/)) {
    if (!line.startsWith('data:')) continue
    try {
      return JSON.parse(line.substring(5).trim())
    } catch {
      return null
    }
  }
  return null
}

export function streamLearningMessage(sessionId, payload, onEvent, options = {}) {
  const controller = new AbortController()
  let sawTerminalEvent = false
  let lastEventId = Number.isFinite(options.lastEventId) ? options.lastEventId : 0
  let streamId = options.streamId || null
  const query = streamId
    ? `?streamId=${encodeURIComponent(streamId)}&resumeFrom=${encodeURIComponent(String(lastEventId))}`
    : ''
  const headers = authHeaders({ 'Content-Type': 'application/json', Accept: 'text/event-stream' })
  if (lastEventId) headers['Last-Event-ID'] = String(lastEventId)
  void fetch(`/api/learning-assistant/sessions/${encodeURIComponent(sessionId)}/messages/stream${query}`, {
    method: 'POST',
    credentials: 'include',
    headers,
    body: JSON.stringify({ workspaceId: getActiveWorkspaceId(), ...payload }),
    signal: controller.signal
  }).then(async response => {
    if (!response.ok) throw await errorFromFailedStream(response)
    if (!response.body) throw apiErrorFromException(new Error('后端没有返回回答流。'), '后端没有返回回答流。')
    const reader = response.body.getReader()
    const decoder = new TextDecoder('utf-8', { fatal: true })
    let buffer = ''
    while (true) {
      const { done, value } = await reader.read()
      buffer += decoder.decode(value || new Uint8Array(), { stream: !done })
      const blocks = buffer.split(/\r?\n\r?\n/)
      buffer = blocks.pop() || ''
      for (const block of blocks) handleBlock(block)
      if (done) {
        if (buffer.trim()) handleBlock(buffer)
        if (!sawTerminalEvent) {
          // 流意外结束但未收到终态事件:可能是连接中断。标记为 synthetic,
          // 上层据此区分「连接中断(可断点续传)」与「服务端真实错误(需重建重生成)」。
          const apiError = apiErrorFromException(new Error('回答流意外结束，请重试。'), '回答流意外结束，请重试。')
          dispatch('error', { apiError, message: apiError.message, retryable: true, synthetic: true })
        }
        break
      }
    }
  }).catch(error => {
    if (error.name !== 'AbortError') {
      const apiError = apiErrorFromException(error, '请求失败，请稍后重试。')
      dispatch('error', {
        apiError,
        message: apiError.message,
        status: apiError.status,
        requestId: apiError.requestId,
        retryable: apiError.retryable,
        synthetic: true
      })
    }
  })

  function dispatch(type, data) {
    if (type === 'done' || type === 'error') sawTerminalEvent = true
    onEvent(type, data, { seq: lastEventId, streamId })
  }

  function handleBlock(block) {
    let type = 'message'
    let id = null
    const dataLines = []
    let sawContent = false
    for (const line of block.split(/\r?\n/)) {
      if (line.startsWith(':')) continue // SSE 注释(心跳保活), 忽略
      if (line.startsWith('id:')) {
        id = line.substring(3).trim()
        continue
      }
      if (line.startsWith('event:')) {
        type = line.substring(6).trim()
        sawContent = true
        continue
      }
      if (line.startsWith('data:')) {
        dataLines.push(line.substring(5).trimStart())
        sawContent = true
      }
    }
    if (!sawContent) return // 纯注释或空块, 不派发
    if (id != null && /^\d+$/.test(id)) lastEventId = Number(id)
    const raw = dataLines.join('\n')
    let parsed
    try {
      parsed = raw ? JSON.parse(raw) : {}
    } catch {
      parsed = { text: raw }
    }
    if (type === 'stream_init' && parsed.streamId) streamId = parsed.streamId
    dispatch(type, parsed)
  }
  return () => controller.abort()
}

export function submitLearningCheck(sessionId, payload) {
  return request(`/api/learning-assistant/sessions/${encodeURIComponent(sessionId)}/check`, {
    method: 'POST',
    body: JSON.stringify({ workspaceId: getActiveWorkspaceId(), ...payload })
  }, '理解检查提交失败。')
}

export function submitLearningPractice(sessionId, payload) {
  return request(`/api/learning-assistant/sessions/${encodeURIComponent(sessionId)}/practice`, {
    method: 'POST',
    body: JSON.stringify({ workspaceId: getActiveWorkspaceId(), ...payload })
  }, '实践提交失败。')
}

export function stopLearningSession(sessionId, workspaceId = getActiveWorkspaceId()) {
  return request(`/api/learning-assistant/sessions/${encodeURIComponent(sessionId)}/stop?workspaceId=${encodeURIComponent(workspaceId || '')}`, {
    method: 'POST'
  }, '停止学习请求失败。')
}

/**
 * 截图 OCR：把图片转成文本，供聊天随消息发送。
 * 后端限制 PNG/JPEG、单张 10MB、4000 万像素，识别结果最多 8000 字。
 */
export function ocrChatImage(file) {
  const body = new FormData()
  body.append('file', file)
  return request('/api/learning-assistant/attachments/ocr', {
    method: 'POST',
    body
  }, '图片识别失败，请换一张更清晰的截图。')
}
