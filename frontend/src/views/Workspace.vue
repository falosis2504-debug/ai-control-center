<script setup lang="ts">
import { ref, onMounted, watch } from 'vue'
import { useRoute, useRouter } from 'vue-router'
import { api, qs } from '../api'
import { onLive } from '../live'
import { ui, openPanel, toast } from '../ui'
import { ago } from '../meta'
import Empty from '../components/Empty.vue'

const route = useRoute(); const router = useRouter()
const tab = ref(String(route.query.tab ?? 'context'))
const projects = ref<any[]>([]); const projectId = ref(String(route.query.projectId ?? ''))
const rows = ref<any[] | null>(null); const kind = ref(''); const q = ref('')
const composing = ref(false)
const f = ref({ scope: 'PROJECT', kind: 'NOTE', title: '', body: '', pinned: false })
const df = ref({ title: '', decision: '', context: '', consequences: '' })

async function load() {
  rows.value = null
  const p = { projectId: projectId.value }
  if (tab.value === 'context') rows.value = await api.get('/contexts' + qs({ ...p, kind: kind.value, q: q.value }))
  else if (tab.value === 'decisions') rows.value = await api.get('/decisions' + qs(p))
  else if (tab.value === 'handoffs') rows.value = await api.get('/handoffs' + qs(p))
  else if (tab.value === 'requests') rows.value = await api.get('/contexts' + qs({ ...p, kind: 'REQUEST' }))
  else rows.value = await api.get('/artifacts' + qs(p))
}
onMounted(async () => { projects.value = await api.get('/projects'); load() })
watch([tab, projectId, kind], () => { router.replace({ query: { tab: tab.value, projectId: projectId.value || undefined } }); load() })
let t: number | undefined
watch(q, () => { clearTimeout(t); t = window.setTimeout(load, 250) })
onLive(load, m => /^(context|decision|handoff|artifact)/.test(m.eventType))

async function saveContext() {
  try { await api.post('/contexts', { ...f.value, projectId: f.value.scope === 'GLOBAL' ? null : projectId.value }); toast('Saved'); composing.value = false; load() }
  catch (e: any) { toast(e.code + ': ' + e.message + (e.details?.currentVersion ? ' (open the entry to edit v' + e.details.currentVersion + ')' : ''), 'bad') }
}
async function saveDecision() {
  try { await api.post('/decisions', { ...df.value, projectId: projectId.value }); toast('Decision recorded'); composing.value = false; load() }
  catch (e: any) { toast(e.code + ': ' + e.message, 'bad') }
}
async function setDecision(d: any, status: string) { await api.post(`/decisions/${d.id}/status`, { status }); load() }
const tabs = { context: '공유 컨텍스트', decisions: '주요 의사결정', handoffs: '인수인계', requests: 'AI 간 업무 요청', artifacts: '산출물' } as Record<string, string>
</script>
<template>
  <div class="page">
    <div class="page-h"><h1>Shared Workspace</h1>
      <select v-model="projectId" class="input" aria-label="Project"><option value="">All projects</option><option v-for="p in projects" :key="p.id" :value="p.id">{{ p.key }} · {{ p.name }}</option></select>
      <span class="grow" />
      <button v-if="(tab === 'context' || tab === 'decisions') && ui.me?.role !== 'VIEWER'" class="btn primary" :disabled="!projectId && tab === 'decisions'" @click="composing = !composing">+ {{ tab === 'context' ? 'Entry' : 'Decision' }}</button>
    </div>
    <div class="tabs" role="tablist"><button v-for="(l, k) in tabs" :key="k" role="tab" :aria-selected="tab === k" @click="tab = String(k)">{{ l }}</button></div>

    <form v-if="composing && tab === 'context'" class="card card-pad grid" style="grid-template-columns: repeat(3, auto) 1fr; margin-bottom:12px" @submit.prevent="saveContext">
      <select v-model="f.scope" class="input" aria-label="Scope"><option>PROJECT</option><option>GLOBAL</option></select>
      <select v-model="f.kind" class="input" aria-label="Kind"><option v-for="k in ['NOTE','GOAL','REQUIREMENT','CONVENTION','PLAN','API_SPEC','SCHEMA','INTERFACE','ERROR','SOLUTION','FEEDBACK','REQUEST']" :key="k">{{ k }}</option></select>
      <label class="row"><input v-model="f.pinned" type="checkbox" /> pin (always sent to agents)</label>
      <input v-model="f.title" class="input" placeholder="Title (same title updates the entry)" required aria-label="Title" />
      <textarea v-model="f.body" class="input" rows="5" style="grid-column: 1 / -1" placeholder="Body (Markdown). Secrets are masked automatically." required aria-label="Body" />
      <div class="row" style="grid-column: 1 / -1"><span class="dim" v-if="!projectId && f.scope === 'PROJECT'">Select a project first.</span><span class="grow" /><button class="btn primary" :disabled="!projectId && f.scope === 'PROJECT'">Save</button></div>
    </form>
    <form v-if="composing && tab === 'decisions'" class="card card-pad grid" style="margin-bottom:12px" @submit.prevent="saveDecision">
      <input v-model="df.title" class="input" placeholder="Decision title" required aria-label="Decision title" />
      <textarea v-model="df.context" class="input" rows="2" placeholder="Context" aria-label="Context" />
      <textarea v-model="df.decision" class="input" rows="2" placeholder="Decision" required aria-label="Decision" />
      <textarea v-model="df.consequences" class="input" rows="2" placeholder="Consequences" aria-label="Consequences" />
      <div class="row"><span class="grow" /><button class="btn primary">Record decision</button></div>
    </form>

    <div v-if="tab === 'context'" class="row" style="margin-bottom:8px">
      <input v-model="q" class="input" placeholder="Search context" aria-label="Search context" />
      <select v-model="kind" class="input" aria-label="Kind"><option value="">Any kind</option><option v-for="k in ['GOAL','REQUIREMENT','CONVENTION','PLAN','API_SPEC','SCHEMA','INTERFACE','ERROR','SOLUTION','FEEDBACK','REQUEST','NOTE']" :key="k">{{ k }}</option></select>
    </div>

    <div class="tbl-wrap">
      <Empty v-if="!rows" loading />
      <template v-else-if="rows.length">
        <table v-if="tab === 'context' || tab === 'requests'" class="tbl">
          <thead><tr><th>Scope</th><th>Kind</th><th style="width:40%">Title</th><th>Project / task</th><th>Author</th><th>Version</th><th>Flags</th><th>Updated</th></tr></thead>
          <tbody><tr v-for="c in rows" :key="c.id" tabindex="0" @click="openPanel({ type: 'context', id: c.id })" @keydown.enter="openPanel({ type: 'context', id: c.id })">
            <td><span class="tag">{{ c.scope }}</span></td><td><span class="tag">{{ c.kind }}</span></td><td class="ellipsis" :title="c.excerpt">{{ c.pinned ? '📌 ' : '' }}{{ c.title }}</td>
            <td class="dim">{{ c.projectKey ?? 'global' }} {{ c.taskKey ?? '' }}</td>
            <td><span class="tag" :class="c.trust === 'AGENT' ? 'warn' : ''">{{ c.trust === 'AGENT' ? '⚙ agent' : '👤 human' }}</span></td>
            <td class="num">v{{ c.currentVersion }}</td><td><span v-for="fl in c.riskFlags" :key="fl" class="tag bad">{{ fl }}</span></td><td class="dim">{{ ago(c.updatedAt) }}</td></tr></tbody>
        </table>
        <table v-else-if="tab === 'decisions'" class="tbl">
          <thead><tr><th>#</th><th>Project</th><th style="width:35%">Decision</th><th>Status</th><th>Task</th><th>Author</th><th>When</th><th></th></tr></thead>
          <tbody><tr v-for="d in rows" :key="d.id">
            <td class="mono">ADR-{{ d.number }}</td><td>{{ d.projectKey }}</td><td class="wrap" style="white-space:normal;padding:6px 10px"><b>{{ d.title }}</b><div class="muted">{{ d.decision }}</div></td>
            <td><span class="tag" :class="d.status === 'PROPOSED' ? 'warn' : ''">{{ d.status }}</span></td><td class="mono">{{ d.taskKey ?? '—' }}</td>
            <td>{{ d.authorType === 'AGENT' ? '⚙ agent' : '👤 human' }}</td><td class="dim">{{ ago(d.createdAt) }}</td>
            <td><template v-if="d.status === 'PROPOSED' && ui.me?.role === 'OPERATOR'"><button class="btn sm" @click="setDecision(d, 'ACCEPTED')">Accept</button> <button class="btn sm" @click="setDecision(d, 'REJECTED')">Reject</button></template></td></tr></tbody>
        </table>
        <table v-else-if="tab === 'handoffs'" class="tbl">
          <thead><tr><th>Status</th><th>Task</th><th style="width:35%">Title</th><th>From</th><th>To</th><th>Remaining</th><th>Created</th><th>Accepted</th></tr></thead>
          <tbody><tr v-for="h in rows" :key="h.id" tabindex="0" @click="openPanel({ type: 'handoff', id: h.id })" @keydown.enter="openPanel({ type: 'handoff', id: h.id })">
            <td><span class="tag" :class="h.status === 'OPEN' ? 'warn' : ''">{{ h.status }}</span></td><td class="mono">{{ h.taskKey }}</td><td class="ellipsis">{{ h.taskTitle }}</td>
            <td>{{ h.fromAgentName ?? '—' }}</td><td>{{ h.toAgentName ?? 'any' }}</td><td class="num">{{ h.package?.remaining?.length ?? 0 }}</td><td class="dim">{{ ago(h.createdAt) }}</td><td class="dim">{{ ago(h.acceptedAt) }}</td></tr></tbody>
        </table>
        <table v-else class="tbl">
          <thead><tr><th>Kind</th><th style="width:35%">Name</th><th>Project</th><th>Task</th><th>Ref</th><th>Summary</th><th>Created</th></tr></thead>
          <tbody><tr v-for="a in rows" :key="a.id">
            <td><span class="tag">{{ a.kind }}</span></td><td class="ellipsis">{{ a.name }}</td><td>{{ a.projectKey }}</td><td class="mono">{{ a.taskKey ?? '—' }}</td>
            <td class="mono ellipsis"><a v-if="a.uri && /^https?:/.test(a.uri)" :href="a.uri" target="_blank" rel="noopener">{{ a.uri }}</a><span v-else>{{ a.uri ?? a.sha ?? '—' }}</span></td>
            <td class="ellipsis dim">{{ a.summary }}</td><td class="dim">{{ ago(a.createdAt) }}</td></tr></tbody>
        </table>
      </template>
      <Empty v-else text="Nothing shared yet." />
    </div>
  </div>
</template>
