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
  VERIFYING: { label: 'Verifying', ko: '검증 중', glyph: '◔', tone: 'review', hint: '필수 검증을 기다리는 중입니다.' },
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
  COMPLETED: { label: 'Completion reported', ko: '완료 보고', glyph: '✓', tone: 'ready', hint: '에이전트가 완료를 보고했습니다. 검증 결과를 확인하세요.' },
  FAILED: { label: 'Failed', ko: '실패', glyph: '✕', tone: 'bad' },
  CANCELLED: { label: 'Stopped (confirmed)', ko: '중단 확인됨', glyph: '⏹', tone: 'idle' },
  ABANDONED: { label: 'Abandoned', ko: '중단(이탈)', glyph: '◌', tone: 'wait', hint: '세션 종료, 실행 권한 만료 또는 재배정' },
  HANDED_OFF: { label: 'Handed off', ko: '인수인계', glyph: '⇄', tone: 'ready' },
  RELEASED: { label: 'Released', ko: '반납', glyph: '↩', tone: 'idle' },
}
export const CONTROL: Record<string, Meta> = {
  CONTROLLED: { label: 'Enforceable', ko: '제어 가능', glyph: '⛭', tone: 'ok', hint: '실행기에서 중단과 제한을 적용합니다.' },
  OBSERVE_ONLY: { label: 'Observe only', ko: '관측 전용', glyph: '👁', tone: 'wait', hint: '실행기가 중단 요청을 강제할 수 없습니다.' },
}
export const VERIFICATION: Record<string, Meta> = {
  PASSED: { label: 'Passed', ko: '통과', glyph: '✓', tone: 'ok' },
  FAILED: { label: 'Failed', ko: '실패', glyph: '✕', tone: 'bad' },
  ERROR: { label: 'Error', ko: '오류', glyph: '!', tone: 'bad' },
  SKIPPED: { label: 'Skipped', ko: '생략', glyph: '–', tone: 'idle' },
}
export const COST_STATUS: Record<string, Meta> = {
  PROVISIONAL: { label: 'provisional', ko: '잠정(가격표)', glyph: '≈', tone: 'ready', hint: '사용 시점에 유효한 단가로 계산했습니다.' },
  REPORTED: { label: 'reported', ko: '공급자 보고', glyph: '◉', tone: 'ok' },
  UNPRICED: { label: 'unpriced', ko: '가격 미상', glyph: '?', tone: 'wait', hint: '단가가 없어 비용 미산정' },
}
export function money(amount?: number | string | null, currency?: string | null): string {
  if (amount === null || amount === undefined) return '미산정'
  const n = Number(amount)
  return (currency && currency !== 'USD' ? currency + ' ' : '$') + (n < 1 && n > 0 ? n.toFixed(4) : n.toFixed(2))
}

// Session: lifecycle (status) and liveness are shown separately; liveness problems never read as "failed".
export const LIVENESS: Record<string, Meta> = {
  OK: { label: 'Live', ko: '정상', glyph: '●', tone: 'ok' },
  STALE: { label: 'Heartbeat late', ko: '하트비트 지연', glyph: '◐', tone: 'wait', hint: '허용 시간 내 신호가 도착하지 않았습니다.' },
  UNKNOWN: { label: 'State unknown', ko: '상태 확인 불가', glyph: '◌', tone: 'idle', hint: '최근 신호가 없어 상태를 확인할 수 없습니다.' },
  PROCESS_EXITED: { label: 'Process exited', ko: '프로세스 종료', glyph: '⏹', tone: 'bad', hint: '래퍼 또는 수집기가 종료를 확인했습니다.' },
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
  PROCESS: { label: 'Local process', ko: '자동 발견', glyph: '◎', tone: 'ready', hint: '수집기가 실행 중인 로컬 CLI를 확인했습니다.' },
  NATIVE: { label: 'Native', ko: '네이티브', glyph: '◆', tone: 'ok', hint: '공식 훅 또는 API' },
  WRAPPER: { label: 'Wrapper', ko: '래퍼', glyph: '◇', tone: 'ready', hint: 'acc run으로 시작한 세션' },
  LOG: { label: 'Log', ko: '로그', glyph: '≡', tone: 'idle' },
  MANUAL: { label: 'Manual', ko: '수동', glyph: '✎', tone: 'idle', hint: '직접 등록한 상태' },
  UNSUPPORTED: { label: 'Unsupported', ko: '미지원', glyph: '✕', tone: 'bad' },
}
export const PROVENANCE: Record<string, Meta> = {
  OBSERVED: { label: 'observed', ko: '실측', glyph: '◉', tone: 'ok', hint: '훅·프로세스·실행 기록에서 수집' },
  REPORTED: { label: 'self-reported', ko: '자기보고', glyph: '◌', tone: 'idle', hint: '에이전트가 직접 보고한 값' },
  INFERRED: { label: 'inferred', ko: '추정', glyph: '△', tone: 'wait', hint: '수집된 신호로 추정한 값' },
}

export function ago(t?: string | number | null): string {
  if (!t) return '—'
  const s = Math.round((Date.now() - new Date(t).getTime()) / 1000)
  if (s < 0) return '방금'
  if (s < 60) return s + '초 전'
  if (s < 3600) return Math.floor(s / 60) + '분 전'
  if (s < 86400) return Math.floor(s / 3600) + '시간 전'
  return Math.floor(s / 86400) + '일 전'
}
export function dt(t?: string | null): string {
  if (!t) return '—'
  const d = new Date(t)
  return d.toLocaleString('ko-KR', { month: 'short', day: 'numeric', hour: '2-digit', minute: '2-digit', second: '2-digit' })
}
export function fmtNum(n?: number | null): string {
  if (n === null || n === undefined) return '—'
  if (n >= 1e9) return (n / 1e9).toFixed(1) + 'B'
  if (n >= 1e6) return (n / 1e6).toFixed(1) + 'M'
  if (n >= 1e3) return (n / 1e3).toFixed(1) + 'k'
  return String(n)
}
export function usd(n?: number | null): string { return n === null || n === undefined ? '미산정' : '$' + Number(n).toFixed(2) }
export function shortId(id?: string | null) { return id ? id.slice(0, 4) + '…' + id.slice(-6) : '—' }

// Translate protocol values at the presentation boundary. Keep extension-defined values visible.
const codeLabels: Record<string, string> = {
  PROJECT: '프로젝트', GLOBAL: '전역', TASK: '작업', AGENT: '에이전트', HUMAN: '사람', COLLECTOR: '수집기',
  VIEWER: '조회자', OPERATOR: '운영자', REVIEWER: '검토자', HIGH: '높음', MEDIUM: '보통', LOW: '낮음',
  ACTIVE: '활성', ARCHIVED: '보관', OPEN: '열림', ACCEPTED: '수락', PROPOSED: '제안', RESOLVED: '해결',
  INFO: '정보', WARN: '경고', ERROR: '오류', TEST: '테스트', BUILD: '빌드', LINT: '정적 검사',
  SECURITY_SCAN: '보안 검사', ARTIFACT: '산출물', REVIEW: '검토', NOTE: '메모', GOAL: '목표',
  REQUIREMENT: '요구사항', CONVENTION: '규약', PLAN: '계획', API_SPEC: 'API 명세', SCHEMA: '스키마',
  INTERFACE: '인터페이스', SOLUTION: '해결 방법', FEEDBACK: '피드백', REQUEST: '요청', IMPLEMENTATION: '구현',
  PROCESS_EXITED: '프로세스 종료', ADAPTER_ATTACHED: '훅·래퍼 세션으로 전환', CLOSED: '닫힘',
  session: '세션', approval: '승인 요청', context: '컨텍스트', handoff: '인수인계', event: '이벤트',
  task: '작업', agent: '에이전트', project: '프로젝트', decision: '의사결정',
  'any reviewer': '검토자 미지정', 'human (approval)': '사람의 승인', 'any agent': '에이전트 미지정',
  'verification (acc verify / CI)': '검증 실행기 (acc verify / CI)', operator: '운영자',
}
export function codeLabel(value?: string | null): string {
  if (!value) return '—'
  if (value.startsWith('reviewer: ')) return '검토자 · ' + value.slice(10)
  if (value.startsWith('owner: ')) return '책임자 · ' + value.slice(7)
  return codeLabels[value] ?? TASK_STATUS[value]?.ko ?? APPROVAL_STATUS[value]?.ko ?? value
}
