// Gọi API trợ lý AI. Component chỉ gọi hàm ở đây, không gọi axios trực tiếp.
import { authorizedFetch, http } from '../../shared/api/http'
import { ApiError, type ApiErrorBody, type ApiSuccess } from '../../shared/types/api'
import type { AiAnswer, AiHistoryTurn, AiLang, RewriteMode } from './types'

/** Mô hình có thể mất vài chục giây để trả lời nên các lời gọi này chờ lâu hơn mặc định. */
const SLOW = { timeout: 90_000 }

export async function getStatus(): Promise<boolean> {
  const { data } = await http.get<ApiSuccess<{ enabled: boolean }>>('/ai/status')
  return data.data.enabled
}

export async function ask(question: string, history: AiHistoryTurn[], lang: AiLang): Promise<AiAnswer> {
  const { data } = await http.post<ApiSuccess<AiAnswer>>('/ai/ask', { question, history, lang }, SLOW)
  return data.data
}

export interface AskStreamOptions {
  /** Gọi mỗi khi mô hình sinh thêm một đoạn chữ. */
  onToken: (text: string) => void
  /** Huỷ khi người dùng rời trang hoặc hỏi lại. */
  signal?: AbortSignal
}

/**
 * Hỏi đáp dạng streaming (Server-Sent Events): chữ hiện dần qua onToken; hàm trả về câu trả lời đầy đủ kèm nguồn khi xong.
 * Lỗi xảy ra trước khi mô hình trả lời (hết lượt, không có quyền) là lỗi HTTP bình thường; lỗi giữa chừng đến qua sự kiện error.
 */
export async function askStream(
  question: string,
  history: AiHistoryTurn[],
  lang: AiLang,
  options: AskStreamOptions,
): Promise<AiAnswer> {
  let response: Response
  try {
    response = await authorizedFetch('/ai/ask/stream', {
      method: 'POST',
      headers: { 'Content-Type': 'application/json', Accept: 'text/event-stream' },
      body: JSON.stringify({ question, history, lang }),
      signal: options.signal,
    })
  } catch (error) {
    if (error instanceof ApiError) throw error
    if (error instanceof DOMException && error.name === 'AbortError') throw error
    throw new ApiError('NETWORK_ERROR', 0, error instanceof Error ? error.message : 'Network error')
  }
  if (!response.ok) {
    const body = (await response.json().catch(() => null)) as Partial<ApiErrorBody> | null
    throw new ApiError(body?.code ?? 'UNKNOWN', response.status, body?.message ?? '', body?.details ?? [])
  }
  if (!response.body) throw new ApiError('UNKNOWN', response.status, 'Empty response')

  let answer: AiAnswer | null = null
  for await (const event of readEvents(response.body)) {
    if (event.name === 'token') {
      options.onToken((JSON.parse(event.data) as { t: string }).t)
    } else if (event.name === 'done') {
      answer = JSON.parse(event.data) as AiAnswer
    } else if (event.name === 'error') {
      const body = JSON.parse(event.data) as { code?: string; message?: string }
      throw new ApiError(body.code ?? 'UNKNOWN', 502, body.message ?? '')
    }
  }
  // Luồng đóng mà không có sự kiện done: kết nối bị ngắt giữa chừng
  if (!answer) throw new ApiError('AI_UPSTREAM_ERROR', 502, 'Stream ended early')
  return answer
}

interface SseEvent {
  name: string
  data: string
}

/** Đọc luồng Server-Sent Events: mỗi sự kiện kết thúc bằng một dòng trống, gồm các dòng "event:" và "data:". */
export async function* readEvents(body: ReadableStream<Uint8Array>): AsyncGenerator<SseEvent> {
  const reader = body.getReader()
  const decoder = new TextDecoder()
  let buffer = ''
  try {
    for (;;) {
      const { done, value } = await reader.read()
      buffer += decoder.decode(value, { stream: !done })
      buffer = buffer.replace(/\r\n/g, '\n')
      let boundary = buffer.indexOf('\n\n')
      while (boundary >= 0) {
        const event = parseEvent(buffer.slice(0, boundary))
        buffer = buffer.slice(boundary + 2)
        if (event) yield event
        boundary = buffer.indexOf('\n\n')
      }
      if (done) break
    }
    const rest = parseEvent(buffer)
    if (rest) yield rest
  } finally {
    reader.releaseLock()
  }
}

function parseEvent(block: string): SseEvent | null {
  let name = 'message'
  const data: string[] = []
  for (const line of block.split('\n')) {
    if (line.startsWith('event:')) name = line.slice(6).trim()
    else if (line.startsWith('data:')) data.push(line.slice(5).replace(/^ /, ''))
  }
  return data.length > 0 ? { name, data: data.join('\n') } : null
}

export async function summarizeCommunity(communityId: number, days: number, lang: AiLang): Promise<AiAnswer> {
  const to = new Date()
  const from = new Date()
  from.setDate(to.getDate() - (days - 1))
  const day = (d: Date) =>
    `${d.getFullYear()}-${String(d.getMonth() + 1).padStart(2, '0')}-${String(d.getDate()).padStart(2, '0')}`
  const { data } = await http.post<ApiSuccess<AiAnswer>>(
    '/ai/summaries/community',
    { communityId, from: day(from), to: day(to), lang },
    SLOW,
  )
  return data.data
}

export async function summarizeChat(conversationId: number, hours: number, lang: AiLang): Promise<AiAnswer> {
  const { data } = await http.post<ApiSuccess<AiAnswer>>('/ai/summaries/chat', { conversationId, hours, lang }, SLOW)
  return data.data
}

export async function draftReport(lang: AiLang): Promise<AiAnswer> {
  const { data } = await http.post<ApiSuccess<AiAnswer>>('/ai/assist/draft-report', { lang }, SLOW)
  return data.data
}

export async function rewrite(text: string, mode: RewriteMode, lang: AiLang): Promise<AiAnswer> {
  const { data } = await http.post<ApiSuccess<AiAnswer>>('/ai/assist/rewrite', { text, mode, lang }, SLOW)
  return data.data
}

export async function plan(days: number, lang: AiLang): Promise<AiAnswer> {
  const { data } = await http.post<ApiSuccess<AiAnswer>>('/ai/plan', { days, lang }, SLOW)
  return data.data
}
