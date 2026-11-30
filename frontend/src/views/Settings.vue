<script setup lang="ts">
import { ref, onMounted, watch } from 'vue'
import { useRoute, useRouter } from 'vue-router'
import { api } from '../api'
import { ui, toast } from '../ui'
import { ago } from '../meta'
import Status from '../components/Status.vue'
import Empty from '../components/Empty.vue'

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
  else { settings.value = await api.get('/settings'); rows.value = [] }
}
onMounted(load)
watch(tab, () => { router.replace({ query: { tab: tab.value } }); load() })
async function issue() {
  try { issued.value = await api.post('/tokens', { ...tf.value, projectId: tf.value.projectId || null }); load() } catch (e: any) { toast(e.code + ': ' + e.message, 'bad') }
}
async function revoke(t: any) { if (confirm('Revoke token ' + t.tokenPrefix + '…? Agents using it will lose access.')) { await api.del('/tokens/' + t.id); load() } }
async function saveSetting(k: string, v: string) { try { settings.value = await api.put('/settings/' + encodeURIComponent(k), { value: v }); toast('Saved ' + k) } catch (e: any) { toast(e.message, 'bad') } }
async function addSkill() { try { await api.post('/skills', skf.value); skf.value = { name: '', description: '', location: '', providerScope: '*' }; load() } catch (e: any) { toast(e.message, 'bad') } }
const tabs = { providers: 'Provider 관리', skills: 'Skill Registry', settings: '실행 환경 · 정책', tokens: '보안 · 토큰', audit: '감사 로그' } as Record<string, string>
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

    <template v-else-if="tab === 'skills'">
      <form v-if="ui.me?.role !== 'VIEWER'" class="row wrap" style="margin-bottom:10px" @submit.prevent="addSkill">
        <input v-model="skf.name" class="input" placeholder="skill name" required aria-label="Skill name" /><input v-model="skf.description" class="input grow" placeholder="description" aria-label="Description" />
        <input v-model="skf.location" class="input mono" placeholder="path to SKILL.md" aria-label="Location" /><input v-model="skf.providerScope" class="input" style="width:110px" aria-label="Provider scope" /><button class="btn">Register</button>
      </form>
      <div class="tbl-wrap" tabindex="0" role="region" aria-label="Table"><Empty v-if="!rows" loading />
        <table v-else-if="rows.length" class="tbl"><thead><tr><th>Skill</th><th>Scope</th><th style="width:40%">Description</th><th>Location</th><th>Executions</th><th>Last used</th></tr></thead>
          <tbody><tr v-for="s in rows" :key="s.id"><td class="mono">{{ s.name }}</td><td>{{ s.providerScope }}</td><td class="ellipsis">{{ s.description }}</td><td class="mono dim ellipsis">{{ s.location }}</td><td class="num">{{ s.executions }}</td><td class="dim">{{ ago(s.lastUsedAt) }}</td></tr></tbody></table>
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
      <table v-else-if="rows.length" class="tbl"><thead><tr><th>When</th><th>Principal</th><th>Action</th><th>Target</th><th>Detail</th></tr></thead>
        <tbody><tr v-for="a in rows" :key="a.id"><td class="dim">{{ ago(a.createdAt) }}</td><td class="mono">{{ a.principalId }}</td><td>{{ a.action }}</td><td class="mono">{{ a.targetType }} {{ a.targetId }}</td><td class="mono dim ellipsis">{{ JSON.stringify(a.detail) }}</td></tr></tbody></table>
      <Empty v-else text="No audit entries." /></div>
  </div>
</template>
