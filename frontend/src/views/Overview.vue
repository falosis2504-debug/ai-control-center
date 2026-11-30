<script setup lang="ts">
import { ref, onMounted, computed } from 'vue'
import { useRouter } from 'vue-router'
import { api } from '../api'
import { onLive } from '../live'
import { openPanel } from '../ui'
import { ago, money, fmtNum } from '../meta'
import Status from '../components/Status.vue'
import Empty from '../components/Empty.vue'
import TaskTable from '../components/TaskTable.vue'

const o = ref<any>(null); const err = ref('')
const router = useRouter()
async function load() { try { o.value = await api.get('/overview'); err.value = '' } catch (e: any) { err.value = e.message } }
onMounted(load)
onLive(load)
const pct = (p: any) => p.taskTotal ? Math.floor(p.taskDone * 100 / p.taskTotal) : 0
const overBudget = computed(() => (o.value?.projects ?? []).filter((p: any) => p.budget?.configured && p.budget.state !== 'OK'))
void fmtNum
</script>
<template>
  <div class="page">
    <div class="page-h"><h1>종합 현황 <span class="dim" style="font-weight:400">Overview</span></h1></div>
    <div v-if="err" class="banner bad">Cannot load overview: {{ err }}</div>

    <!-- 1. what needs me (first 5 seconds) -->
    <div v-if="o && (o.counts.approvalsPending || o.counts.tasksWaiting || o.counts.tasksOrphaned || o.counts.conflictsOpen || o.counts.tasksReview || overBudget.length)" class="banner warn" role="status">
      <b>Needs attention:</b>
      <router-link v-if="o.counts.tasksReview" to="/tasks?status=REVIEW">{{ o.counts.tasksReview }} awaiting review</router-link>
      <router-link v-for="p in overBudget" :key="p.id" :to="'/projects/' + p.key">{{ p.key }} budget {{ p.budget.state.toLowerCase() }} ({{ p.budget.usedPct }}%)</router-link>
      <router-link v-if="o.counts.approvalsPending" to="/actions">{{ o.counts.approvalsPending }} approval(s) waiting</router-link>
      <router-link v-if="o.counts.tasksOrphaned" to="/actions">{{ o.counts.tasksOrphaned }} orphaned task(s)</router-link>
      <router-link v-if="o.counts.conflictsOpen" to="/observability?tab=conflicts">{{ o.counts.conflictsOpen }} conflict(s)</router-link>
    </div>

    <div class="kpis" v-if="o">
      <button class="kpi" @click="router.push('/projects')"><div class="v">{{ o.counts.projectsActive }}<span class="dim" style="font-size:13px">/{{ o.counts.projectsTotal }}</span></div><div class="l">활성 / 전체 프로젝트</div></button>
      <button class="kpi" @click="router.push('/agents')"><div class="v">{{ o.counts.agentsRunning }}</div><div class="l">실행 중인 AI</div></button>
      <button class="kpi" :class="{ warn: o.counts.sessionsDegraded }" @click="router.push('/agents')"><div class="v">{{ o.counts.sessionsActive }}<span v-if="o.counts.sessionsDegraded" style="font-size:12px"> ({{ o.counts.sessionsDegraded }} ◐)</span></div><div class="l">활성 세션 <span v-if="o.counts.sessionsDegraded">· 신호 지연</span></div></button>
      <button class="kpi" @click="router.push('/tasks?status=RUNNING')"><div class="v">{{ o.counts.tasksRunning }}</div><div class="l">실행 중인 작업</div></button>
      <button class="kpi" @click="router.push('/tasks?remaining=true')"><div class="v">{{ o.counts.tasksRemaining }}</div><div class="l">잔여 작업</div></button>
      <button class="kpi" :class="{ alert: o.counts.tasksFailed + o.counts.tasksBlocked }" @click="router.push('/tasks?status=BLOCKED,FAILED')"><div class="v">{{ o.counts.tasksFailed + o.counts.tasksBlocked }}</div><div class="l">실패 · 차단</div></button>
      <button class="kpi" @click="router.push('/tasks?status=VERIFYING')"><div class="v">{{ o.counts.tasksVerifying }}</div><div class="l">검증 중</div></button>
      <button class="kpi" :class="{ warn: o.counts.tasksReview }" @click="router.push('/tasks?status=REVIEW')"><div class="v">{{ o.counts.tasksReview }}</div><div class="l">검토 대기</div></button>
      <button class="kpi" :class="{ warn: o.counts.approvalsPending }" @click="router.push('/actions')"><div class="v">{{ o.counts.approvalsPending }}</div><div class="l">승인 대기</div></button>
      <button class="kpi" :class="{ warn: o.counts.humanTasksOpen }" @click="router.push('/actions')"><div class="v">{{ o.counts.humanTasksOpen }}</div><div class="l">사람 담당 작업</div></button>
    </div>
    <div v-else class="kpis"><div v-for="i in 8" :key="i" class="kpi"><div class="sk" style="height:22px;width:40%" /><div class="sk" style="margin-top:6px;width:70%" /></div></div>

    <div class="grid ov-grid">
      <section class="section">
        <h2>프로젝트별 현재 작업</h2>
        <div class="tbl-wrap">
          <Empty v-if="!o" loading />
          <table v-else-if="o.projects.length" class="tbl">
            <thead><tr><th>Project</th><th>Done</th><th title="running / blocked / verifying / review">▶ ■ ◔ ◎</th><th style="width:42%">Now</th><th>Budget</th><th>Updated</th></tr></thead>
            <tbody>
              <tr v-for="p in o.projects" :key="p.id" tabindex="0" @click="router.push('/projects/' + p.key)" @keydown.enter="router.push('/projects/' + p.key)">
                <td><b>{{ p.key }}</b> <span class="dim">{{ p.name }}</span></td>
                <td class="num"><span class="prog"><span class="bar"><i :style="{ width: pct(p) + '%' }" /></span>{{ p.taskDone }}/{{ p.taskTotal }}</span></td>
                <td class="num" :title="`${p.taskRunning} running, ${p.taskBlocked} blocked, ${p.taskVerifying} verifying, ${p.taskReview} awaiting review`">
                  {{ p.taskRunning }} · <span :class="{ bad: p.taskBlocked }">{{ p.taskBlocked }}</span> · {{ p.taskVerifying }} · <b v-if="p.taskReview">{{ p.taskReview }}</b><span v-else>0</span></td>
                <td class="ellipsis wrap" style="white-space:normal;max-width:240px">
                  <div v-for="t in (p.currentTasks ?? []).slice(0, 3)" :key="t.id" class="row" style="height:24px">
                    <Status :value="t.status" /><a href="#" class="mono" @click.stop.prevent="openPanel({ type: 'task', id: t.id })">{{ t.key }}</a><span class="ellipsis grow">{{ t.title }}</span><span class="dim">{{ t.assignee ?? '' }}</span>
                  </div>
                  <span v-if="!p.currentTasks" class="dim">idle</span>
                </td>
                <td><template v-if="p.budget?.configured"><span class="tag" :class="p.budget.state === 'EXCEEDED' ? 'bad' : p.budget.state === 'WARNING' ? 'warn' : ''">{{ p.budget.usedPct }}% of {{ money(p.budget.amount, p.budget.currency) }}</span></template>
                  <span v-else class="dim" title="No budget in the project policy">—</span></td>
                <td class="dim">{{ ago(p.lastEventAt) }}</td>
              </tr>
            </tbody>
          </table>
          <Empty v-else>No active projects. Create one under <router-link to="/projects">Projects</router-link>.</Empty>
        </div>

        <h2 style="margin-top:18px">실행 중인 AI 작업 <span class="dim" style="text-transform:none;letter-spacing:0">(attempts · control · cost)</span></h2>
        <div class="tbl-wrap">
          <table v-if="o?.runningRuns.length" class="tbl">
            <thead><tr><th>Task</th><th>Agent</th><th>Control</th><th>Signal</th><th>Running</th><th>Cost</th><th>Stop</th></tr></thead>
            <tbody><tr v-for="r in o.runningRuns" :key="r.id" tabindex="0" @click="openPanel({ type: 'task', id: r.taskId })" @keydown.enter="openPanel({ type: 'task', id: r.taskId })">
              <td style="max-width:240px" :title="r.title"><span class="mono">{{ r.taskKey }}</span> {{ r.title }} <span class="dim">#{{ r.attemptNo }}</span></td>
              <td style="max-width:170px" :title="r.model">{{ r.agentName }}</td>
              <td><Status kind="control" :value="r.controlLevel" /></td>
              <td><Status v-if="r.liveness" kind="liveness" :value="r.liveness" /><span class="dim"> {{ ago(r.lastHeartbeatAt ?? r.lastActivityAt) }}</span></td>
              <td class="dim">{{ ago(r.startedAt).replace(' ago', '') }} · {{ r.toolCalls }} tools</td>
              <td class="num">{{ money(r.costAmount, r.currency) }}<span v-if="r.unpricedRecords" class="tag warn" title="usage without a price">?</span></td>
              <td><span v-if="r.cancelRequestedAt" class="tag warn" :title="r.cancelReason">⏹ requested</span><span v-else class="dim">—</span></td>
            </tr></tbody>
          </table>
          <Empty v-else :loading="!o" text="No AI attempt is running." />
        </div>

        <h2 style="margin-top:18px">다음 실행 예정 <span class="dim" style="text-transform:none;letter-spacing:0">(ready, dependencies met)</span></h2>
        <TaskTable :rows="o ? o.nextUp : null" show-project empty="Nothing ready to start." />
      </section>

      <section class="section">
        <h2>개입 필요</h2>
        <div class="card">
          <Empty v-if="!o" loading :rows="3" />
          <ul v-else-if="o.attention.length" class="dp-list" style="padding:4px 10px">
            <li v-for="t in o.attention" :key="t.id" style="cursor:pointer" @click="openPanel({ type: 'task', id: t.id })">
              <Status :value="t.status" /><span class="mono">{{ t.key }}</span><span class="grow ellipsis" :title="t.blocker">{{ t.title }}</span>
            </li>
          </ul>
          <Empty v-else text="Nothing blocked or waiting." />
        </div>
        <h2 style="margin-top:18px">검토 부하 <span class="dim" style="text-transform:none;letter-spacing:0">(limit {{ o?.reviewQueueLimit }} per reviewer)</span></h2>
        <div class="card">
          <ul v-if="o?.reviewLoad.length" class="dp-list" style="padding:4px 10px">
            <li v-for="r in o.reviewLoad" :key="r.reviewer"><span class="grow">{{ r.reviewer }} <span v-if="r.reviewerStatus && r.reviewerStatus !== 'UNSET'" class="tag">{{ r.reviewerStatus.toLowerCase() }}</span></span>
              <span class="tag" :class="r.queue > o.reviewQueueLimit ? 'bad' : ''">{{ r.queue }} waiting</span><span class="dim">oldest {{ ago(r.oldest) }}</span></li>
          </ul>
          <Empty v-else :loading="!o" text="Nothing awaiting review." :rows="2" />
        </div>
        <h2 style="margin-top:18px">최근 검증</h2>
        <div class="card">
          <ul v-if="o?.recentVerifications.length" class="dp-list" style="padding:4px 10px">
            <li v-for="v in o.recentVerifications" :key="v.id" style="cursor:pointer" @click="openPanel({ type: 'task', id: v.taskId })">
              <Status kind="verification" :value="v.status" /><span class="mono">{{ v.taskKey }}</span><b>{{ v.kind }}</b><span class="grow ellipsis dim">{{ v.summary }}</span>
              <Status kind="provenance" :value="v.provenance" /></li>
          </ul>
          <Empty v-else :loading="!o" text="No verification results yet." :rows="2" />
        </div>
        <h2 style="margin-top:18px">최근 완료</h2>
        <div class="card">
          <ul v-if="o?.recentCompleted.length" class="dp-list" style="padding:4px 10px">
            <li v-for="t in o.recentCompleted" :key="t.id" style="cursor:pointer" @click="openPanel({ type: 'task', id: t.id })">
              <span class="mono">{{ t.key }}</span><span class="grow ellipsis">{{ t.title }}</span><span class="dim">{{ ago(t.completedAt) }}</span></li>
          </ul>
          <Empty v-else :loading="!o" text="No completed tasks yet." :rows="3" />
        </div>
        <h2 style="margin-top:18px">최근 활동 <router-link to="/observability" class="dim" style="text-transform:none;letter-spacing:0">timeline →</router-link></h2>
        <div class="card">
          <ul v-if="o" class="dp-list" style="padding:4px 10px;font-size:12px">
            <li v-for="e in o.recentEvents.slice(0, 14)" :key="e.seq" style="cursor:pointer" @click="openPanel({ type: 'event', id: String(e.seq), data: e })">
              <span class="dim num" style="width:58px">{{ ago(e.receivedAt) }}</span><span class="grow ellipsis">{{ e.eventType }} <span class="dim">{{ e.taskKey ?? e.projectKey ?? '' }} {{ e.agentName ?? '' }}</span></span>
            </li>
          </ul>
          <Empty v-else loading :rows="5" />
        </div>
      </section>
    </div>
  </div>
</template>
<style>
.ov-grid { grid-template-columns: minmax(0, 2.1fr) minmax(280px, 1fr); }
.ov-grid > * { min-width: 0; }
@media (max-width: 1200px) { .ov-grid { grid-template-columns: minmax(0, 1fr); } }
</style>
