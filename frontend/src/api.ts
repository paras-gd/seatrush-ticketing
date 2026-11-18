export type User = { id: string; email: string; name: string; role: 'USER' | 'ORGANISER' | 'ADMIN' }

export type EventInfo = {
  id: string; name: string; venue: string; description: string; startsAt: string
  waitingRoom: boolean; status: string; totalSeats: number; availableSeats: number
  minPriceCents: number; maxPriceCents: number
}

export type Seat = {
  id: string; section: string; rowLabel: string; seatNumber: number; priceCents: number
  status: 'AVAILABLE' | 'HELD' | 'SOLD'
}

export type Hold = {
  id: string; eventId: string; status: string; totalCents: number; secondsLeft: number
  seats: { id: string; section: string; rowLabel: string; seatNumber: number; priceCents: number }[]
}

export type WrStatus =
  | { state: 'NOT_REQUIRED' | 'NOT_IN_QUEUE' }
  | { state: 'WAITING'; position: number | null; queueSize: number }
  | { state: 'ADMITTED'; secondsLeft: number }

export class ApiError extends Error {
  status: number
  code: string
  data: any
  constructor(status: number, code: string, message: string, data?: any) {
    super(message)
    this.status = status
    this.code = code
    this.data = data
  }
}

export const getToken = () => localStorage.getItem('token')

export async function api<T = any>(path: string, opts: { method?: string; body?: any; headers?: Record<string, string> } = {}): Promise<T> {
  const headers: Record<string, string> = { ...(opts.headers || {}) }
  const token = getToken()
  if (token) headers['Authorization'] = `Bearer ${token}`
  if (opts.body !== undefined) headers['Content-Type'] = 'application/json'
  const res = await fetch(`/api${path}`, {
    method: opts.method || (opts.body !== undefined ? 'POST' : 'GET'),
    headers,
    body: opts.body !== undefined ? JSON.stringify(opts.body) : undefined,
  })
  if (res.status === 401 && token && !path.startsWith('/auth/')) {
    // session expired or token no longer valid (e.g. server secret changed): sign out and go to login
    localStorage.removeItem('token')
    localStorage.removeItem('user')
    window.location.href = '/login'
    return new Promise<T>(() => {})
  }
  if (res.status === 204) return undefined as T
  let json: any = null
  try { json = await res.json() } catch { /* empty body */ }
  if (!res.ok) {
    throw new ApiError(res.status, json?.error || 'ERROR', json?.message || `Request failed (${res.status})`, json?.data)
  }
  return json as T
}

export const money = (cents: number) => `$${(cents / 100).toFixed(2)}`

export const uuid = () =>
  (globalThis.crypto && 'randomUUID' in globalThis.crypto)
    ? globalThis.crypto.randomUUID()
    : 'xxxxxxxx-xxxx-4xxx-yxxx-xxxxxxxxxxxx'.replace(/[xy]/g, c => {
        const r = (Math.random() * 16) | 0
        return (c === 'x' ? r : (r & 0x3) | 0x8).toString(16)
      })
