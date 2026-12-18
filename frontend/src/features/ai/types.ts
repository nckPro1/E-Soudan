/** Một nguồn mà câu trả lời trích dẫn. path là đường dẫn trong ứng dụng để mở đúng báo cáo/task/chat gốc. */
export interface AiSource {
  n: number
  kind: string
  title: string
  path: string | null
  at: string | null
}

/** Tóm tắt cuộc trò chuyện ở dạng có cấu trúc (structured output) để hiển thị từng mục. */
export interface ChatSummary {
  overview: string
  topics: string[]
  decisions: string[]
  actionItems: { task: string; owner: string }[]
  openQuestions: string[]
}

export interface AiAnswer {
  text: string
  sources: AiSource[]
  /** Chỉ có ở tính năng trả dữ liệu có cấu trúc (tóm tắt chat); còn lại không có. */
  structured?: ChatSummary
}

export interface AiHistoryTurn {
  role: 'user' | 'assistant'
  text: string
}

export type RewriteMode = 'POLISH' | 'FORMAL' | 'SHORTEN' | 'TRANSLATE_VI' | 'TRANSLATE_JA' | 'TRANSLATE_EN'
export const REWRITE_MODES: RewriteMode[] = ['POLISH', 'FORMAL', 'SHORTEN', 'TRANSLATE_VI', 'TRANSLATE_JA', 'TRANSLATE_EN']

export type AiLang = 'vi' | 'ja' | 'en'
