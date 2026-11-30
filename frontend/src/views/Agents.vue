<script setup lang="ts">
import { ref, onMounted, computed } from 'vue'
import { useRoute } from 'vue-router'
import { api, qs } from '../api'
import { onLive } from '../live'
import { openPanel } from '../ui'
import { ago, fmtNum, usd } from '../meta'
import SessionTable from '../components/SessionTable.vue'
import Status from '../components/Status.vue'
import Empty from '../components/Empty.vue'

const route = useRoute()
const tab = ref<string>(String(route.query.tab ?? 'sessions'))
const agents = ref<any[] | null>(null); const sessions = ref<any[] | null>(null)
const q = ref('')
async function load() {
  const [a, s] = await Promise.all([api.get('/agents'), api.get('/sessions' + qs({ active: tab.value === 'sessions' ? 'true' : '', limit: 300 }))])
  agents.value = a; sessions.value = s
}
onMounted(load)
onLive(load, m => m.eventType.startsWith('session') || m.eventType.startsWith('agent') || m.eventType.startsWith('task'))
function setTab(t: string) { tab.value = t; sessions.value = null; load() }
const filtered = computed(() => !sessions.value ? null : sessions.value.filter(s => !q.value || JSON.stringify([s.agentName, s.projectKey, s.providerId, s.gitBranch, s.currentStep]).toLowerCase().includes(q.value.toLowerCase())))
</script>
<template>
  <div class="page">
    <div class="page-h"><h1>Agents · Sessions</h1><span class="grow" /><input v-model="q" class="input" placeholder="Filter sessions" aria-label="Filter sessions" /></div>
    <div class="tabs" role="tablist">
      <button role="tab" :aria-selected="tab === 'sessions'" @click="setTab('sessions')">활성 세션</button>
      <button role="tab" :aria-selected="tab === 'history'" @click="setTab('history')">세션 실행 이력</button>
      <button role="tab" :aria-selected="tab === 'agents'" @click="setTab('agents')">AI Agent 목록</button>
    </div>
    <SessionTable v-if="tab !== 'agents'" :rows="filtered" :empty="tab === 'sessions' ? 'No active sessions. Agents appear here once hooks, `acc run`, or MCP register them.' : 'No sessions yet.'" />
    <div v-else class="tbl-wrap">
      <Empty v-if="!agents" loading />
      <table v-else-if="agents.length" class="tbl">
        <thead><tr><th>Agent</th><th>Provider</th><th>Integration</th><th>Model</th><th>Role</th><th>Host</th><th>Active / total sessions</th><th>Current tasks</th><th>Last signal</th><th>Tokens</th><th>Cost</th></tr></thead>
        <tbody>
          <tr v-for="a in agents" :key="a.id" tabindex="0" @click="openPanel({ type: 'agent', id: a.id, data: a })" @keydown.enter="openPanel({ type: 'agent', id: a.id, data: a })">
            <td><b>{{ a.name }}</b></td><td>{{ a.providerName }}</td><td><Status kind="integration" :value="a.integrationLevel" /></td><td class="dim">{{ a.model ?? '—' }}</td>
            <td class="dim">{{ a.role ?? '—' }}</td><td class="dim">{{ a.hostname ?? '—' }}</td><td class="num">{{ a.activeSessions }} / {{ a.totalSessions }}</td>
            <td class="ellipsis"><span v-for="t in (a.currentTasks ?? []).slice(0, 3)" :key="t.id" class="mono" style="margin-right:6px">{{ t.key }}</span><span v-if="!a.currentTasks" class="dim">—</span></td>
            <td class="dim">{{ ago(a.lastSignalAt) }}</td><td class="num">{{ fmtNum(a.tokensTotal) }}</td><td class="num dim">{{ usd(a.costUsd) }}</td>
          </tr>
        </tbody>
      </table>
      <Empty v-else text="No agents registered." />
    </div>
  </div>
</template>
