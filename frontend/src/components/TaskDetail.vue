<script setup lang="ts">
import { codeLabel } from '../meta'
import { ref, onMounted, computed } from 'vue'
import { api } from '../api'
import { onLive } from '../live'
import { ui, openPanel, toast } from '../ui'
import { ago, dt, TASK_STATUS } from '../meta'
import Status from './Status.vue'
import Progress from './Progress.vue'
import Who from './Who.vue'
import Empty from './Empty.vue'
import TaskEvidence from './TaskEvidence.vue'

const props = defineProps<{ id: string }>()
const t = ref<any>(null); const err = ref(''); const busy = ref(false)
const showEvents = ref(false)
async function load() { try { t.value = await api.get('/tasks/' + props.id); err.value = '' } catch (e: any) { err.value = e.message } }
onMounted(load)
onLive(load, m => m.taskId === props.id || m.eventType.startsWith('approval') || m.eventType.startsWith('session'))

const isOp = computed(() => ui.me?.role === 'OPERATOR')
const remaining = computed(() => (t.value?.checklist ?? []).filter((c: any) => !c.done))
const allowedNext = computed(() => {
  const m: Record<string, string[]> = { BACKLOG: ['READY', 'CANCELLED'], READY: ['BACKLOG', 'CANCELLED'], ASSIGNED: ['READY', 'CANCELLED'], RUNNING: ['BLOCKED', 'FAILED'],
    BLOCKED: ['READY', 'CANCELLED'], WAITING_APPROVAL: [], WAITING_INPUT: ['RUNNING', 'BLOCKED'], VERIFYING: [], REVIEW: [], FAILED: ['CANCELLED'], DONE: ['READY'], CANCELLED: [] }
  return m[t.value?.status] ?? []
})
async function act(fn: () => Promise<any>, ok: string) {
  busy.value = true
  try { await fn(); toast(ok); await load() } catch (e: any) { toast(e.code + ': ' + e.message, 'bad') } finally { busy.value = false }
}
const transition = (s: string) => act(() => api.post(`/tasks/${props.id}/transition`, { status: s, reason: '운영자 조작' }), '상태 변경 → ' + s)
const toggle = (c: any) => act(() => api.patch('/checklist/' + c.id, { done: !c.done, evidence: c.done ? null : '운영자 확인' }), '체크리스트를 갱신했습니다.')
const unassign = () => act(() => api.post(`/tasks/${props.id}/reassign`, { assigneeType: 'NONE', reason: '운영자가 배정을 해제했습니다.' }), '미배정')
const takeMine = () => act(() => api.post(`/tasks/${props.id}/reassign`, { assigneeType: 'HUMAN', assigneeId: ui.me?.id, reason: '운영자가 맡았습니다.' }), '나에게 배정했습니다.')
const newItem = ref('')
const addItem = () => newItem.value.trim() && act(async () => { await api.post(`/tasks/${props.id}/checklist`, { items: [newItem.value.trim()] }); newItem.value = '' }, 'Item added')
</script>

<template>
  <div v-if="err" class="banner bad">{{ err }}</div>
  <Empty v-else-if="!t" loading :rows="8" />
  <div v-else>
    <div class="row wrap" style="gap:6px"><span class="mono dim">{{ t.key }}</span><Status :value="t.status" /><span class="prio" :class="t.priority">{{ t.priority }}</span><Status kind="phase" :value="t.phase" ko />
      <span class="tag">{{ codeLabel(t.type) }}</span><router-link :to="'/projects/' + t.projectKey" class="dim">{{ t.projectName }}</router-link></div>
    <h3>{{ t.title }}</h3>
    <div v-if="t.orphaned" class="banner warn">⚠ 실행 권한이 만료되었거나 세션이 종료되었습니다. 담당자를 재배정할 수 있습니다.</div>
    <div v-if="t.blocker && ['BLOCKED','FAILED','WAITING_INPUT','WAITING_APPROVAL'].includes(t.status)" class="banner" :class="t.status === 'FAILED' || t.status === 'BLOCKED' ? 'bad' : 'warn'">
      <b>{{ TASK_STATUS[t.status].ko }}:</b> {{ t.blocker }}</div>
    <div v-if="t.pendingApprovals" class="banner warn">⏸ {{ t.pendingApprovals }} 건의 승인 요청이 대기 중입니다.</div>

    <dl class="kv">
      <dt>담당자</dt><dd><Who :type="t.assigneeType" :name="t.assigneeName" :provider="t.assigneeProvider" /></dd>
      <dt>진행률</dt><dd><Progress :p="t.progress" /><span v-if="t.reportedProgress != null && t.progress.source === 'CHECKLIST'" class="dim"> · 에이전트 보고 {{ t.reportedProgress }}% (자기보고)</span></dd>
      <dt>실행 권한</dt><dd><template v-if="t.leaseActive">보유 · 만료 {{ dt(t.leaseExpiresAt) }}</template><span v-else class="dim">없음</span></dd>
      <dt>다음 조치</dt><dd>{{ t.nextAction ?? '—' }}</dd>
      <dt>수정 일시</dt><dd>{{ ago(t.updatedAt) }} <span class="dim">v{{ t.version }}</span></dd>
      <dt>시작 / 완료</dt><dd>{{ dt(t.startedAt) }} → {{ dt(t.completedAt) }}</dd>
    </dl>

    <div v-if="isOp" class="row wrap" style="margin-top:10px">
      <button v-for="s in allowedNext" :key="s" class="btn sm" :disabled="busy" @click="transition(s)">→ {{ TASK_STATUS[s].ko }}</button>
      <template v-if="!['DONE', 'CANCELLED'].includes(t.status)">
        <button v-if="t.assigneeType !== 'NONE'" class="btn sm" :disabled="busy" @click="unassign">배정 해제</button>
        <button v-if="t.assigneeType !== 'HUMAN'" class="btn sm" :disabled="busy" @click="takeMine">나에게 배정</button>
      </template>
    </div>

    <TaskEvidence :t="t" @changed="load" />

    <template v-if="t.description"><h4>목적</h4><div style="white-space:pre-wrap">{{ t.description }}</div></template>
    <template v-if="t.acceptanceCriteria"><h4>인수 기준</h4><div style="white-space:pre-wrap">{{ t.acceptanceCriteria }}</div></template>

    <h4>체크리스트 <span class="dim">({{ t.progress.done }}/{{ t.progress.total }}, {{ remaining.length }} 개 남음)</span></h4>
    <ul class="dp-list">
      <li v-for="c in t.checklist" :key="c.id">
        <input type="checkbox" :checked="c.done" :disabled="!isOp || busy" :aria-label="c.title" @change="toggle(c)" />
        <span :class="{ dim: c.done }" class="grow">{{ c.title }}</span>
        <span v-if="c.evidence" class="dim ellipsis" style="max-width:45%" :title="c.evidence">✓ {{ c.evidence }}</span>
      </li>
      <li v-if="!t.checklist.length" class="dim">진행률을 확인할 체크리스트가 없습니다.</li>
    </ul>
    <form v-if="isOp" class="row" style="margin-top:6px" @submit.prevent="addItem"><input v-model="newItem" class="input grow" placeholder="체크리스트 항목 추가" aria-label="새 체크리스트 항목" /><button class="btn sm">추가</button></form>

    <h4>의존 관계</h4>
    <ul class="dp-list">
      <li v-for="d in t.dependencies" :key="d.id"><span class="dim">선행 작업</span><a href="#" class="mono" @click.prevent="openPanel({ type: 'task', id: d.id })">{{ d.key }}</a><span class="grow ellipsis">{{ d.title }}</span><Status :value="d.status" /></li>
      <li v-for="d in t.dependents" :key="d.id"><span class="dim">후속 작업</span><a href="#" class="mono" @click.prevent="openPanel({ type: 'task', id: d.id })">{{ d.key }}</a><span class="grow ellipsis">{{ d.title }}</span><Status :value="d.status" /></li>
      <li v-if="!t.dependencies.length && !t.dependents.length" class="dim">없음</li>
    </ul>

    <h4>연결된 세션</h4>
    <ul class="dp-list">
      <li v-for="s in t.sessions" :key="s.id"><a href="#" class="mono" @click.prevent="openPanel({ type: 'session', id: s.id })">{{ s.agentName }}</a>
        <span class="dim">{{ s.providerId }}</span><span class="grow" /><Status kind="session" :value="s.status" /><span v-if="s.unlinkedAt" class="dim">이전</span></li>
      <li v-if="!t.sessions.length" class="dim">작업을 수행한 세션이 없습니다.</li>
    </ul>

    <template v-if="t.approvals.length"><h4>승인 요청</h4>
      <ul class="dp-list"><li v-for="a in t.approvals" :key="a.id"><Status kind="approval" :value="a.status" /><a href="#" class="grow ellipsis" @click.prevent="openPanel({ type: 'approval', id: a.id })">{{ a.title }}</a><span class="dim">{{ ago(a.createdAt) }}</span></li></ul></template>
    <template v-if="t.handoffs.length"><h4>인수인계</h4>
      <ul class="dp-list"><li v-for="h in t.handoffs" :key="h.id"><span class="tag">{{ codeLabel(h.status) }}</span><a href="#" class="grow" @click.prevent="openPanel({ type: 'handoff', id: h.id })">인계 자료 {{ h.id.slice(-6) }}</a><span class="dim">{{ ago(h.createdAt) }}</span></li></ul></template>
    <template v-if="t.decisions.length"><h4>의사결정</h4>
      <ul class="dp-list"><li v-for="d in t.decisions" :key="d.id"><span class="mono">ADR-{{ d.number }}</span><span class="grow ellipsis">{{ d.title }}</span><span class="tag">{{ codeLabel(d.status) }}</span></li></ul></template>
    <template v-if="t.artifacts.length"><h4>산출물</h4>
      <ul class="dp-list"><li v-for="a in t.artifacts" :key="a.id"><span class="tag">{{ codeLabel(a.kind) }}</span><span class="grow ellipsis">{{ a.name }}</span><a v-if="a.uri && /^https?:/.test(a.uri)" :href="a.uri" target="_blank" rel="noopener">열기</a></li></ul></template>
    <template v-if="t.changedFiles?.length || t.plannedFiles?.length"><h4>파일</h4>
      <div v-if="t.plannedFiles?.length" class="dim">예정 <span class="mono">{{ t.plannedFiles.join(', ') }}</span></div>
      <div v-if="t.changedFiles?.length">변경 <span class="mono">{{ t.changedFiles.join(', ') }}</span></div></template>
    <template v-if="t.testResult"><h4>테스트 결과</h4><pre class="code">{{ JSON.stringify(t.testResult, null, 2) }}</pre></template>
    <template v-if="t.skills.length"><h4>사용한 스킬</h4>
      <ul class="dp-list"><li v-for="s in t.skills" :key="s.id"><span class="mono">{{ s.skillName }}</span><span class="dim grow ellipsis">{{ s.reason }}</span><span class="tag">{{ codeLabel(s.status) }}</span></li></ul></template>

    <h4><button class="btn ghost sm" :aria-expanded="showEvents" @click="showEvents = !showEvents">{{ showEvents ? '▾' : '▸' }} 이벤트 이력 ({{ t.events.length }})</button></h4>
    <ul v-if="showEvents" class="dp-list">
      <li v-for="e in t.events" :key="e.seq" style="font-size:12px"><span class="mono dim">{{ dt(e.occurredAt) }}</span><span class="grow">{{ e.eventType }}</span><Status kind="provenance" :value="e.provenance" /></li>
    </ul>
  </div>
</template>
