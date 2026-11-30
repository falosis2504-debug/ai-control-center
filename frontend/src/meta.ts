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
  VERIFYING: { label: 'Verifying', ko: '검증 중', glyph: '◔', tone: 'review', hint: 'Agent reported completion; required checks are pending' },
  REVIEW: { label: 'Needs review', ko: '검토 대기', glyph: '◎', tone: 'review' },
  DONE: { label: 'Done', ko: '완료', glyph: '✓', tone: 'ok' },
  FAILED: { label: 'Failed', ko: '실패', glyph: '✕', tone: 'bad' },
  CANCELLED: { label: 'Cancelled', ko: '취소', glyph: '–', tone: 'idle' },
}
export const TASK_ORDER = ['BACKLOG', 'READY', 'ASSIGNED', 'RUNNING', 'WAITING_APPROVAL', 'WAITING_INPUT', 'BLOCKED', 'VERIFYING', 'REVIEW', 'FAILED', 'DONE', 'CANCELLED']

// The 8 user-facing meanings, each a group of fine-grained statuses
export const PHASES: Record<string, Meta & { statuses: string[] }> = {
  WAITING: { label: 'Waiting', ko: '대기', glyph: '○', tone: 'idle', statuses: ['BACKLOG', 'READY', 'ASSIGNED'] },
  RUNNING: { label: 'Running', ko: '실행 중', glyph: '▶', tone: 'run', statuses: ['RUNNING'] },
  BLOCKED: { label: 'Blocked', ko: '차단', glyph: '■', tone: 'bad', statuses: ['BLOCKED', 'WAITING_APPROVAL', 'WAITING_INPUT'] },
  VERIFYING: { label: 'Verifying', ko: '검증 중', glyph: '◔', tone: 'review', statuses: ['VERIFYING'] },
  REVIEW: { label: 'Needs review', ko: '검토 대기', glyph: '◎', tone: 'review', statuses: ['REVIEW'] },
  DONE: { label: 'Done', ko: '완료', glyph: '✓', tone: 'ok', statuses: ['DONE'] },
  FAILED: { label: 'Failed', ko: '실패', glyph: '✕', tone: 'bad', statuses: ['FAILED'] },
  CANCELLED: { label: 'Cancelled', ko: '취소', glyph: '–', tone: 'idle', statuses: ['CANCELLED'] },
}

export const RUN_STATUS: Record<string, Meta> = {
  RUNNING: { label: 'Running', ko: '실행 중', glyph: '▶', tone: 'run' },
  COMPLETED: { label: 'Completion reported', ko: '완료 보고', glyph: '✓', tone: 'ready', hint: 'The agent reported completion; see verification for the verdict' },
  FAILED: { label: 'Failed', ko: '실패', glyph: '✕', tone: 'bad' },
  CANCELLED: { label: 'Stopped (confirmed)', ko: '중단 확인됨', glyph: '⏹', tone: 'idle' },
  ABANDONED: { label: 'Abandoned', ko: '중단(이탈)', glyph: '◌', tone: 'wait', hint: 'Session ended / lease expired / reassigned' },
  HANDED_OFF: { label: 'Handed off', ko: '인수인계', glyph: '⇄', tone: 'ready' },
  RELEASED: { label: 'Released', ko: '반납', glyph: '↩', tone: 'idle' },
}
export const CONTROL: Record<string, Meta> = {
  CONTROLLED: { label: 'Enforceable', ko: '제어 가능', glyph: '⛭', tone: 'ok', hint: 'Stop / limits are enforced on the executor (wrapper kills the process, Claude hook stops the agent)' },
  OBSERVE_ONLY: { label: 'Observe only', ko: '관측 전용', glyph: '👁', tone: 'wait', hint: 'Stop requests are recorded but cannot be enforced on this executor' },
}
export const VERIFICATION: Record<string, Meta> = {
  PASSED: { label: 'Passed', ko: '통과', glyph: '✓', tone: 'ok' },
  FAILED: { label: 'Failed', ko: '실패', glyph: '✕', tone: 'bad' },
  ERROR: { label: 'Error', ko: '오류', glyph: '!', tone: 'bad' },
  SKIPPED: { label: 'Skipped', ko: '생략', glyph: '–', tone: 'idle' },
}
export const COST_STATUS: Record<string, Meta> = {
  PROVISIONAL: { label: 'provisional', ko: '잠정(가격표)', glyph: '≈', tone: 'ready', hint: 'Computed from the price book version effective at usage time' },
  REPORTED: { label: 'reported', ko: '공급자 보고', glyph: '◉', tone: 'ok' },
  UNPRICED: { label: 'unpriced', ko: '가격 미상', glyph: '?', tone: 'wait', hint: 'No price known: not counted as 0' },
}
export function money(amount?: number | string | null, currency?: string | null): string {
  if (amount === null || amount === undefined) return 'n/a'
  const n = Number(amount)
  return (currency && currency !== 'USD' ? currency + ' ' : '$') + (n < 1 && n > 0 ? n.toFixed(4) : n.toFixed(2))
}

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
