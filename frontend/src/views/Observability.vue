<script setup lang="ts">
import { ref, onMounted, watch, computed } from 'vue'
import { useRoute, useRouter } from 'vue-router'
import { api, qs } from '../api'
import { onLive } from '../live'
import { openPanel } from '../ui'
import { ago, dt, fmtNum, usd, money } from '../meta'
import { ui, toast } from '../ui'
import Status from '../components/Status.vue'
import Empty from '../components/Empty.vue'

const route = useRoute(); const router = useRouter()
const tab = ref(String(route.query.tab ?? 'timeline'))
const projects = ref<any[]>([]); const projectId = ref('')
const type = ref(''); const rows = ref<any[] | null>(null); const usage = ref<any>(null); const days = ref(30)
const paused = ref(false)
async function load() {
  if (paused.value && tab.value === 'timeline' && rows.value) return
  const p = projectId.value
  if (tab.value === 'timeline') rows.value = await api.get('/events' + qs({ projectId: p, type: type.value ? type.value + '*' : '', limit: 300 }))
  else if (tab.value === 'logs') rows.value = await api.get('/logs' + qs({ limit: 400 }))
  else if (tab.value === 'errors') rows.value = await api.get('/events' + qs({ projectId: p, limit: 300 })).then((r: any[]) => r.filter(e =>
    /failed|blocked|disconnected|stale|conflict|lease\.expired/.test(e.eventType) || (e.eventType === 'session.ended' && e.payload?.reason && !/COMPLETED|CLOSED|CLAUDE_/.test(e.payload.reason))))
  else if (tab.value === 'conflicts') rows.value = await api.get('/conflicts' + qs({ projectId: p }))
  else usage.value = await api.get('/usage' + qs({ projectId: p, days: days.value }))
}
onMounted(async () => { projects.value = await api.get('/projects'); load() })
watch([tab, projectId, type, days], () => { rows.value = null; router.replace({ query: { tab: tab.value } }); load() })
onLive(load)
const sf = ref({ provider: '', periodStart: '', periodEnd: '', amount: '', currency: 'USD', source: '', projectId: '' })
async function settle() { try { await api.post('/usage/settlements', { ...sf.value, projectId: sf.value.projectId || projectId.value || null }); toast('Settlement recorded'); load() } catch (e: any) { toast(e.code + ': ' + e.message, 'bad') } }
const maxDay = computed(() => Math.max(1, ...(usage.value?.byDay ?? []).map((d: any) => d.tokens)))
const tabs = { timeline: '이벤트 타임라인', logs: '실행 로그', errors: '오류 및 장애', conflicts: '충돌', usage: '토큰 및 비용' } as Record<string, string>
</script>
<template>
  <div class="page">
    <div class="page-h"><h1>Observability</h1>
      <select v-model="projectId" class="input" aria-label="Project"><option value="">All projects</option><option v-for="p in projects" :key="p.id" :value="p.id">{{ p.key }}</option></select>
    </div>
    <div class="tabs" role="tablist"><button v-for="(l, k) in tabs" :key="k" role="tab" :aria-selected="tab === k" @click="tab = String(k)">{{ l }}</button></div>

    <template v-if="tab === 'timeline' || tab === 'errors'">
      <div v-if="tab === 'timeline'" class="row" style="margin-bottom:8px">
        <select v-model="type" class="input" aria-label="Event type"><option value="">All events</option><option v-for="t in ['task', 'session', 'agent', 'approval', 'handoff', 'context', 'conflict', 'skill', 'artifact', 'file']" :key="t" :value="t">{{ t }}.*</option></select>
        <label class="row"><input v-model="paused" type="checkbox" /> Pause live updates</label>
        <span class="dim">Provenance: ◉ observed · ◌ self-reported · △ inferred</span>
      </div>
      <div class="tbl-wrap">
        <Empty v-if="!rows" loading />
        <table v-else-if="rows.length" class="tbl">
          <thead><tr><th>#</th><th>Occurred</th><th>Event</th><th>Provenance</th><th>Project</th><th>Task</th><th>Agent</th><th style="width:30%">Payload</th><th>Source</th></tr></thead>
          <tbody><tr v-for="e in rows" :key="e.seq" tabindex="0" @click="openPanel({ type: 'event', id: String(e.seq), data: e })" @keydown.enter="openPanel({ type: 'event', id: String(e.seq), data: e })">
            <td class="mono dim">{{ e.seq }}</td><td class="dim" :title="'received ' + dt(e.receivedAt)">{{ dt(e.occurredAt) }}</td><td><span class="mono">{{ e.eventType }}</span></td>
            <td><Status kind="provenance" :value="e.provenance" /></td><td>{{ e.projectKey ?? '—' }}</td><td class="mono">{{ e.taskKey ?? '—' }}</td><td>{{ e.agentName ?? '—' }}</td>
            <td class="mono dim ellipsis">{{ JSON.stringify(e.payload) }}</td><td class="dim">{{ e.source }}</td></tr></tbody>
        </table>
        <Empty v-else :text="tab === 'errors' ? 'No failures, disconnects or conflicts recorded.' : 'No events.'" />
      </div>
    </template>

    <div v-else-if="tab === 'logs'" class="tbl-wrap">
      <Empty v-if="!rows" loading />
      <table v-else-if="rows.length" class="tbl">
        <thead><tr><th>Time</th><th>Level</th><th>Project</th><th>Agent</th><th>Category</th><th style="width:50%">Message</th></tr></thead>
        <tbody><tr v-for="l in rows" :key="l.id" tabindex="0" @click="l.sessionId && openPanel({ type: 'session', id: l.sessionId })">
          <td class="dim">{{ dt(l.createdAt) }}</td><td><span class="tag" :class="l.level === 'WARN' ? 'warn' : l.level === 'ERROR' ? 'bad' : ''">{{ l.level }}</span></td>
          <td>{{ l.projectKey ?? '—' }}</td><td>{{ l.agentName ?? '—' }}</td><td class="dim">{{ l.category }}</td><td class="mono ellipsis" :title="l.message">{{ l.message }}</td></tr></tbody>
      </table>
      <Empty v-else text="No execution logs. Hooks and wrappers write tool calls here (never prompt or file contents)." />
    </div>

    <div v-else-if="tab === 'conflicts'" class="tbl-wrap">
      <Empty v-if="!rows" loading />
      <table v-else-if="rows.length" class="tbl">
        <thead><tr><th>Status</th><th>Kind</th><th>Subject</th><th>Project</th><th style="width:40%">Detail</th><th>Detected</th><th>Resolved</th></tr></thead>
        <tbody><tr v-for="c in rows" :key="c.id"><td><span class="tag" :class="c.status === 'OPEN' ? 'warn' : ''">{{ c.status }}</span></td><td>{{ c.kind }}</td><td class="mono">{{ c.subject }}</td>
          <td>{{ c.projectKey }}</td><td class="mono dim ellipsis" :title="JSON.stringify(c.detail)">{{ JSON.stringify(c.detail) }}</td><td class="dim">{{ ago(c.createdAt) }}</td><td class="dim">{{ ago(c.resolvedAt) }}</td></tr></tbody>
      </table>
      <Empty v-else text="No conflicts detected." />
    </div>

    <div v-else>
      <div class="row" style="margin-bottom:10px"><div class="seg" role="group" aria-label="Range"><button v-for="d in [1, 7, 30, 90]" :key="d" :aria-pressed="days === d" @click="days = d">{{ d }}d</button></div>
        <span class="dim">Cost is shown only where a price is configured (Settings → price.&lt;model&gt;.*). Unpriced usage stays "n/a" — never estimated silently.</span></div>
      <Empty v-if="!usage" loading />
      <template v-else>
        <div class="kpis">
          <div class="kpi"><div class="v">{{ fmtNum(usage.totals.inputTokens) }}</div><div class="l">input tokens</div></div>
          <div class="kpi"><div class="v">{{ fmtNum(usage.totals.outputTokens) }}</div><div class="l">output tokens</div></div>
          <div class="kpi"><div class="v">{{ fmtNum(usage.totals.cacheReadTokens) }}</div><div class="l">cache read</div></div>
          <div class="kpi"><div class="v">{{ fmtNum(usage.totals.cacheWriteTokens) }}</div><div class="l">cache write</div></div>
          <div class="kpi"><div class="v">{{ usd(usage.totals.costUsd) }}</div><div class="l">cost ({{ usage.totals.unpricedRecords }}/{{ usage.totals.records }} unpriced)</div></div>
        </div>
        <section class="section"><h2>Tokens per day</h2>
          <div class="card card-pad bars" role="img" :aria-label="'Tokens per day over ' + days + ' days'">
            <div v-for="d in usage.byDay" :key="d.day" class="bcol" :title="d.day + ': ' + d.tokens + ' tokens'"><i :style="{ height: (d.tokens * 100 / maxDay) + '%' }" /><span>{{ String(d.day).slice(5) }}</span></div>
            <Empty v-if="!usage.byDay.length" text="No usage recorded in range." />
          </div></section>
        <section class="section"><h2>Cost by certainty</h2>
          <div class="tbl-wrap" tabindex="0" role="region" aria-label="Cost by certainty"><table class="tbl"><thead><tr><th>Kind</th><th>Status</th><th>Currency</th><th>Records</th><th>Tokens</th><th>Amount</th></tr></thead>
            <tbody><tr v-for="c in usage.byCostStatus" :key="c.usageKind + c.costStatus + c.currency" style="cursor:default"><td>{{ c.usageKind }}</td><td><Status kind="cost" :value="c.costStatus" /></td>
              <td>{{ c.currency ?? '—' }}</td><td class="num">{{ c.records }}</td><td class="num">{{ fmtNum(c.tokens) }}</td><td class="num">{{ c.costStatus === 'UNPRICED' ? 'unknown' : money(c.amount, c.currency) }}</td></tr></tbody></table></div>
          <h2 style="margin-top:14px">Settled (provider invoices) <span class="dim" style="text-transform:none;letter-spacing:0">— entered by operators; compare with provisional</span></h2>
          <div class="tbl-wrap" tabindex="0" role="region" aria-label="Settlements"><table v-if="usage.settlements.length" class="tbl"><thead><tr><th>Provider</th><th>Period</th><th>Amount</th><th>Source</th></tr></thead>
            <tbody><tr v-for="x in usage.settlements" :key="x.id" style="cursor:default"><td>{{ x.providerId }}</td><td>{{ x.periodStart }} → {{ x.periodEnd }}</td><td class="num">{{ money(x.amount, x.currency) }}</td><td class="dim">{{ x.source }}</td></tr></tbody></table>
            <div v-else class="empty">No settled amounts recorded.</div></div>
          <form v-if="ui.me?.role === 'OPERATOR'" class="row wrap" style="margin-top:8px" @submit.prevent="settle">
            <input v-model="sf.provider" class="input" placeholder="provider" required aria-label="Provider" style="width:110px" /><input v-model="sf.periodStart" class="input" placeholder="from YYYY-MM-DD" required aria-label="Period start" style="width:130px" />
            <input v-model="sf.periodEnd" class="input" placeholder="to YYYY-MM-DD" required aria-label="Period end" style="width:130px" /><input v-model="sf.amount" class="input num" placeholder="amount" required aria-label="Amount" style="width:90px" />
            <input v-model="sf.currency" class="input" aria-label="Currency" style="width:60px" /><input v-model="sf.source" class="input grow" placeholder="invoice / export reference" required aria-label="Source" /><button class="btn">Record</button></form>
        </section>
        <div class="grid" style="grid-template-columns: repeat(auto-fit, minmax(340px, 1fr))">
          <section class="section"><h2>By owner (accountable human)</h2><div class="tbl-wrap" tabindex="0" role="region" aria-label="By owner"><table class="tbl"><thead><tr><th>Owner</th><th>Tokens</th><th>Cost</th></tr></thead>
            <tbody><tr v-for="o in usage.byOwner" :key="o.owner + o.currency" style="cursor:default"><td>{{ o.owner }}</td><td class="num">{{ fmtNum(o.tokens) }}</td><td class="num">{{ money(o.amount, o.currency) }}</td></tr></tbody></table></div></section>
          <section class="section"><h2>By task</h2><div class="tbl-wrap" tabindex="0" role="region" aria-label="By task"><table class="tbl"><thead><tr><th>Task</th><th>Attempts</th><th>Tokens</th><th>Cost</th></tr></thead>
            <tbody><tr v-for="t in usage.byTask" :key="t.taskKey + t.currency" style="cursor:default"><td><span class="mono">{{ t.taskKey }}</span> <span class="dim ellipsis">{{ t.title }}</span></td><td class="num">{{ t.runs }}</td><td class="num">{{ fmtNum(t.tokens) }}</td><td class="num">{{ money(t.amount, t.currency) }}</td></tr></tbody></table></div></section>
        </div>
        <div class="grid" style="grid-template-columns: repeat(auto-fit, minmax(340px, 1fr))">
          <section class="section"><h2>By provider / model</h2><div class="tbl-wrap" tabindex="0" role="region" aria-label="Table"><table class="tbl"><thead><tr><th>Provider</th><th>Model</th><th>In</th><th>Out</th><th>Cache r/w</th><th>Cost</th><th>Source</th></tr></thead>
            <tbody><tr v-for="m in usage.byModel" :key="m.providerId + m.model"><td>{{ m.providerId }}</td><td class="mono">{{ m.model }}</td><td class="num">{{ fmtNum(m.inputTokens) }}</td><td class="num">{{ fmtNum(m.outputTokens) }}</td>
              <td class="num">{{ fmtNum(m.cacheReadTokens) }}/{{ fmtNum(m.cacheWriteTokens) }}</td><td class="num">{{ usd(m.costUsd) }}</td><td><Status kind="provenance" :value="m.provenance" /></td></tr></tbody></table></div></section>
          <section class="section"><h2>By project</h2><div class="tbl-wrap" tabindex="0" role="region" aria-label="Table"><table class="tbl"><thead><tr><th>Project</th><th>Tokens</th><th>Cost</th></tr></thead>
            <tbody><tr v-for="p in usage.byProject" :key="p.projectKey"><td>{{ p.projectKey ?? 'unmapped' }}</td><td class="num">{{ fmtNum(p.tokens) }}</td><td class="num">{{ usd(p.costUsd) }}</td></tr></tbody></table></div></section>
          <section class="section"><h2>Top sessions</h2><div class="tbl-wrap" tabindex="0" role="region" aria-label="Table"><table class="tbl"><thead><tr><th>Session</th><th>Agent</th><th>Tokens</th><th>Cost</th></tr></thead>
            <tbody><tr v-for="s in usage.bySession" :key="s.sessionId" tabindex="0" @click="s.sessionId && openPanel({ type: 'session', id: s.sessionId })"><td class="mono">{{ s.sessionId?.slice(-8) ?? '—' }}</td><td>{{ s.agentName }}</td><td class="num">{{ fmtNum(s.tokens) }}</td><td class="num">{{ usd(s.costUsd) }}</td></tr></tbody></table></div></section>
        </div>
      </template>
    </div>
  </div>
</template>
<style>
.bars { display: flex; align-items: flex-end; gap: 3px; height: 140px; overflow-x: auto; }
.bcol { flex: 1 0 14px; height: 100%; display: flex; flex-direction: column; justify-content: flex-end; align-items: center; gap: 3px; }
.bcol i { display: block; width: 100%; background: var(--accent); border-radius: 2px 2px 0 0; min-height: 1px; }
.bcol span { font-size: 9.5px; color: var(--fg-3); }
</style>
