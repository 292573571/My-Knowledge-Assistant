import { apiErrorFromException, apiErrorFromResponse } from './apiError'
import { authHeaders } from './authApi'

async function request(path, options = {}) {
  let response
  try {
    response = await fetch(path, { ...options, credentials: 'include', headers: authHeaders(options.headers) })
  } catch (error) {
    throw apiErrorFromException(error, '无法连接后端服务。')
  }
  if (!response.ok) throw await apiErrorFromResponse(response, 'wiki 页面操作失败。')
  if (response.status === 204 || response.headers.get('content-length') === '0') return null
  return response.json()
}

export function fetchWikiPages(workspaceId) {
  return request(`/api/wiki-pages?workspaceId=${encodeURIComponent(workspaceId || '')}`)
}

export function fetchWikiPage(id, workspaceId) {
  return request(`/api/wiki-pages/${encodeURIComponent(id)}?workspaceId=${encodeURIComponent(workspaceId || '')}`)
}

export function createWikiPage(workspaceId, body) {
  return request(`/api/wiki-pages?workspaceId=${encodeURIComponent(workspaceId || '')}`, {
    method: 'POST',
    headers: { 'Content-Type': 'application/json' },
    body: JSON.stringify(body)
  })
}

export function updateWikiPage(id, workspaceId, body) {
  return request(`/api/wiki-pages/${encodeURIComponent(id)}?workspaceId=${encodeURIComponent(workspaceId || '')}`, {
    method: 'PUT',
    headers: { 'Content-Type': 'application/json' },
    body: JSON.stringify(body)
  })
}

export function deleteWikiPage(id, workspaceId) {
  return request(`/api/wiki-pages/${encodeURIComponent(id)}?workspaceId=${encodeURIComponent(workspaceId || '')}`, { method: 'DELETE' })
}

// 受理「文档 → 笔记」AI 沉淀任务：立即返回 { taskId }，前端轮询 draftWikiTask。
export function requestWikiDraft(workspaceId, documentId) {
  return request(`/api/wiki-pages/draft-from-document?workspaceId=${encodeURIComponent(workspaceId || '')}`, {
    method: 'POST',
    headers: { 'Content-Type': 'application/json' },
    body: JSON.stringify({ documentId })
  }, '笔记生成任务提交失败。')
}

// 轮询笔记生成任务：RUNNING / SUCCEEDED({title,contentMd}) / FAILED({error}) / null(任务过期)
export function fetchWikiDraftTask(workspaceId, taskId) {
  return request(`/api/wiki-pages/draft/${encodeURIComponent(taskId)}?workspaceId=${encodeURIComponent(workspaceId || '')}`, {}, '笔记生成任务查询失败。')
}

// 受理「问答 → 笔记」AI 沉淀任务（LLM Wiki 好答案回填）：同样返回 { taskId }，轮询复用 fetchWikiDraftTask。
export function requestChatDraft(workspaceId, question, answer, sources) {
  return request(`/api/wiki-pages/draft-from-chat?workspaceId=${encodeURIComponent(workspaceId || '')}`, {
    method: 'POST',
    headers: { 'Content-Type': 'application/json' },
    body: JSON.stringify({ question, answer, sources })
  }, 'AI 笔记生成任务提交失败。')
}

// 受理 wiki 导入任务：立即返回 { taskId }，后台异步解析（大文件 OCR 可能耗时数分钟）。
export function importWikiPageFile(workspaceId, file) {
  const formData = new FormData()
  formData.append('file', file)
  return request(`/api/wiki-pages/import?workspaceId=${encodeURIComponent(workspaceId || '')}`, {
    method: 'POST',
    body: formData
  })
}

// 轮询导入任务：RUNNING / SUCCEEDED（含草稿）/ FAILED；任务不存在返回 404。
export function fetchWikiImportTask(workspaceId, taskId) {
  return request(`/api/wiki-pages/import/${encodeURIComponent(taskId)}?workspaceId=${encodeURIComponent(workspaceId || '')}`)
}

// 知识体检（LLM Wiki Lint）：手动触发，返回问题报告（断链/孤立页/待核实/矛盾）。
export function lintWikiPages(workspaceId) {
  return request(`/api/wiki-pages/lint?workspaceId=${encodeURIComponent(workspaceId || '')}`, {
    method: 'POST'
  }, '知识体检失败。')
}

// 批量沉淀（LLM Wiki Ingest）：把空间内已有文档一次性生成 wiki 页面，立即返回 { taskId }。
// body: { documentIds?: string[], overwrite?: boolean, limit?: number }
export function requestBatchIngest(workspaceId, body = {}) {
  return request(`/api/wiki-pages/batch-ingest?workspaceId=${encodeURIComponent(workspaceId || '')}`, {
    method: 'POST',
    headers: { 'Content-Type': 'application/json' },
    body: JSON.stringify(body)
  }, '批量沉淀任务提交失败。')
}

// 轮询批量沉淀进度：RUNNING / SUCCEEDED / FAILED，含逐篇结果（成功/跳过/失败）。
export function fetchBatchIngestTask(workspaceId, taskId) {
  return request(`/api/wiki-pages/batch-ingest/${encodeURIComponent(taskId)}?workspaceId=${encodeURIComponent(workspaceId || '')}`, {}, '批量沉淀进度查询失败。')
}

// 一键导出空间内全部 Wiki 页面为 Markdown zip。
export async function exportWikiPagesZip(workspaceId) {
  let response
  try {
    response = await fetch(`/api/wiki-pages/export?workspaceId=${encodeURIComponent(workspaceId || '')}`, {
      credentials: 'include',
      headers: authHeaders()
    })
  } catch (error) {
    throw apiErrorFromException(error, '无法连接后端服务。')
  }
  if (!response.ok) throw await apiErrorFromResponse(response, '导出失败。')
  return response.blob()
}
