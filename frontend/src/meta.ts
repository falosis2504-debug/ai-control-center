// Single source of truth for status presentation: label + glyph + tone (glyph and text => not color-only).
export interface Meta { label: string; ko: string; glyph: string; tone: string; hint?: string }

export const TASK_STATUS: Record<string, Meta> = {
  BACKLOG: { label: 'Backlog', ko: '미착수', glyph: '○', tone: 'idle' },
  READY: { label: 'Ready', ko: '실행 가능', glyph: '◇', tone: 'ready' },
  ASSIGNED: { label: 'Assigned', ko: '배정됨', glyph: '◆', tone: 'ready' },
  RUNNING: { label: 'Running', ko: '실행 중', glyph: '▶', tone: 'run' },
  BLOCKED: { label: 'Blocked', ko: '차단', glyph: '■', tone: 'bad' },
  WAITING_APPROVAL: { label: 'Needs approval', ko: '승인 대기', glyph: '⏸', tone: 'wait' },
  WAITING_INPUT: { label: 'Needs input', ko: '입력 대기', glyph: '?', tone: 'wait' },
  REVIEW: { label: 'Review', ko: '검토', glyph: '◎', tone: 'review' },
  DONE: { label: 'Done', ko: '완료', glyph: '✓', tone: 'ok' },
  FAILED: { label: 'Failed', ko: '실패', glyph: '✕', tone: 'bad' },
  CANCELLED: { label: 'Cancelled', ko: '취소', glyph: '–', tone: 'idle' },
}
export const TASK_ORDER = ['BACKLOG', 'READY', 'ASSIGNED', 'RUNNING', 'WAITING_APPROVAL', 'WAITING_INPUT', 'BLOCKED', 'REVIEW', 'FAILED', 'DONE', 'CANCELLED']

// Session: lifecycle (status) and liveness are shown separately; liveness problems never read as "failed".
export const LIVENESS: Record<string, Meta> = {
  OK: { label: 'Live', ko: '정상', glyph: '●', tone: 'ok' },
  STALE: { label: 'Heartbeat late', ko: '하트비트 지연', glyph: '◐', tone: 'wait', hint: 'No signal for longer than the stale threshold' },
  UNKNOWN: { label: 'State unknown', ko: '상태 확인 불가', glyph: '◌', tone: 'idle', hint: 'No signal: the agent may still be running; state cannot be confirmed' },
  PROCESS_EXITED: { label: 'Process exited', ko: '프로세스 종료', glyph: '⏹', tone: 'bad', hint: 'Observed by wrapper/collector' },
}
export const SESSION_STATUS: Record<string, Meta> = {
  ACTIVE: { label: 'Working', ko: '작업 중', glyph: '▶', tone: 'run' },
  IDLE: { label: 'Idle', ko: '대기', glyph: '‖', tone: 'idle' },
  WAITING_USER: { label: 'Waiting for user', ko: '사용자 입력 대기', glyph: '⏸', tone: 'wait' },
  ENDED: { label: 'Ended', ko: '종료', glyph: '⏹', tone: 'idle' },
}
export const APPROVAL_STATUS: Record<string, Meta> = {
  PENDING: { label: 'Pending', ko: '대기', glyph: '⏸', tone: 'wait' },
  APPROVED: { label: 'Approved', ko: '승인', glyph: '✓', tone: 'ok' },
  REJECTED: { label: 'Rejected', ko: '반려', glyph: '✕', tone: 'bad' },
  CANCELLED: { label: 'Cancelled', ko: '취소', glyph: '–', tone: 'idle' },
}
export const INTEGRATION: Record<string, Meta> = {
  NATIVE: { label: 'Native', ko: '네이티브', glyph: '◆', tone: 'ok', hint: 'Official hooks / API' },
  WRAPPER: { label: 'Wrapper', ko: '래퍼', glyph: '◇', tone: 'ready', hint: 'Launched via acc run' },
  LOG: { label: 'Log', ko: '로그', glyph: '≡', tone: 'idle' },
  MANUAL: { label: 'Manual', ko: '수동', glyph: '✎', tone: 'idle', hint: 'Self-registered; not observed' },
  UNSUPPORTED: { label: 'Unsupported', ko: '미지원', glyph: '✕', tone: 'bad' },
}
export const PROVENANCE: Record<string, Meta> = {
  OBSERVED: { label: 'observed', ko: '실측', glyph: '◉', tone: 'ok', hint: 'Collected from hooks, processes or transcripts' },
  REPORTED: { label: 'self-reported', ko: '자기보고', glyph: '◌', tone: 'idle', hint: 'Reported by the agent; not independently verified' },
  INFERRED: { label: 'inferred', ko: '추정', glyph: '△', tone: 'wait', hint: 'Derived by the control plane (e.g. heartbeat timeout)' },
}

export function ago(t?: string | number | null): string {
  if (!t) return '—'
  const s = Math.round((Date.now() - new Date(t).getTime()) / 1000)
  if (s < 0) return 'now'
  if (s < 60) return s + 's ago'
  if (s < 3600) return Math.floor(s / 60) + 'm ago'
  if (s < 86400) return Math.floor(s / 3600) + 'h ago'
  return Math.floor(s / 86400) + 'd ago'
}
export function dt(t?: string | null): string {
  if (!t) return '—'
  const d = new Date(t)
  return d.toLocaleString(undefined, { month: 'short', day: 'numeric', hour: '2-digit', minute: '2-digit', second: '2-digit' })
}
export function fmtNum(n?: number | null): string {
  if (n === null || n === undefined) return '—'
  if (n >= 1e9) return (n / 1e9).toFixed(1) + 'B'
  if (n >= 1e6) return (n / 1e6).toFixed(1) + 'M'
  if (n >= 1e3) return (n / 1e3).toFixed(1) + 'k'
  return String(n)
}
export function usd(n?: number | null): string { return n === null || n === undefined ? 'n/a' : '$' + Number(n).toFixed(2) }
export function shortId(id?: string | null) { return id ? id.slice(0, 4) + '…' + id.slice(-6) : '—' }
