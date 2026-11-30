// Live state: SSE invalidation hints -> debounced refresh of whatever the current view shows.
// Connection state is surfaced to the user (Live / Reconnecting / Offline) so stale data is never presented as current.
import { onBeforeUnmount, reactive } from 'vue'
import { auth } from './api'

export interface ChangeMsg { seq: number; eventType: string; projectId?: string; taskId?: string; sessionId?: string; agentId?: string }
type Listener = (batch: ChangeMsg[]) => void

export const live = reactive({
  state: 'connecting' as 'connecting' | 'live' | 'reconnecting' | 'offline',
  lastSeq: 0,
  lastMessageAt: 0,
  disconnectedAt: 0 as number,
})

const listeners = new Set<Listener>()
let es: EventSource | null = null
let pending: ChangeMsg[] = []
let timer: number | undefined
let retries = 0

export function connect() {
  if (!auth.token) return
  es?.close()
  live.state = live.lastMessageAt ? 'reconnecting' : 'connecting'
  es = new EventSource('/api/v1/stream?access_token=' + encodeURIComponent(auth.token))
  es.addEventListener('hello', () => { live.state = 'live'; live.lastMessageAt = Date.now(); retries = 0; if (live.disconnectedAt) flushAll(); live.disconnectedAt = 0 })
  es.addEventListener('ping', () => { live.lastMessageAt = Date.now() })
  es.addEventListener('change', (e) => {
    live.lastMessageAt = Date.now()
    const m = JSON.parse((e as MessageEvent).data) as ChangeMsg
    live.lastSeq = Math.max(live.lastSeq, m.seq)
    pending.push(m)
    clearTimeout(timer)
    timer = window.setTimeout(() => { const b = pending; pending = []; listeners.forEach(l => l(b)) }, 350)
  })
  es.onerror = () => {
    if (!live.disconnectedAt) live.disconnectedAt = Date.now()
    live.state = retries > 3 ? 'offline' : 'reconnecting'
    es?.close()
    retries++
    setTimeout(connect, Math.min(1000 * 2 ** retries, 15000))
  }
}

// after a reconnect we don't know what we missed -> everyone refreshes
function flushAll() { listeners.forEach(l => l([{ seq: -1, eventType: '*' }])) }

/** Register a refresh callback for the lifetime of the calling component. filter=null -> any change. */
export function onLive(cb: () => void, filter?: (m: ChangeMsg) => boolean) {
  const l: Listener = (batch) => { if (!filter || batch.some(m => m.eventType === '*' || filter(m))) cb() }
  listeners.add(l)
  onBeforeUnmount(() => listeners.delete(l))
}

// watchdog: no ping for 40s => treat as stale even if the socket claims to be open
setInterval(() => {
  if (live.state === 'live' && live.lastMessageAt && Date.now() - live.lastMessageAt > 40000) {
    live.state = 'reconnecting'; if (!live.disconnectedAt) live.disconnectedAt = live.lastMessageAt; connect()
  }
}, 5000)
