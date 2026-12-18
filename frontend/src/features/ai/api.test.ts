import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest'
import { ApiError } from '../../shared/types/api'
import { registerAuthHandlers } from '../../shared/api/http'
import { askStream, readEvents } from './api'

const encoder = new TextEncoder()

/** Luồng byte giả, mỗi phần tử của chunks là một lần mạng trả về (có thể cắt giữa chừng một sự kiện). */
function streamOf(chunks: string[]): ReadableStream<Uint8Array> {
  return new ReadableStream({
    start(controller) {
      for (const chunk of chunks) controller.enqueue(encoder.encode(chunk))
      controller.close()
    },
  })
}

function sse(response: ReadableStream<Uint8Array>, status = 200): Response {
  return new Response(response, { status, headers: { 'Content-Type': 'text/event-stream' } })
}

const DONE = 'event:done\ndata:{"text":"Xong [1].","sources":[{"n":1,"kind":"TASK","title":"T","path":"/t/1","at":null}]}\n\n'

describe('readEvents', () => {
  it('should_parseEventsAcrossChunkBoundaries_when_networkSplitsThem', async () => {
    const body = streamOf(['event:token\nda', 'ta:{"t":"Xin "}\n\nevent:tok', 'en\ndata:{"t":"chào"}\n\n'])
    const events = []
    for await (const e of readEvents(body)) events.push(e)

    expect(events).toEqual([
      { name: 'token', data: '{"t":"Xin "}' },
      { name: 'token', data: '{"t":"chào"}' },
    ])
  })

  it('should_handleCrLfAndMultiByteCharactersSplitInTwoChunks_when_decoding', async () => {
    const bytes = encoder.encode('event:token\r\ndata:{"t":"chào"}\r\n\r\n')
    // Cắt đôi ngay giữa ký tự "à" (2 byte)
    const cut = bytes.indexOf(0xc3) + 1
    const body = new ReadableStream<Uint8Array>({
      start(controller) {
        controller.enqueue(bytes.slice(0, cut))
        controller.enqueue(bytes.slice(cut))
        controller.close()
      },
    })
    const events = []
    for await (const e of readEvents(body)) events.push(e)

    expect(events).toEqual([{ name: 'token', data: '{"t":"chào"}' }])
  })

  it('should_ignoreBlocksWithoutData_when_commentsOrKeepAlive', async () => {
    const events = []
    for await (const e of readEvents(streamOf([': keep-alive\n\nevent:token\ndata:{"t":"a"}\n\n']))) events.push(e)

    expect(events).toEqual([{ name: 'token', data: '{"t":"a"}' }])
  })
})

describe('askStream', () => {
  const fetchMock = vi.fn()

  beforeEach(() => {
    fetchMock.mockReset()
    vi.stubGlobal('fetch', fetchMock)
    registerAuthHandlers({
      getAccessToken: () => 'token-1',
      refreshTokens: vi.fn().mockResolvedValue(undefined),
      onSessionExpired: vi.fn(),
    })
  })

  afterEach(() => {
    registerAuthHandlers(null)
    vi.unstubAllGlobals()
  })

  it('should_pushTokensThenReturnAnswer_when_streamCompletes', async () => {
    fetchMock.mockResolvedValue(sse(streamOf(['event:token\ndata:{"t":"Xin "}\n\n', 'event:token\ndata:{"t":"chào"}\n\n', DONE])))
    const tokens: string[] = []

    const answer = await askStream('hi', [{ role: 'user', text: 'a' }], 'vi', { onToken: (t) => tokens.push(t) })

    expect(tokens).toEqual(['Xin ', 'chào'])
    expect(answer.text).toBe('Xong [1].')
    expect(answer.sources[0].n).toBe(1)
    const [url, init] = fetchMock.mock.calls[0] as [string, RequestInit]
    expect(url).toBe('/api/v1/ai/ask/stream')
    expect(new Headers(init.headers).get('Authorization')).toBe('Bearer token-1')
    expect(JSON.parse(init.body as string)).toEqual({ question: 'hi', history: [{ role: 'user', text: 'a' }], lang: 'vi' })
  })

  it('should_throwApiErrorWithCode_when_serverRejectsBeforeStreaming', async () => {
    fetchMock.mockResolvedValue(
      new Response(JSON.stringify({ code: 'AI_RATE_LIMITED', message: 'limit' }), {
        status: 429,
        headers: { 'Content-Type': 'application/json' },
      }),
    )

    await expect(askStream('hi', [], 'en', { onToken: vi.fn() })).rejects.toMatchObject({
      code: 'AI_RATE_LIMITED',
      status: 429,
    })
  })

  it('should_throwApiErrorFromErrorEvent_when_modelFailsMidStream', async () => {
    fetchMock.mockResolvedValue(
      sse(streamOf(['event:token\ndata:{"t":"Nửa "}\n\n', 'event:error\ndata:{"code":"AI_UPSTREAM_ERROR","message":"x"}\n\n'])),
    )
    const tokens: string[] = []

    const failure = askStream('hi', [], 'en', { onToken: (t) => tokens.push(t) })

    await expect(failure).rejects.toBeInstanceOf(ApiError)
    await expect(failure).rejects.toMatchObject({ code: 'AI_UPSTREAM_ERROR' })
    expect(tokens).toEqual(['Nửa '])
  })

  it('should_throwUpstreamError_when_streamEndsWithoutDone', async () => {
    fetchMock.mockResolvedValue(sse(streamOf(['event:token\ndata:{"t":"cụt"}\n\n'])))

    await expect(askStream('hi', [], 'en', { onToken: vi.fn() })).rejects.toMatchObject({ code: 'AI_UPSTREAM_ERROR' })
  })

  it('should_refreshTokenAndRetryOnce_when_accessTokenExpired', async () => {
    const refresh = vi.fn().mockResolvedValue(undefined)
    registerAuthHandlers({ getAccessToken: () => 'token-2', refreshTokens: refresh, onSessionExpired: vi.fn() })
    fetchMock
      .mockResolvedValueOnce(new Response('{}', { status: 401, headers: { 'Content-Type': 'application/json' } }))
      .mockResolvedValueOnce(sse(streamOf([DONE])))

    const answer = await askStream('hi', [], 'en', { onToken: vi.fn() })

    expect(refresh).toHaveBeenCalledTimes(1)
    expect(fetchMock).toHaveBeenCalledTimes(2)
    expect(answer.text).toBe('Xong [1].')
  })

  it('should_throwNetworkError_when_fetchFails', async () => {
    fetchMock.mockRejectedValue(new TypeError('Failed to fetch'))

    await expect(askStream('hi', [], 'en', { onToken: vi.fn() })).rejects.toMatchObject({ code: 'NETWORK_ERROR' })
  })
})
