<script setup lang="ts">
import { codeLabel } from '../meta'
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
async function settle() { try { await api.post('/usage/settlements', { ...sf.value, projectId: sf.value.projectId || projectId.value || null }); toast('정산을 기록했습니다.'); load() } catch (e: any) { toast(e.code + ': ' + e.message, 'bad') } }
const maxDay = computed(() => Math.max(1, ...(usage.value?.byDay ?? []).map((d: any) => d.tokens)))
const tabs = { timeline: '이벤트 타임라인', logs: '실행 로그', errors: '오류 및 장애', conflicts: '충돌', usage: '토큰 및 비용' } as Record<string, string>
</script>
<template>
  <div class="page">
    <div class="page-h"><h1>운영 모니터링</h1>
      <select v-model="projectId" class="input" aria-label="프로젝트"><option value="">전체 프로젝트</option><option v-for="p in projects" :key="p.id" :value="p.id">{{ p.key }}</option></select>
    </div>
    <div class="tabs" role="tablist"><button v-for="(l, k) in tabs" :key="k" role="tab" :aria-selected="tab === k" @click="tab = String(k)">{{ l }}</button></div>

    <template v-if="tab === 'timeline' || tab === 'errors'">
      <div v-if="tab === 'timeline'" class="row" style="margin-bottom:8px">
        <select v-model="type" class="input" aria-label="이벤트 유형"><option value="">전체 이벤트</option><option v-for="t in ['task', 'session', 'agent', 'approval', 'handoff', 'context', 'conflict', 'skill', 'artifact', 'file']" :key="t" :value="t">{{ t }}.*</option></select>
        <label class="row"><input v-model="paused" type="checkbox" /> 실시간 갱신 일시정지</label>
        <span class="dim">출처 구분 · ◉ 실측 · ◌ 자기보고 · △ 추정</span>
      </div>
      <div class="tbl-wrap">
        <Empty v-if="!rows" loading />
        <table v-else-if="rows.length" class="tbl">
          <thead><tr><th>#</th><th>발생 일시</th><th>이벤트</th><th>출처</th><th>프로젝트</th><th>작업</th><th>에이전트</th><th style="width:30%">이벤트 데이터</th><th>출처</th></tr></thead>
          <tbody><tr v-for="e in rows" :key="e.seq" tabindex="0" @click="openPanel({ type: 'event', id: String(e.seq), data: e })" @keydown.enter="openPanel({ type: 'event', id: String(e.seq), data: e })">
            <td class="mono dim">{{ e.seq }}</td><td class="dim" :title="'수신 ' + dt(e.receivedAt)">{{ dt(e.occurredAt) }}</td><td><span class="mono">{{ e.eventType }}</span></td>
            <td><Status kind="provenance" :value="e.provenance" /></td><td>{{ e.projectKey ?? '—' }}</td><td class="mono">{{ e.taskKey ?? '—' }}</td><td>{{ e.agentName ?? '—' }}</td>
            <td class="mono dim ellipsis">{{ JSON.stringify(e.payload) }}</td><td class="dim">{{ e.source }}</td></tr></tbody>
        </table>
        <Empty v-else :text="tab === 'errors' ? '오류·연결 끊김·충돌 기록이 없습니다.' : '이벤트가 없습니다.'" />
      </div>
    </template>

    <div v-else-if="tab === 'logs'" class="tbl-wrap">
      <Empty v-if="!rows" loading />
      <table v-else-if="rows.length" class="tbl">
        <thead><tr><th>시각</th><th>수준</th><th>프로젝트</th><th>에이전트</th><th>분류</th><th style="width:50%">메시지</th></tr></thead>
        <tbody><tr v-for="l in rows" :key="l.id" tabindex="0" @click="l.sessionId && openPanel({ type: 'session', id: l.sessionId })">
          <td class="dim">{{ dt(l.createdAt) }}</td><td><span class="tag" :class="l.level === 'WARN' ? 'warn' : l.level === 'ERROR' ? 'bad' : ''">{{ codeLabel(l.level) }}</span></td>
          <td>{{ l.projectKey ?? '—' }}</td><td>{{ l.agentName ?? '—' }}</td><td class="dim">{{ l.category }}</td><td class="mono ellipsis" :title="l.message">{{ l.message }}</td></tr></tbody>
      </table>
      <Empty v-else text="실행 로그가 없습니다. 훅이나 래퍼가 도구 호출을 기록하면 표시됩니다." />
    </div>

    <div v-else-if="tab === 'conflicts'" class="tbl-wrap">
      <Empty v-if="!rows" loading />
      <table v-else-if="rows.length" class="tbl">
        <thead><tr><th>상태</th><th>유형</th><th>대상</th><th>프로젝트</th><th style="width:40%">상세 내용</th><th>탐지 일시</th><th>처리 일시</th></tr></thead>
        <tbody><tr v-for="c in rows" :key="c.id"><td><span class="tag" :class="c.status === 'OPEN' ? 'warn' : ''">{{ codeLabel(c.status) }}</span></td><td>{{ codeLabel(c.kind) }}</td><td class="mono">{{ c.subject }}</td>
          <td>{{ c.projectKey }}</td><td class="mono dim ellipsis" :title="JSON.stringify(c.detail)">{{ JSON.stringify(c.detail) }}</td><td class="dim">{{ ago(c.createdAt) }}</td><td class="dim">{{ ago(c.resolvedAt) }}</td></tr></tbody>
      </table>
      <Empty v-else text="탐지된 충돌이 없습니다." />
    </div>

    <div v-else>
      <div class="row" style="margin-bottom:10px"><div class="seg" role="group" aria-label="기간"><button v-for="d in [1, 7, 30, 90]" :key="d" :aria-pressed="days === d" @click="days = d">{{ d }}일</button></div>
        <span class="dim">등록된 단가로 비용을 계산합니다. 단가가 없는 사용량은 별도로 표시합니다.</span></div>
      <Empty v-if="!usage" loading />
      <template v-else>
        <div class="kpis">
          <div class="kpi"><div class="v">{{ fmtNum(usage.totals.inputTokens) }}</div><div class="l">입력 토큰</div></div>
          <div class="kpi"><div class="v">{{ fmtNum(usage.totals.outputTokens) }}</div><div class="l">출력 토큰</div></div>
          <div class="kpi"><div class="v">{{ fmtNum(usage.totals.cacheReadTokens) }}</div><div class="l">캐시 읽기</div></div>
          <div class="kpi"><div class="v">{{ fmtNum(usage.totals.cacheWriteTokens) }}</div><div class="l">캐시 쓰기</div></div>
          <div class="kpi"><div class="v">{{ usd(usage.totals.costUsd) }}</div><div class="l">비용 ({{ usage.totals.unpricedRecords }}/{{ usage.totals.records }} 가격 미등록)</div></div>
        </div>
        <section class="section"><h2>일별 토큰</h2>
          <div class="card card-pad bars" role="img" :aria-label="'일별 토큰 사용량 · ' + days + '일'">
            <div v-for="d in usage.byDay" :key="d.day" class="bcol" :title="d.day + ': ' + d.tokens + ' 토큰'"><i :style="{ height: (d.tokens * 100 / maxDay) + '%' }" /><span>{{ String(d.day).slice(5) }}</span></div>
            <Empty v-if="!usage.byDay.length" text="이 기간에 기록된 사용량이 없습니다." />
          </div></section>
        <section class="section"><h2>비용 산정 근거</h2>
          <div class="tbl-wrap" tabindex="0" role="region" aria-label="비용 산정 근거"><table class="tbl"><thead><tr><th>유형</th><th>상태</th><th>통화</th><th>기록 수</th><th>토큰</th><th>금액</th></tr></thead>
            <tbody><tr v-for="c in usage.byCostStatus" :key="c.usageKind + c.costStatus + c.currency" style="cursor:default"><td>{{ c.usageKind }}</td><td><Status kind="cost" :value="c.costStatus" /></td>
              <td>{{ c.currency ?? '—' }}</td><td class="num">{{ c.records }}</td><td class="num">{{ fmtNum(c.tokens) }}</td><td class="num">{{ c.costStatus === 'UNPRICED' ? 'unknown' : money(c.amount, c.currency) }}</td></tr></tbody></table></div>
          <h2 style="margin-top:14px">확정 비용 (공급자 청구서) <span class="dim" style="text-transform:none;letter-spacing:0">· 운영자가 입력한 청구액과 잠정 비용을 비교합니다.</span></h2>
          <div class="tbl-wrap" tabindex="0" role="region" aria-label="정산"><table v-if="usage.settlements.length" class="tbl"><thead><tr><th>공급자</th><th>기간</th><th>금액</th><th>출처</th></tr></thead>
            <tbody><tr v-for="x in usage.settlements" :key="x.id" style="cursor:default"><td>{{ x.providerId }}</td><td>{{ x.periodStart }} → {{ x.periodEnd }}</td><td class="num">{{ money(x.amount, x.currency) }}</td><td class="dim">{{ x.source }}</td></tr></tbody></table>
            <div v-else class="empty">등록된 정산 금액이 없습니다.</div></div>
          <form v-if="ui.me?.role === 'OPERATOR'" class="row wrap" style="margin-top:8px" @submit.prevent="settle">
            <input v-model="sf.provider" class="input" placeholder="공급자" required aria-label="공급자" style="width:110px" /><input v-model="sf.periodStart" class="input" placeholder="시작일 YYYY-MM-DD" required aria-label="시작일" style="width:130px" />
            <input v-model="sf.periodEnd" class="input" placeholder="종료일 YYYY-MM-DD" required aria-label="종료일" style="width:130px" /><input v-model="sf.amount" class="input num" placeholder="금액" required aria-label="금액" style="width:90px" />
            <input v-model="sf.currency" class="input" aria-label="통화" style="width:60px" /><input v-model="sf.source" class="input grow" placeholder="청구서 / 내보내기 참조" required aria-label="출처" /><button class="btn">기록</button></form>
        </section>
        <div class="grid" style="grid-template-columns: repeat(auto-fit, minmax(340px, 1fr))">
          <section class="section"><h2>책임자별</h2><div class="tbl-wrap" tabindex="0" role="region" aria-label="책임자별"><table class="tbl"><thead><tr><th>작업 책임자</th><th>토큰</th><th>비용</th></tr></thead>
            <tbody><tr v-for="o in usage.byOwner" :key="o.owner + o.currency" style="cursor:default"><td>{{ o.owner }}</td><td class="num">{{ fmtNum(o.tokens) }}</td><td class="num">{{ money(o.amount, o.currency) }}</td></tr></tbody></table></div></section>
          <section class="section"><h2>작업별</h2><div class="tbl-wrap" tabindex="0" role="region" aria-label="작업별"><table class="tbl"><thead><tr><th>작업</th><th>실행 이력</th><th>토큰</th><th>비용</th></tr></thead>
            <tbody><tr v-for="t in usage.byTask" :key="t.taskKey + t.currency" style="cursor:default"><td><span class="mono">{{ t.taskKey }}</span> <span class="dim ellipsis">{{ t.title }}</span></td><td class="num">{{ t.runs }}</td><td class="num">{{ fmtNum(t.tokens) }}</td><td class="num">{{ money(t.amount, t.currency) }}</td></tr></tbody></table></div></section>
        </div>
        <div class="grid" style="grid-template-columns: repeat(auto-fit, minmax(340px, 1fr))">
          <section class="section"><h2>공급자 / 모델별</h2><div class="tbl-wrap" tabindex="0" role="region" aria-label="표"><table class="tbl"><thead><tr><th>공급자</th><th>모델</th><th>입력</th><th>출력</th><th>캐시 읽기/쓰기</th><th>비용</th><th>출처</th></tr></thead>
            <tbody><tr v-for="m in usage.byModel" :key="m.providerId + m.model"><td>{{ m.providerId }}</td><td class="mono">{{ m.model }}</td><td class="num">{{ fmtNum(m.inputTokens) }}</td><td class="num">{{ fmtNum(m.outputTokens) }}</td>
              <td class="num">{{ fmtNum(m.cacheReadTokens) }}/{{ fmtNum(m.cacheWriteTokens) }}</td><td class="num">{{ usd(m.costUsd) }}</td><td><Status kind="provenance" :value="m.provenance" /></td></tr></tbody></table></div></section>
          <section class="section"><h2>프로젝트별</h2><div class="tbl-wrap" tabindex="0" role="region" aria-label="표"><table class="tbl"><thead><tr><th>프로젝트</th><th>토큰</th><th>비용</th></tr></thead>
            <tbody><tr v-for="p in usage.byProject" :key="p.projectKey"><td>{{ p.projectKey ?? 'unmapped' }}</td><td class="num">{{ fmtNum(p.tokens) }}</td><td class="num">{{ usd(p.costUsd) }}</td></tr></tbody></table></div></section>
          <section class="section"><h2>사용량 상위 세션</h2><div class="tbl-wrap" tabindex="0" role="region" aria-label="표"><table class="tbl"><thead><tr><th>세션</th><th>에이전트</th><th>토큰</th><th>비용</th></tr></thead>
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
