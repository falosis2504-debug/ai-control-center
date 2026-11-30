<script setup lang="ts">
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
const transition = (s: string) => act(() => api.post(`/tasks/${props.id}/transition`, { status: s, reason: 'by operator' }), 'Status → ' + s)
const toggle = (c: any) => act(() => api.patch('/checklist/' + c.id, { done: !c.done, evidence: c.done ? null : 'checked by operator' }), 'Checklist updated')
const unassign = () => act(() => api.post(`/tasks/${props.id}/reassign`, { assigneeType: 'NONE', reason: 'released by operator' }), 'Unassigned')
const takeMine = () => act(() => api.post(`/tasks/${props.id}/reassign`, { assigneeType: 'HUMAN', assigneeId: ui.me?.id, reason: 'operator took over' }), 'Assigned to you')
const newItem = ref('')
const addItem = () => newItem.value.trim() && act(async () => { await api.post(`/tasks/${props.id}/checklist`, { items: [newItem.value.trim()] }); newItem.value = '' }, 'Item added')
</script>

<template>
  <div v-if="err" class="banner bad">{{ err }}</div>
  <Empty v-else-if="!t" loading :rows="8" />
  <div v-else>
    <div class="row wrap" style="gap:6px"><span class="mono dim">{{ t.key }}</span><Status :value="t.status" /><span class="prio" :class="t.priority">{{ t.priority }}</span><Status kind="phase" :value="t.phase" ko />
      <span class="tag">{{ t.type }}</span><router-link :to="'/projects/' + t.projectKey" class="dim">{{ t.projectName }}</router-link></div>
    <h3>{{ t.title }}</h3>
    <div v-if="t.orphaned" class="banner warn">⚠ Orphaned: assignee's lease expired or its session ended. Reassign, or another agent may claim it.</div>
    <div v-if="t.blocker && ['BLOCKED','FAILED','WAITING_INPUT','WAITING_APPROVAL'].includes(t.status)" class="banner" :class="t.status === 'FAILED' || t.status === 'BLOCKED' ? 'bad' : 'warn'">
      <b>{{ TASK_STATUS[t.status].ko }}:</b> {{ t.blocker }}</div>
    <div v-if="t.pendingApprovals" class="banner warn">⏸ {{ t.pendingApprovals }} approval request(s) waiting for a human — see below.</div>

    <dl class="kv">
      <dt>Assignee</dt><dd><Who :type="t.assigneeType" :name="t.assigneeName" :provider="t.assigneeProvider" /></dd>
      <dt>Progress</dt><dd><Progress :p="t.progress" /><span v-if="t.reportedProgress != null && t.progress.source === 'CHECKLIST'" class="dim"> · agent says {{ t.reportedProgress }}% (self-reported)</span></dd>
      <dt>Lease</dt><dd><template v-if="t.leaseActive">held · expires {{ dt(t.leaseExpiresAt) }}</template><span v-else class="dim">none</span></dd>
      <dt>Next action</dt><dd>{{ t.nextAction ?? '—' }}</dd>
      <dt>Updated</dt><dd>{{ ago(t.updatedAt) }} <span class="dim">v{{ t.version }}</span></dd>
      <dt>Started / done</dt><dd>{{ dt(t.startedAt) }} → {{ dt(t.completedAt) }}</dd>
    </dl>

    <div v-if="isOp" class="row wrap" style="margin-top:10px">
      <button v-for="s in allowedNext" :key="s" class="btn sm" :disabled="busy" @click="transition(s)">→ {{ TASK_STATUS[s].label }}</button>
      <template v-if="!['DONE', 'CANCELLED'].includes(t.status)">
        <button v-if="t.assigneeType !== 'NONE'" class="btn sm" :disabled="busy" @click="unassign">Unassign</button>
        <button v-if="t.assigneeType !== 'HUMAN'" class="btn sm" :disabled="busy" @click="takeMine">Assign to me</button>
      </template>
    </div>

    <TaskEvidence :t="t" @changed="load" />

    <template v-if="t.description"><h4>Purpose</h4><div style="white-space:pre-wrap">{{ t.description }}</div></template>
    <template v-if="t.acceptanceCriteria"><h4>Acceptance criteria</h4><div style="white-space:pre-wrap">{{ t.acceptanceCriteria }}</div></template>

    <h4>Checklist <span class="dim">({{ t.progress.done }}/{{ t.progress.total }}, {{ remaining.length }} remaining)</span></h4>
    <ul class="dp-list">
      <li v-for="c in t.checklist" :key="c.id">
        <input type="checkbox" :checked="c.done" :disabled="!isOp || busy" :aria-label="c.title" @change="toggle(c)" />
        <span :class="{ dim: c.done }" class="grow">{{ c.title }}</span>
        <span v-if="c.evidence" class="dim ellipsis" style="max-width:45%" :title="c.evidence">✓ {{ c.evidence }}</span>
      </li>
      <li v-if="!t.checklist.length" class="dim">No checklist — progress cannot be evidenced.</li>
    </ul>
    <form v-if="isOp" class="row" style="margin-top:6px" @submit.prevent="addItem"><input v-model="newItem" class="input grow" placeholder="Add checklist item" aria-label="New checklist item" /><button class="btn sm">Add</button></form>

    <h4>Dependencies</h4>
    <ul class="dp-list">
      <li v-for="d in t.dependencies" :key="d.id"><span class="dim">needs</span><a href="#" class="mono" @click.prevent="openPanel({ type: 'task', id: d.id })">{{ d.key }}</a><span class="grow ellipsis">{{ d.title }}</span><Status :value="d.status" /></li>
      <li v-for="d in t.dependents" :key="d.id"><span class="dim">blocks</span><a href="#" class="mono" @click.prevent="openPanel({ type: 'task', id: d.id })">{{ d.key }}</a><span class="grow ellipsis">{{ d.title }}</span><Status :value="d.status" /></li>
      <li v-if="!t.dependencies.length && !t.dependents.length" class="dim">None</li>
    </ul>

    <h4>Sessions (agent ↔ task)</h4>
    <ul class="dp-list">
      <li v-for="s in t.sessions" :key="s.id"><a href="#" class="mono" @click.prevent="openPanel({ type: 'session', id: s.id })">{{ s.agentName }}</a>
        <span class="dim">{{ s.providerId }}</span><span class="grow" /><Status kind="session" :value="s.status" /><span v-if="s.unlinkedAt" class="dim">past</span></li>
      <li v-if="!t.sessions.length" class="dim">No session has worked on this yet</li>
    </ul>

    <template v-if="t.approvals.length"><h4>Approvals</h4>
      <ul class="dp-list"><li v-for="a in t.approvals" :key="a.id"><Status kind="approval" :value="a.status" /><a href="#" class="grow ellipsis" @click.prevent="openPanel({ type: 'approval', id: a.id })">{{ a.title }}</a><span class="dim">{{ ago(a.createdAt) }}</span></li></ul></template>
    <template v-if="t.handoffs.length"><h4>Handoffs</h4>
      <ul class="dp-list"><li v-for="h in t.handoffs" :key="h.id"><span class="tag">{{ h.status }}</span><a href="#" class="grow" @click.prevent="openPanel({ type: 'handoff', id: h.id })">package {{ h.id.slice(-6) }}</a><span class="dim">{{ ago(h.createdAt) }}</span></li></ul></template>
    <template v-if="t.decisions.length"><h4>Decisions</h4>
      <ul class="dp-list"><li v-for="d in t.decisions" :key="d.id"><span class="mono">ADR-{{ d.number }}</span><span class="grow ellipsis">{{ d.title }}</span><span class="tag">{{ d.status }}</span></li></ul></template>
    <template v-if="t.artifacts.length"><h4>Artifacts</h4>
      <ul class="dp-list"><li v-for="a in t.artifacts" :key="a.id"><span class="tag">{{ a.kind }}</span><span class="grow ellipsis">{{ a.name }}</span><a v-if="a.uri && /^https?:/.test(a.uri)" :href="a.uri" target="_blank" rel="noopener">open</a></li></ul></template>
    <template v-if="t.changedFiles?.length || t.plannedFiles?.length"><h4>Files</h4>
      <div v-if="t.plannedFiles?.length" class="dim">planned: <span class="mono">{{ t.plannedFiles.join(', ') }}</span></div>
      <div v-if="t.changedFiles?.length">changed: <span class="mono">{{ t.changedFiles.join(', ') }}</span></div></template>
    <template v-if="t.testResult"><h4>Test result</h4><pre class="code">{{ JSON.stringify(t.testResult, null, 2) }}</pre></template>
    <template v-if="t.skills.length"><h4>Skills applied</h4>
      <ul class="dp-list"><li v-for="s in t.skills" :key="s.id"><span class="mono">{{ s.skillName }}</span><span class="dim grow ellipsis">{{ s.reason }}</span><span class="tag">{{ s.status }}</span></li></ul></template>

    <h4><button class="btn ghost sm" :aria-expanded="showEvents" @click="showEvents = !showEvents">{{ showEvents ? '▾' : '▸' }} Event history ({{ t.events.length }})</button></h4>
    <ul v-if="showEvents" class="dp-list">
      <li v-for="e in t.events" :key="e.seq" style="font-size:12px"><span class="mono dim">{{ dt(e.occurredAt) }}</span><span class="grow">{{ e.eventType }}</span><Status kind="provenance" :value="e.provenance" /></li>
    </ul>
  </div>
</template>
