<script setup lang="ts">
import { ref, onMounted, watch } from 'vue'
import { useRoute, useRouter } from 'vue-router'
import { api } from '../api'
import { ui, toast } from '../ui'
import { ago } from '../meta'
import Status from '../components/Status.vue'
import Empty from '../components/Empty.vue'
import PolicyPanel from '../components/PolicyPanel.vue'

const route = useRoute(); const router = useRouter()
const tab = ref(String(route.query.tab ?? 'providers'))
const rows = ref<any[] | null>(null); const settings = ref<Record<string, string>>({}); const skillExec = ref<any[]>([])
const issued = ref<any>(null)
const tf = ref({ name: '', kind: 'AGENT', role: 'AGENT', projectId: '', label: '' })
const sf = ref({ key: '', value: '' })
const skf = ref({ name: '', description: '', location: '', providerScope: '*' })
async function load() {
  rows.value = null
  if (tab.value === 'providers') rows.value = await api.get('/providers')
  else if (tab.value === 'skills') { rows.value = await api.get('/skills'); skillExec.value = await api.get('/skill-executions') }
  else if (tab.value === 'tokens') rows.value = await api.get('/tokens')
  else if (tab.value === 'audit') rows.value = await api.get('/audit')
  else if (tab.value === 'prices') rows.value = await api.get('/prices')
  else if (tab.value === 'policy') rows.value = []
  else { settings.value = await api.get('/settings'); rows.value = [] }
}
onMounted(load)
watch(tab, () => { router.replace({ query: { tab: tab.value } }); load() })
async function issue() {
  try { issued.value = await api.post('/tokens', { ...tf.value, projectId: tf.value.projectId || null }); load() } catch (e: any) { toast(e.code + ': ' + e.message, 'bad') }
}
async function revoke(t: any) { if (confirm('Revoke token ' + t.tokenPrefix + '…? Agents using it will lose access.')) { await api.del('/tokens/' + t.id); load() } }
async function saveSetting(k: string, v: string) { try { settings.value = await api.put('/settings/' + encodeURIComponent(k), { value: v }); toast('Saved ' + k) } catch (e: any) { toast(e.message, 'bad') } }
const pf = ref({ model: '', provider: '', currency: 'USD', inputPerMtok: '', outputPerMtok: '', cacheReadPerMtok: '', cacheWritePerMtok: '', version: '', source: '', effectiveFrom: '' })
async function addPrice() {
  try { await api.post('/prices', Object.fromEntries(Object.entries(pf.value).filter(([, v]) => v !== ''))); toast('Price added'); load() } catch (e: any) { toast(e.code + ': ' + e.message, 'bad') }
}
async function trust(s: any, status: string) { try { await api.post(`/extensions/${s.id}/trust`, { status }); load() } catch (e: any) { toast(e.code + ': ' + e.message, 'bad') } }
async function addSkill() { try { await api.post('/skills', skf.value); skf.value = { name: '', description: '', location: '', providerScope: '*' }; load() } catch (e: any) { toast(e.message, 'bad') } }
const tabs = { providers: 'Provider 관리', policy: '정책 버전', prices: '가격표', skills: 'Skill · MCP 공급망', settings: '실행 환경 설정', tokens: '보안 · 토큰', audit: '감사 로그' } as Record<string, string>
</script>
<template>
  <div class="page">
    <div class="page-h"><h1>Settings</h1></div>
    <div class="tabs" role="tablist"><button v-for="(l, k) in tabs" :key="k" role="tab" :aria-selected="tab === k" @click="tab = String(k)">{{ l }}</button></div>
    <div v-if="ui.me?.role !== 'OPERATOR' && (tab === 'tokens' || tab === 'audit')" class="banner warn">Operator role required.</div>

    <div v-if="tab === 'providers'" class="tbl-wrap" tabindex="0" role="region" aria-label="Providers">
      <Empty v-if="!rows" loading />
      <table v-else class="tbl">
        <thead><tr><th>Provider</th><th>Integration level</th><th>Verified here</th><th>Capabilities</th><th>Agents</th><th>Active sessions</th><th style="width:34%">Verification note</th></tr></thead>
        <tbody><tr v-for="p in rows" :key="p.id"><td><b>{{ p.name }}</b> <span class="mono dim">{{ p.id }}</span></td><td><Status kind="integration" :value="p.integrationLevel" /></td>
          <td><span class="tag" :class="p.verified ? '' : 'warn'">{{ p.verified ? '✓ verified' : 'unverified' }}</span></td>
          <td class="mono dim ellipsis" :title="JSON.stringify(p.capabilities)">{{ Object.entries(p.capabilities).map(([k, v]) => k + '=' + v).join(' ') }}</td>
          <td class="num">{{ p.agents }}</td><td class="num">{{ p.activeSessions }}</td><td class="wrap dim" style="white-space:normal;padding:6px 10px">{{ p.verificationNote }}</td></tr></tbody>
      </table>
    </div>

    <PolicyPanel v-else-if="tab === 'policy'" />

    <template v-else-if="tab === 'prices'">
      <form v-if="ui.me?.role === 'OPERATOR'" class="row wrap" style="margin-bottom:10px" @submit.prevent="addPrice">
        <input v-model="pf.model" class="input mono" placeholder="model (or prefix*)" required aria-label="Model" />
        <input v-model="pf.provider" class="input" placeholder="provider (optional)" aria-label="Provider" style="width:120px" />
        <input v-model="pf.currency" class="input" style="width:64px" aria-label="Currency" />
        <input v-model="pf.inputPerMtok" class="input num" placeholder="in /1M" required aria-label="Input price per million tokens" style="width:80px" />
        <input v-model="pf.outputPerMtok" class="input num" placeholder="out /1M" required aria-label="Output price per million tokens" style="width:80px" />
        <input v-model="pf.cacheReadPerMtok" class="input num" placeholder="cache r" aria-label="Cache read price" style="width:72px" />
        <input v-model="pf.cacheWritePerMtok" class="input num" placeholder="cache w" aria-label="Cache write price" style="width:72px" />
        <input v-model="pf.version" class="input" placeholder="price list version" required aria-label="Version" style="width:130px" />
        <input v-model="pf.effectiveFrom" class="input" placeholder="effective from (ISO)" aria-label="Effective from" style="width:170px" />
        <input v-model="pf.source" class="input grow" placeholder="source (URL / contract)" aria-label="Source" />
        <button class="btn primary">Add price</button>
      </form>
      <p class="dim" style="font-size:12px">Usage is priced with the version effective at usage time (stored per record). No price → cost stays “unpriced”, never 0. Settled invoice amounts are entered under Observability → 토큰 및 비용.</p>
      <div class="tbl-wrap" tabindex="0" role="region" aria-label="Price book"><Empty v-if="!rows" loading />
        <table v-else-if="rows.length" class="tbl"><thead><tr><th>Model</th><th>Provider</th><th>Currency</th><th>In/1M</th><th>Out/1M</th><th>Cache r/w</th><th>Version</th><th>Effective from</th><th>Source</th></tr></thead>
          <tbody><tr v-for="p in rows" :key="p.id" style="cursor:default"><td class="mono">{{ p.model }}</td><td>{{ p.providerId ?? 'any' }}</td><td>{{ p.currency }}</td><td class="num">{{ p.inputPerMtok }}</td><td class="num">{{ p.outputPerMtok }}</td>
            <td class="num">{{ p.cacheReadPerMtok ?? '—' }}/{{ p.cacheWritePerMtok ?? '—' }}</td><td>{{ p.version }}</td><td class="dim">{{ p.effectiveFrom }}</td><td class="dim ellipsis">{{ p.source }}</td></tr></tbody></table>
        <Empty v-else text="No prices configured: all usage is shown as unpriced." /></div>
    </template>

    <template v-else-if="tab === 'skills'">
      <form v-if="ui.me?.role !== 'VIEWER'" class="row wrap" style="margin-bottom:10px" @submit.prevent="addSkill">
        <span class="dim" style="font-size:12px">Inventory comes from <span class="mono">acc scan-extensions</span> (hashes; changed content returns to UNREVIEWED). Manual:</span>
        <input v-model="skf.name" class="input" placeholder="skill name" required aria-label="Skill name" /><input v-model="skf.description" class="input grow" placeholder="description" aria-label="Description" />
        <input v-model="skf.location" class="input mono" placeholder="path to SKILL.md" aria-label="Location" /><input v-model="skf.providerScope" class="input" style="width:110px" aria-label="Provider scope" /><button class="btn">Register</button>
      </form>
      <div class="tbl-wrap" tabindex="0" role="region" aria-label="Table"><Empty v-if="!rows" loading />
        <table v-else-if="rows.length" class="tbl"><thead><tr><th>Kind</th><th>Name</th><th>Trust</th><th>Version · hash</th><th style="width:28%">Description</th><th>Permissions</th><th>Seen</th><th>Used</th><th></th></tr></thead>
          <tbody><tr v-for="s in rows" :key="s.id" style="cursor:default"><td><span class="tag">{{ s.kind }}</span></td><td class="mono" :title="s.location">{{ s.name }}</td>
            <td><span class="tag" :class="s.trustStatus === 'APPROVED' ? '' : s.trustStatus === 'BLOCKED' ? 'bad' : 'warn'">{{ s.trustStatus }}</span></td>
            <td class="mono dim" style="font-size:11px">{{ s.version ?? '—' }} · {{ s.contentHash?.slice(0, 10) ?? '—' }}</td><td class="ellipsis">{{ s.description }}</td>
            <td class="mono dim ellipsis" style="font-size:11px">{{ (s.permissions ?? []).join(', ') || '—' }}</td><td class="dim">{{ ago(s.lastSeenAt) }}</td><td class="num">{{ s.executions }}</td>
            <td><template v-if="ui.me?.role === 'OPERATOR'"><button v-if="s.trustStatus !== 'APPROVED'" class="btn sm" @click="trust(s, 'APPROVED')">Approve</button>
              <button v-if="s.trustStatus !== 'BLOCKED'" class="btn sm danger" @click="trust(s, 'BLOCKED')">Block</button></template></td></tr></tbody></table>
        <Empty v-else text="No skills registered (executions are still recorded when hooks observe them)." /></div>
      <section class="section"><h2>Skill execution history</h2>
        <div class="tbl-wrap" tabindex="0" role="region" aria-label="Skill executions"><table v-if="skillExec.length" class="tbl"><thead><tr><th>Skill</th><th>Phase</th><th>Task</th><th>Status</th><th>Source</th><th>Reason / result</th><th>When</th></tr></thead>
          <tbody><tr v-for="e in skillExec" :key="e.id"><td class="mono">{{ e.skillName }}</td><td>{{ e.phase ?? '—' }}</td><td class="mono">{{ e.taskKey ?? '—' }}</td><td><span class="tag">{{ e.status }}</span></td>
            <td><Status kind="provenance" :value="e.provenance" /></td><td class="ellipsis dim">{{ e.reason }} {{ e.result }}</td><td class="dim">{{ ago(e.createdAt) }}</td></tr></tbody></table>
          <Empty v-else text="No skill executions recorded." /></div></section>
    </template>

    <div v-else-if="tab === 'settings'" class="card card-pad">
      <table class="tbl"><thead><tr><th>Key</th><th>Value</th><th></th></tr></thead>
        <tbody><tr v-for="(v, k) in settings" :key="k"><td class="mono">{{ k }}</td><td><input class="input mono" :value="v" :aria-label="String(k)" @change="saveSetting(String(k), ($event.target as HTMLInputElement).value)" :disabled="ui.me?.role !== 'OPERATOR'" /></td><td class="dim">saved on change</td></tr></tbody></table>
      <form v-if="ui.me?.role === 'OPERATOR'" class="row" style="margin-top:10px" @submit.prevent="saveSetting(sf.key, sf.value); sf = { key: '', value: '' }">
        <input v-model="sf.key" class="input mono" placeholder="price.claude-x.input" aria-label="New setting key" /><input v-model="sf.value" class="input mono" placeholder="USD per 1M tokens" aria-label="New setting value" /><button class="btn">Add</button></form>
      <p class="dim" style="font-size:12px">Heartbeat thresholds drive liveness (STALE → UNKNOWN). Heartbeat loss never fails a task; leases expire and work becomes reclaimable.</p>
    </div>

    <template v-else-if="tab === 'tokens' && ui.me?.role === 'OPERATOR'">
      <div v-if="issued" class="banner warn" role="alert">New token (shown once — store it now): <span class="mono" style="user-select:all">{{ issued.token }}</span><button class="btn sm" @click="issued = null">Done</button></div>
      <form class="row wrap" style="margin-bottom:10px" @submit.prevent="issue">
        <input v-model="tf.name" class="input" placeholder="principal name (e.g. laptop-collector)" required aria-label="Principal name" />
        <select v-model="tf.kind" class="input" aria-label="Kind"><option>AGENT</option><option>COLLECTOR</option><option>HUMAN</option></select>
        <select v-model="tf.role" class="input" aria-label="Role"><option>AGENT</option><option>VIEWER</option><option v-if="tf.kind === 'HUMAN'">OPERATOR</option></select>
        <input v-model="tf.projectId" class="input" placeholder="project scope (optional)" aria-label="Project scope" /><input v-model="tf.label" class="input" placeholder="label" aria-label="Label" /><button class="btn primary">Issue token</button>
      </form>
      <div class="tbl-wrap" tabindex="0" role="region" aria-label="Table"><Empty v-if="!rows" loading />
        <table v-else class="tbl"><thead><tr><th>Prefix</th><th>Principal</th><th>Kind</th><th>Role</th><th>Scope</th><th>Label</th><th>Created</th><th>Last used</th><th></th></tr></thead>
          <tbody><tr v-for="t in rows" :key="t.id"><td class="mono">{{ t.tokenPrefix }}…</td><td>{{ t.name }}</td><td>{{ t.kind }}</td><td>{{ t.role }}</td><td class="mono dim">{{ t.projectScope ?? 'all' }}</td><td>{{ t.label }}</td>
            <td class="dim">{{ ago(t.createdAt) }}</td><td class="dim">{{ ago(t.lastUsedAt) }}</td><td><span v-if="t.revokedAt" class="tag bad">revoked</span><button v-else class="btn sm danger" @click="revoke(t)">Revoke</button></td></tr></tbody></table></div>
    </template>

    <div v-else-if="tab === 'audit' && ui.me?.role === 'OPERATOR'" class="tbl-wrap"><Empty v-if="!rows" loading />
      <table v-else-if="rows.length" class="tbl"><thead><tr><th>When</th><th>Who</th><th>Role</th><th>Action</th><th>Task</th><th>Target</th><th>Detail</th></tr></thead>
        <tbody><tr v-for="a in rows" :key="a.id" style="cursor:default"><td class="dim">{{ ago(a.createdAt) }}</td><td>{{ a.principalName ?? a.principalId }}</td><td><span class="tag">{{ a.role ?? '—' }}</span></td>
          <td>{{ a.action }}</td><td class="mono">{{ a.taskKey ?? '—' }}</td><td class="mono dim">{{ a.targetType }} {{ a.targetId }}</td><td class="mono dim ellipsis">{{ JSON.stringify(a.detail) }}</td></tr></tbody></table>
      <Empty v-else text="No audit entries." /></div>
  </div>
</template>
