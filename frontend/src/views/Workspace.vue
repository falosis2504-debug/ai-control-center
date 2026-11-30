<script setup lang="ts">
import { codeLabel } from '../meta'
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
  try { await api.post('/contexts', { ...f.value, projectId: f.value.scope === 'GLOBAL' ? null : projectId.value }); toast('저장했습니다.'); composing.value = false; load() }
  catch (e: any) { toast(e.code + ': ' + e.message + (e.details?.currentVersion ? ' (open the entry to edit v' + e.details.currentVersion + ')' : ''), 'bad') }
}
async function saveDecision() {
  try { await api.post('/decisions', { ...df.value, projectId: projectId.value }); toast('결정을 기록했습니다.'); composing.value = false; load() }
  catch (e: any) { toast(e.code + ': ' + e.message, 'bad') }
}
async function setDecision(d: any, status: string) { await api.post(`/decisions/${d.id}/status`, { status }); load() }
const tabs = { context: '공유 컨텍스트', decisions: '주요 의사결정', handoffs: '인수인계', requests: 'AI 간 업무 요청', artifacts: '산출물' } as Record<string, string>
</script>
<template>
  <div class="page">
    <div class="page-h"><h1>공유 작업공간</h1>
      <select v-model="projectId" class="input" aria-label="프로젝트"><option value="">전체 프로젝트</option><option v-for="p in projects" :key="p.id" :value="p.id">{{ p.key }} · {{ p.name }}</option></select>
      <span class="grow" />
      <button v-if="(tab === 'context' || tab === 'decisions') && ui.me?.role !== 'VIEWER'" class="btn primary" :disabled="!projectId && tab === 'decisions'" @click="composing = !composing">+ {{ tab === 'context' ? '항목' : '결정' }}</button>
    </div>
    <div class="tabs" role="tablist"><button v-for="(l, k) in tabs" :key="k" role="tab" :aria-selected="tab === k" @click="tab = String(k)">{{ l }}</button></div>

    <form v-if="composing && tab === 'context'" class="card card-pad grid" style="grid-template-columns: repeat(3, auto) 1fr; margin-bottom:12px" @submit.prevent="saveContext">
      <select v-model="f.scope" class="input" aria-label="적용 범위"><option value="PROJECT">프로젝트</option><option value="GLOBAL">전역</option></select>
      <select v-model="f.kind" class="input" aria-label="유형"><option v-for="k in ['NOTE','GOAL','REQUIREMENT','CONVENTION','PLAN','API_SPEC','SCHEMA','INTERFACE','ERROR','SOLUTION','FEEDBACK','REQUEST']" :key="k" :value="k">{{ codeLabel(k) }}</option></select>
      <label class="row"><input v-model="f.pinned" type="checkbox" /> 고정 (항상 에이전트에 전달)</label>
      <input v-model="f.title" class="input" placeholder="제목 (같은 제목의 항목을 갱신)" required aria-label="제목" />
      <textarea v-model="f.body" class="input" rows="5" style="grid-column: 1 / -1" placeholder="본문 (마크다운, 비밀 값 자동 가림)" required aria-label="본문" />
      <div class="row" style="grid-column: 1 / -1"><span class="dim" v-if="!projectId && f.scope === 'PROJECT'">프로젝트를 먼저 선택하세요.</span><span class="grow" /><button class="btn primary" :disabled="!projectId && f.scope === 'PROJECT'">저장</button></div>
    </form>
    <form v-if="composing && tab === 'decisions'" class="card card-pad grid" style="margin-bottom:12px" @submit.prevent="saveDecision">
      <input v-model="df.title" class="input" placeholder="결정 제목" required aria-label="결정 제목" />
      <textarea v-model="df.context" class="input" rows="2" placeholder="배경" aria-label="배경" />
      <textarea v-model="df.decision" class="input" rows="2" placeholder="결정" required aria-label="결정" />
      <textarea v-model="df.consequences" class="input" rows="2" placeholder="영향" aria-label="영향" />
      <div class="row"><span class="grow" /><button class="btn primary">결정 기록</button></div>
    </form>

    <div v-if="tab === 'context'" class="row" style="margin-bottom:8px">
      <input v-model="q" class="input" placeholder="컨텍스트 검색" aria-label="컨텍스트 검색" />
      <select v-model="kind" class="input" aria-label="유형"><option value="">모든 유형</option><option v-for="k in ['GOAL','REQUIREMENT','CONVENTION','PLAN','API_SPEC','SCHEMA','INTERFACE','ERROR','SOLUTION','FEEDBACK','REQUEST','NOTE']" :key="k" :value="k">{{ codeLabel(k) }}</option></select>
    </div>

    <div class="tbl-wrap">
      <Empty v-if="!rows" loading />
      <template v-else-if="rows.length">
        <table v-if="tab === 'context' || tab === 'requests'" class="tbl">
          <thead><tr><th>적용 범위</th><th>유형</th><th style="width:40%">제목</th><th>프로젝트 / 작업</th><th>작성자</th><th>버전</th><th>표시</th><th>수정 일시</th></tr></thead>
          <tbody><tr v-for="c in rows" :key="c.id" tabindex="0" @click="openPanel({ type: 'context', id: c.id })" @keydown.enter="openPanel({ type: 'context', id: c.id })">
            <td><span class="tag">{{ codeLabel(c.scope) }}</span></td><td><span class="tag">{{ codeLabel(c.kind) }}</span></td><td class="ellipsis" :title="c.excerpt">{{ c.pinned ? '📌 ' : '' }}{{ c.title }}</td>
            <td class="dim">{{ c.projectKey ?? 'global' }} {{ c.taskKey ?? '' }}</td>
            <td><span class="tag" :class="c.trust === 'AGENT' ? 'warn' : ''">{{ c.trust === 'AGENT' ? '⚙ 에이전트' : '👤 사람' }}</span></td>
            <td class="num">v{{ c.currentVersion }}</td><td><span v-for="fl in c.riskFlags" :key="fl" class="tag bad">{{ fl }}</span></td><td class="dim">{{ ago(c.updatedAt) }}</td></tr></tbody>
        </table>
        <table v-else-if="tab === 'decisions'" class="tbl">
          <thead><tr><th>#</th><th>프로젝트</th><th style="width:35%">결정</th><th>상태</th><th>작업</th><th>작성자</th><th>일시</th><th></th></tr></thead>
          <tbody><tr v-for="d in rows" :key="d.id">
            <td class="mono">ADR-{{ d.number }}</td><td>{{ d.projectKey }}</td><td class="wrap" style="white-space:normal;padding:6px 10px"><b>{{ d.title }}</b><div class="muted">{{ d.decision }}</div></td>
            <td><span class="tag" :class="d.status === 'PROPOSED' ? 'warn' : ''">{{ codeLabel(d.status) }}</span></td><td class="mono">{{ d.taskKey ?? '—' }}</td>
            <td>{{ d.authorType === 'AGENT' ? '⚙ 에이전트' : '👤 사람' }}</td><td class="dim">{{ ago(d.createdAt) }}</td>
            <td><template v-if="d.status === 'PROPOSED' && ui.me?.role === 'OPERATOR'"><button class="btn sm" @click="setDecision(d, 'ACCEPTED')">수락</button> <button class="btn sm" @click="setDecision(d, 'REJECTED')">반려</button></template></td></tr></tbody>
        </table>
        <table v-else-if="tab === 'handoffs'" class="tbl">
          <thead><tr><th>상태</th><th>작업</th><th style="width:35%">제목</th><th>보낸 사람</th><th>받는 사람</th><th>잔여</th><th>등록 일시</th><th>수락 일시</th></tr></thead>
          <tbody><tr v-for="h in rows" :key="h.id" tabindex="0" @click="openPanel({ type: 'handoff', id: h.id })" @keydown.enter="openPanel({ type: 'handoff', id: h.id })">
            <td><span class="tag" :class="h.status === 'OPEN' ? 'warn' : ''">{{ codeLabel(h.status) }}</span></td><td class="mono">{{ h.taskKey }}</td><td class="ellipsis">{{ h.taskTitle }}</td>
            <td>{{ h.fromAgentName ?? '—' }}</td><td>{{ h.toAgentName ?? 'any' }}</td><td class="num">{{ h.package?.remaining?.length ?? 0 }}</td><td class="dim">{{ ago(h.createdAt) }}</td><td class="dim">{{ ago(h.acceptedAt) }}</td></tr></tbody>
        </table>
        <table v-else class="tbl">
          <thead><tr><th>유형</th><th style="width:35%">이름</th><th>프로젝트</th><th>작업</th><th>참조</th><th>요약</th><th>등록 일시</th></tr></thead>
          <tbody><tr v-for="a in rows" :key="a.id">
            <td><span class="tag">{{ codeLabel(a.kind) }}</span></td><td class="ellipsis">{{ a.name }}</td><td>{{ a.projectKey }}</td><td class="mono">{{ a.taskKey ?? '—' }}</td>
            <td class="mono ellipsis"><a v-if="a.uri && /^https?:/.test(a.uri)" :href="a.uri" target="_blank" rel="noopener">{{ a.uri }}</a><span v-else>{{ a.uri ?? a.sha ?? '—' }}</span></td>
            <td class="ellipsis dim">{{ a.summary }}</td><td class="dim">{{ ago(a.createdAt) }}</td></tr></tbody>
        </table>
      </template>
      <Empty v-else text="공유한 내용이 없습니다." />
    </div>
  </div>
</template>
