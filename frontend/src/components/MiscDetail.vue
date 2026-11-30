<script setup lang="ts">
import { codeLabel } from '../meta'
import { ref, onMounted, computed } from 'vue'
import { api } from '../api'
import { onLive } from '../live'
import { ui, openPanel, toast } from '../ui'
import { ago, dt } from '../meta'
import Status from './Status.vue'
import Empty from './Empty.vue'

const props = defineProps<{ id: string }>()
const type = computed(() => ui.panel?.type)
const d = ref<any>(null); const err = ref(''); const note = ref(''); const option = ref(''); const busy = ref(false)
const ver = ref<any>(null)
async function load() {
  try {
    if (type.value === 'event' || type.value === 'agent') { d.value = ui.panel?.data; return }
    const path = type.value === 'approval' ? '/approvals/' : type.value === 'context' ? '/contexts/' : '/handoffs/'
    d.value = await api.get(path + props.id)
  } catch (e: any) { err.value = e.message }
}
onMounted(load)
onLive(load, m => m.eventType.startsWith(type.value === 'approval' ? 'approval' : type.value === 'context' ? 'context' : 'handoff'))
async function resolve(decision: string) {
  busy.value = true
  try { await api.post(`/approvals/${props.id}/resolve`, { decision, note: note.value || null, option: option.value || null }); toast('Request ' + decision.toLowerCase()); await load() }
  catch (e: any) { toast(e.code + ': ' + e.message, 'bad') } finally { busy.value = false }
}
async function showVersion(v: number) { ver.value = await api.get(`/contexts/${props.id}/versions/${v}`) }
const isOp = computed(() => ui.me?.role === 'OPERATOR' && ui.me?.kind === 'HUMAN')
</script>
<template>
  <div v-if="err" class="banner bad">{{ err }}</div>
  <Empty v-else-if="!d" loading :rows="6" />

  <div v-else-if="type === 'approval'">
    <div class="row wrap"><Status kind="approval" :value="d.status" /><span class="tag">{{ codeLabel(d.kind) }}</span><span class="dim">{{ d.projectKey }}</span></div>
    <h3>{{ d.title }}</h3>
    <dl class="kv">
      <dt>요청자</dt><dd>{{ d.agentName ?? 'human/unknown' }} · {{ ago(d.createdAt) }}</dd>
      <dt>작업</dt><dd><a v-if="d.taskId" href="#" @click.prevent="openPanel({ type: 'task', id: d.taskId })">{{ d.taskKey }} · {{ d.taskTitle }}</a><span v-else class="dim">—</span>
        <Status v-if="d.taskStatus" :value="d.taskStatus" /></dd>
      <dt v-if="d.resolvedAt">처리 일시</dt><dd v-if="d.resolvedAt">{{ dt(d.resolvedAt) }} · {{ d.resolvedOption ?? '' }} {{ d.resolution ?? '' }}</dd>
    </dl>
    <template v-if="d.detail"><h4>상세 내용</h4><div style="white-space:pre-wrap">{{ d.detail }}</div></template>
    <template v-if="d.status === 'PENDING'">
      <h4>결정</h4>
      <div v-if="!isOp" class="banner warn">운영자가 이 요청을 처리할 수 있습니다.</div>
      <template v-else>
        <div v-if="d.options?.length" class="row wrap" role="radiogroup" aria-label="선택지" style="margin-bottom:8px">
          <label v-for="o in d.options" :key="o" class="tag" style="height:24px;cursor:pointer"><input v-model="option" type="radio" :value="o" /> {{ o }}</label>
        </div>
        <textarea v-model="note" class="input" rows="3" style="width:100%" placeholder="에이전트에 전달할 메모 (선택)" aria-label="메모" />
        <div class="row" style="margin-top:8px">
          <button class="btn primary" :disabled="busy" @click="resolve('APPROVED')">✓ 승인</button>
          <button class="btn danger" :disabled="busy" @click="resolve('REJECTED')">✕ 반려</button>
        </div>
        <p class="dim" style="font-size:12px">승인하면 작업을 재개합니다. 반려하면 사유를 기록하고 작업을 차단합니다.</p>
      </template>
    </template>
  </div>

  <div v-else-if="type === 'context'">
    <div class="row wrap"><span class="tag">{{ codeLabel(d.scope) }}</span><span class="tag">{{ codeLabel(d.kind) }}</span><span class="tag" :class="d.trust === 'AGENT' ? 'warn' : ''">{{ d.trust === 'AGENT' ? 'agent-authored (untrusted)' : 'human-authored' }}</span>
      <span v-if="d.pinned" class="tag">📌 고정</span><span class="dim">v{{ d.currentVersion }}</span></div>
    <h3>{{ d.title }}</h3>
    <div v-if="d.riskFlags?.length" class="banner bad">⚠ 위험 표시 {{ d.riskFlags.join(', ') }} · 에이전트에 지시하는 문구가 포함될 수 있어 비신뢰 데이터로 전달합니다.</div>
    <pre class="code">{{ ver ? ver.body : d.body }}</pre>
    <div v-if="ver" class="row"><span class="dim">조회 중인 버전{{ ver.version }}</span><button class="btn sm" @click="ver = null">최신 버전으로</button></div>
    <h4>버전 이력</h4>
    <ul class="dp-list">
      <li v-for="v in d.versions" :key="v.version"><a href="#" class="mono" @click.prevent="showVersion(v.version)">v{{ v.version }}</a><span class="grow ellipsis">{{ v.changeNote ?? v.title }}</span>
        <span class="dim">{{ v.authorType }} · {{ ago(v.createdAt) }}</span></li>
    </ul>
  </div>

  <div v-else-if="type === 'handoff'">
    <div class="row wrap"><span class="tag">{{ codeLabel(d.status) }}</span><a href="#" class="mono" @click.prevent="openPanel({ type: 'task', id: d.taskId })">{{ d.taskKey }}</a></div>
    <h3>인수인계 {{ d.taskTitle }}</h3>
    <dl class="kv"><dt>보낸 사람</dt><dd>{{ d.fromAgentName ?? '—' }}</dd><dt>받는 사람</dt><dd>{{ d.toAgentName ?? '모든 에이전트' }}</dd><dt>등록 일시</dt><dd>{{ dt(d.createdAt) }}</dd><dt>수락 일시</dt><dd>{{ dt(d.acceptedAt) }}</dd></dl>
    <template v-for="(label, k) in { goal: 'Goal', completed: '완료', remaining: 'Remaining', decisions: 'Decisions', changedFiles: '변경 파일', gitRef: 'Git 참조',
      failedApproaches: '실패한 시도', openIssues: '미해결 문제', nextSteps: '다음 단계', references: 'References', requiredSkills: '필요한 스킬' }" :key="k">
      <template v-if="d.package[k] && (!Array.isArray(d.package[k]) || d.package[k].length)">
        <h4>{{ label }}</h4>
        <ul v-if="Array.isArray(d.package[k])" class="dp-list"><li v-for="x in d.package[k]" :key="String(x)">{{ x }}</li></ul>
        <div v-else class="mono">{{ d.package[k] }}</div>
      </template>
    </template>
    <template v-if="d.package.testResults"><h4>테스트 결과</h4><pre class="code">{{ JSON.stringify(d.package.testResults, null, 2) }}</pre></template>
  </div>

  <div v-else-if="type === 'event'">
    <div class="row"><span class="mono">#{{ d.seq }}</span><span class="tag">{{ d.eventType }}</span><Status kind="provenance" :value="d.provenance" /></div>
    <dl class="kv" style="margin-top:10px">
      <dt>발생 일시</dt><dd>{{ dt(d.occurredAt) }}</dd><dt>수신 일시</dt><dd>{{ dt(d.receivedAt) }}</dd><dt>출처</dt><dd>{{ d.source }}</dd>
      <dt>프로젝트</dt><dd>{{ d.projectKey ?? '—' }}</dd>
      <dt>작업</dt><dd><a v-if="d.taskId" href="#" @click.prevent="openPanel({ type: 'task', id: d.taskId })">{{ d.taskKey }}</a><span v-else>—</span></dd>
      <dt>세션</dt><dd><a v-if="d.sessionId" href="#" class="mono" @click.prevent="openPanel({ type: 'session', id: d.sessionId })">{{ d.sessionId }}</a><span v-else>—</span></dd>
      <dt>에이전트</dt><dd>{{ d.agentName ?? '—' }}</dd><dt>이벤트 ID</dt><dd class="mono">{{ d.eventId }}</dd>
    </dl>
    <h4>이벤트 데이터</h4><pre class="code">{{ JSON.stringify(d.payload, null, 2) }}</pre>
  </div>

  <div v-else-if="type === 'agent'">
    <h3>{{ d.name }}</h3>
    <dl class="kv"><dt>공급자</dt><dd>{{ d.providerName }}</dd><dt>연동 방식</dt><dd><Status kind="integration" :value="d.integrationLevel" /></dd><dt>모델</dt><dd>{{ d.model ?? '—' }}</dd>
      <dt>역할</dt><dd>{{ d.role ?? '—' }}</dd><dt>호스트</dt><dd>{{ d.hostname ?? '—' }}</dd><dt>세션</dt><dd>{{ d.activeSessions }} 활성 / {{ d.totalSessions }} 전체</dd>
      <dt>마지막 신호</dt><dd>{{ ago(d.lastSignalAt) }}</dd><dt>에이전트 ID</dt><dd class="mono">{{ d.id }}</dd></dl>
    <h4>현재 작업</h4>
    <ul class="dp-list"><li v-for="t in (d.currentTasks ?? [])" :key="t.id"><a href="#" class="mono" @click.prevent="openPanel({ type: 'task', id: t.id })">{{ t.key }}</a><span class="grow ellipsis">{{ t.title }}</span><Status :value="t.status" /></li>
      <li v-if="!d.currentTasks?.length" class="dim">없음</li></ul>
    <template v-if="d.skills?.length"><h4>스킬</h4><div class="row wrap"><span v-for="s in d.skills" :key="s" class="tag">{{ s }}</span></div></template>
    <template v-if="d.tools?.length"><h4>도구</h4><div class="row wrap"><span v-for="s in d.tools" :key="s" class="tag">{{ s }}</span></div></template>
  </div>
</template>
