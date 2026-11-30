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
const error = ref('')
let generation = 0
async function sessionRows(active: boolean) {
  const rows = new Map<string, any>()
  for (let offset = 0; ; offset += 300) {
    const page = await api.get<any[]>('/sessions' + qs({ active, limit: 300, offset }))
    for (const s of page) rows.set(s.id, s)
    if (page.length < 300 || !active) return [...rows.values()]
  }
}
async function load() {
  const request = ++generation
  try {
    const [a, s] = await Promise.all([api.get('/agents'), sessionRows(tab.value === 'sessions')])
    if (request === generation) { agents.value = a; sessions.value = s; error.value = '' }
  } catch (e: any) {
    if (request === generation) error.value = '세션 조회 실패 · ' + e.message
  }
}
onMounted(load)
onLive(load, m => m.eventType.startsWith('session') || m.eventType.startsWith('agent') || m.eventType.startsWith('task'))
function setTab(t: string) { tab.value = t; sessions.value = null; load() }
const filtered = computed(() => !sessions.value ? null : sessions.value.filter(s => !q.value || JSON.stringify([s.agentName, s.hostname, s.pid, s.cwd, ...(s.tasks ?? []).map((t: any) => t.key + " " + t.title), s.projectKey, s.providerId, s.gitBranch, s.currentStep]).toLowerCase().includes(q.value.toLowerCase())))
</script>
<template>
  <div class="page">
    <div class="page-h"><h1>AI 세션</h1><span class="grow" /><input v-model="q" class="input" placeholder="세션 검색" aria-label="세션 검색" /></div>
    <div class="tabs" role="tablist">
      <button role="tab" :aria-selected="tab === 'sessions'" @click="setTab('sessions')">활성 세션</button>
      <button role="tab" :aria-selected="tab === 'history'" @click="setTab('history')">세션 실행 이력</button>
      <button role="tab" :aria-selected="tab === 'agents'" @click="setTab('agents')">에이전트 목록</button>
    </div>
    <div v-if="error" class="banner bad" role="alert">{{ error }} <button class="btn sm" @click="load">다시 조회</button></div>
    <SessionTable v-if="tab !== 'agents'" :rows="filtered" :empty="tab === 'sessions' ? '활성 세션이 없습니다. AI를 실행한 컴퓨터에서 수집기(acc collect)가 실행 중인지 확인하세요.' : '세션 이력이 없습니다.'" />
    <div v-else class="tbl-wrap">
      <Empty v-if="!agents" loading />
      <table v-else-if="agents.length" class="tbl">
        <thead><tr><th>에이전트</th><th>공급자</th><th>연동 방식</th><th>모델</th><th>역할</th><th>호스트</th><th>활성 / 전체 세션</th><th>현재 작업</th><th>마지막 신호</th><th>토큰</th><th>비용</th></tr></thead>
        <tbody>
          <tr v-for="a in agents" :key="a.id" tabindex="0" @click="openPanel({ type: 'agent', id: a.id, data: a })" @keydown.enter="openPanel({ type: 'agent', id: a.id, data: a })">
            <td><b>{{ a.name }}</b></td><td>{{ a.providerName }}</td><td><Status kind="integration" :value="a.integrationLevel" /></td><td class="dim">{{ a.model ?? '—' }}</td>
            <td class="dim">{{ a.role ?? '—' }}</td><td class="dim">{{ a.hostname ?? '—' }}</td><td class="num">{{ a.activeSessions }} / {{ a.totalSessions }}</td>
            <td class="ellipsis"><span v-for="t in (a.currentTasks ?? []).slice(0, 3)" :key="t.id" class="mono" style="margin-right:6px">{{ t.key }}</span><span v-if="!a.currentTasks" class="dim">—</span></td>
            <td class="dim">{{ ago(a.lastSignalAt) }}</td><td class="num">{{ fmtNum(a.tokensTotal) }}</td><td class="num dim">{{ usd(a.costUsd) }}</td>
          </tr>
        </tbody>
      </table>
      <Empty v-else text="등록된 에이전트가 없습니다." />
    </div>
  </div>
</template>
