// fetch 封裝：錯誤時把後端的療癒文案（detail）帶出來

import type {
  DayDetail,
  ForestDay,
  MemoryOut,
  MessageOut,
  ReportResponse,
  TodayResponse,
  UsageResponse,
} from './types'

export class ApiError extends Error {
  status: number

  constructor(status: number, message: string) {
    super(message)
    this.status = status
  }
}

export const FALLBACK_MESSAGE = '樹睡著了，等等再來 🌙'
// 連後端都碰不到：等再久也不會好，要說的是去看看程式還在不在
const UNREACHABLE_MESSAGE = '連不上樹說 🌙 看看它是不是還開著，再試一次'

// 出錯時要給使用者看的話
export function messageOf(e: unknown): string {
  return e instanceof ApiError ? e.message : FALLBACK_MESSAGE
}

async function request<T>(path: string, init?: RequestInit): Promise<T> {
  let res: Response
  try {
    res = await fetch(path, init)
  } catch {
    throw new ApiError(0, UNREACHABLE_MESSAGE)
  }
  if (!res.ok) {
    let detail = FALLBACK_MESSAGE
    try {
      const body = await res.json()
      if (typeof body.detail === 'string') detail = body.detail
    } catch {
      // 非 JSON 錯誤內容，用預設文案
    }
    throw new ApiError(res.status, detail)
  }
  return res.json()
}

export const api = {
  getToday: () => request<TodayResponse>('/api/today'),

  sendMessage: (content: string, photo?: File) => {
    const form = new FormData()
    form.append('content', content)
    if (photo) form.append('photo', photo)
    return request<MessageOut>('/api/messages', { method: 'POST', body: form })
  },

  // 改一句說錯的話（後端限今天、樹還沒收下；只動文字，照片要換得收回重傳）
  updateMessage: (id: number, content: string) =>
    request<MessageOut>(`/api/messages/${id}`, {
      method: 'PATCH',
      headers: { 'Content-Type': 'application/json' },
      body: JSON.stringify({ content }),
    }),

  deleteMessage: (id: number) =>
    request<{ ok: boolean }>(`/api/messages/${id}`, { method: 'DELETE' }),

  // 種下那一天的樹：今天的，或補種前一兩天忘了按的（後端限定窗口內）
  plantDay: (date: string) =>
    request<DayDetail>(`/api/days/${date}/plant`, { method: 'POST' }),

  getMonth: (month: string) =>
    request<ForestDay[]>(`/api/days?month=${encodeURIComponent(month)}`),

  getDay: (date: string) => request<DayDetail>(`/api/days/${date}`),

  getReport: (weekStart: string) => request<ReportResponse>(`/api/reports/${weekStart}`),

  getMemories: () => request<MemoryOut[]>('/api/memories'),

  // 讓樹放下一件事（刪了就是刪了，之後的種樹與週報都不會再看到）
  deleteMemory: (id: number) =>
    request<{ ok: boolean }>(`/api/memories/${id}`, { method: 'DELETE' }),

  // AI 估算費用，按月加總（帳單以 Claude Console 為準）
  getUsage: () => request<UsageResponse>('/api/usage'),
}
