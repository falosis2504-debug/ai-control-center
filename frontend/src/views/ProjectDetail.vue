<script setup lang="ts">
import { ref, onMounted, computed } from 'vue'
import { useRoute } from 'vue-router'
import { api, qs } from '../api'
import { onLive } from '../live'
import { openPanel } from '../ui'
import { ago, fmtNum, usd } from '../meta'
import TaskTable from '../components/TaskTable.vue'
import SessionTable from '../components/SessionTable.vue'
import Empty from '../components/Empty.vue'
import NewTask from '../components/NewTask.vue'

const route = useRoute()
const id = computed(() => String(route.params.id))
const p = ref<any>(null); const tasks = ref<any[] | null>(null); const sessions = ref<any[] | null>(null)
const events = ref<any[]>([]); const err = ref('')
const tab = ref<'remaining' | 'all' | 'done'>('remaining')
const adding = ref(false)
async function load() {
  try {
    p.value = await api.get('/projects/' + id.value)
    const [t, s, e] = await Promise.all([api.get('/tasks' + qs({ projectId: p.value.id })), api.get('/sessions' + qs({ projectId: p.value.id, limit: 50 })),
      api.get('/events' + qs({ projectId: p.value.id, limit: 30 }))])
    tasks.value = t; sessions.value = s; events.value = e
  } catch (x: any) { err.value = x.message }
}
onMounted(load)
onLive(load, m => !p.value || m.projectId === p.value.id)
const shown = computed(() => !tasks.value ? null : tasks.value.filter(t => tab.value === 'all' ? true : tab.value === 'done' ? t.status === 'DONE' : !['DONE', 'CANCELLED'].includes(t.status)))
const activeSessions = computed(() => sessions.value?.filter(s => s.status !== 'ENDED') ?? null)
</script>
<template>
  <div class="page">
    <div v-if="err" class="banner bad">{{ err }}</div>
    <Empty v-else-if="!p" loading :rows="6" />
    <template v-else>
      <div class="page-h">
        <router-link to="/projects" class="dim">Projects /</router-link>
        <h1>{{ p.key }} · {{ p.name }}</h1><span class="tag">{{ p.status }}</span><span v-if="p.phase" class="tag">{{ p.phase }}</span>
        <span class="grow" /><button class="btn primary" @click="adding = !adding">+ Task</button>
      </div>
      <p v-if="p.goal" class="muted" style="margin:-4px 0 10px">{{ p.goal }}</p>
      <div class="kpis">
        <div class="kpi"><div class="v">{{ p.taskTotal ? Math.floor(p.taskDone * 100 / p.taskTotal) : 0 }}%</div><div class="l">완료율 ({{ p.taskDone }}/{{ p.taskTotal }} tasks)</div></div>
        <div class="kpi"><div class="v">{{ p.taskRemaining }}</div><div class="l">잔여 작업</div></div>
        <div class="kpi"><div class="v">{{ p.taskRunning }}</div><div class="l">실행 중</div></div>
        <div class="kpi" :class="{ alert: p.taskBlocked }"><div class="v">{{ p.taskBlocked }}</div><div class="l">차단 · 실패</div></div>
        <div class="kpi" :class="{ warn: p.approvalsPending }"><div class="v">{{ p.approvalsPending }}</div><div class="l">승인 대기</div></div>
        <div class="kpi"><div class="v">{{ p.agentsActive }}<span class="dim" style="font-size:13px"> / {{ p.sessionsActive }}</span></div><div class="l">AI / 활성 세션</div></div>
        <div class="kpi" :class="{ warn: p.conflictsOpen }"><div class="v">{{ p.conflictsOpen }}</div><div class="l">충돌</div></div>
        <div class="kpi"><div class="v">{{ fmtNum(p.tokensTotal) }}</div><div class="l">토큰 · {{ usd(p.costUsd) }}</div></div>
      </div>
      <NewTask v-if="adding" :project-id="p.id" @done="adding = false; load()" />

      <section v-if="p.milestones?.length" class="section"><h2>Milestones</h2>
        <div class="row wrap"><span v-for="m in p.milestones" :key="m.id" class="tag" style="height:24px">{{ m.name }} · {{ m.taskDone }}/{{ m.taskTotal }} <span v-if="m.dueDate" class="dim">&nbsp;due {{ m.dueDate }}</span></span></div></section>

      <section class="section">
        <h2>Tasks</h2>
        <div class="tabs" role="tablist">
          <button v-for="t in (['remaining', 'all', 'done'] as const)" :key="t" role="tab" :aria-selected="tab === t" @click="tab = t">{{ { remaining: '잔여', all: '전체', done: '완료' }[t] }}</button>
        </div>
        <TaskTable :rows="shown" />
      </section>

      <section class="section"><h2>Agent · Session · Task mapping</h2><SessionTable :rows="activeSessions" empty="No active sessions in this project." /></section>

      <section class="section"><h2>Recent changes</h2>
        <div class="card"><ul class="dp-list" style="padding:4px 10px;font-size:12px">
          <li v-for="e in events" :key="e.seq" style="cursor:pointer" @click="openPanel({ type: 'event', id: String(e.seq), data: e })">
            <span class="dim num" style="width:62px">{{ ago(e.receivedAt) }}</span><span class="grow">{{ e.eventType }} <span class="dim">{{ e.taskKey ?? '' }} {{ e.agentName ?? '' }}</span></span></li>
          <li v-if="!events.length" class="dim">No events.</li></ul></div>
      </section>
    </template>
  </div>
</template>
