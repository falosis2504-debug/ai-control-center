<script setup lang="ts">
import { codeLabel } from '../meta'
import { ref, onMounted, onBeforeUnmount } from 'vue'
import { api } from '../api'
import { onLive } from '../live'
import { openPanel, toast, ui } from '../ui'
import { ago, dt, fmtNum, usd } from '../meta'
import Status from './Status.vue'
import Empty from './Empty.vue'

const props = defineProps<{ id: string }>()
const s = ref<any>(null); const err = ref('')
async function load() { try { s.value = await api.get('/sessions/' + props.id); err.value = '' } catch (e: any) { err.value = e.message } }
const now = ref(Date.now())
let timer: number
onMounted(() => {
  load()
  timer = window.setInterval(() => { now.value = Date.now(); load() }, 15000)
})
onBeforeUnmount(() => clearInterval(timer))
const stopping = ref(false)
async function stopProcess() {
  const session = s.value
  if (!window.confirm(session.agentName + ' 세션의 로컬 프로세스에 종료를 요청할까요? 진행 중인 작업이 중단될 수 있습니다.')) return
  stopping.value = true
  try {
    await api.post('/sessions/' + session.id + '/stop', { processIdentity: session.processIdentity })
    toast('수집기에 종료를 요청했습니다.')
    await load()
  } catch (e: any) { toast(e.message, 'bad') }
  finally { stopping.value = false }
}
onLive(load, m => m.sessionId === props.id)
function copy(text: string) { navigator.clipboard?.writeText(text).then(() => toast('복사했습니다 · ' + text)) }
</script>
<template>
  <div v-if="err" class="banner bad">{{ err }}</div>
  <Empty v-else-if="!s" loading :rows="8" />
  <div v-else>
    <div class="row wrap"><span v-if="s.integrationLevel === 'PROCESS' && s.status === 'ACTIVE'" class="tag">프로세스 실행 중</span><Status v-else kind="session" :value="s.status" /><Status v-if="s.status !== 'ENDED'" kind="liveness" :value="s.liveness" /><Status kind="integration" :value="s.integrationLevel" /></div>
    <h3>{{ s.agentName }} <span class="dim" style="font-weight:400">· {{ s.providerName }}</span></h3>
    <div v-if="s.liveness === 'UNKNOWN' && s.status !== 'ENDED'" class="banner warn">◌ 마지막 신호 {{ ago(s.lastHeartbeatAt ?? s.lastActivityAt).replace(' 전', '') }}이후 신호가 없어 실행 상태를 확인할 수 없습니다.</div>
    <div v-if="s.integrationLevel === 'MANUAL'" class="banner warn">✎ 수동 등록 세션입니다. 상태는 에이전트가 직접 보고합니다.</div>
    <div v-if="s.processIdentity && s.status !== 'ENDED'" class="row wrap">
      <span v-if="now - Date.parse(s.processSeenAt) >= 120000" class="tag warn">수집기 응답 대기</span>
      <span v-else-if="s.stopRequestedAt && now - Date.parse(s.stopRequestedAt) < 120000" class="tag warn">종료 요청 전달 중</span>
      <button v-else-if="ui.me?.role === 'OPERATOR'" class="btn sm" :disabled="stopping" @click="stopProcess">프로세스 종료 요청</button>
    </div>
    <dl class="kv">
      <dt>세션</dt><dd class="mono">{{ s.id }}</dd>
      <dt>공급자 세션</dt><dd class="mono">{{ s.providerSessionId ?? '—' }}</dd>
      <dt>프로젝트</dt><dd><router-link v-if="s.projectKey" :to="'/projects/' + s.projectKey">{{ s.projectKey }} · {{ s.projectName }}</router-link><span v-else class="tag warn">미연결</span></dd>
      <dt>모델</dt><dd>{{ s.model ?? '—' }}</dd>
      <dt>현재 단계</dt><dd>{{ s.currentStep ?? '—' }}</dd>
      <dt>호스트 / PID</dt><dd>{{ s.hostname ?? '—' }} <span class="mono">{{ s.pid ?? '' }}</span> <span v-if="s.processAlive === false" class="tag bad">프로세스 종료</span></dd>
      <dt>tmux</dt><dd><template v-if="s.tmuxPane"><span class="mono">{{ s.tmuxSession }} {{ s.tmuxPane }}</span>
        <button class="btn ghost sm" @click="copy(`tmux switch-client -t ${s.tmuxSession} \; select-pane -t ${s.tmuxPane}`)" title="이 tmux 창으로 이동하는 명령 복사">⧉ 이동 명령 복사</button></template><span v-else class="dim">—</span></dd>
      <dt>작업 디렉터리</dt><dd class="mono">{{ s.cwd ?? '—' }}</dd>
      <dt>Git</dt><dd><span class="mono">{{ s.gitBranch ?? '—' }}</span><span v-if="s.gitWorktree" class="tag">워크트리</span> <span class="dim">{{ s.gitRepo }}</span></dd>
      <dt>시작</dt><dd>{{ dt(s.startedAt) }}</dd>
      <dt>마지막 신호</dt><dd>{{ ago(s.lastHeartbeatAt ?? s.lastActivityAt) }} <span class="dim"> (상태 신호 {{ ago(s.lastHeartbeatAt) }}, 활동 {{ ago(s.lastActivityAt) }})</span></dd>
      <dt v-if="s.endedAt">종료</dt><dd v-if="s.endedAt">{{ dt(s.endedAt) }} · {{ codeLabel(s.endReason) }}<span v-if="s.exitCode != null"> · 종료 코드 {{ s.exitCode }}</span></dd>
      <dt>토큰</dt><dd class="num">입력 {{ fmtNum(s.tokens.inputTokens) }} · 출력 {{ fmtNum(s.tokens.outputTokens) }} · 캐시 읽기/쓰기 {{ fmtNum(s.tokens.cacheReadTokens) }}/{{ fmtNum(s.tokens.cacheWriteTokens) }} · {{ usd(s.tokens.costUsd) }}</dd>
    </dl>
    <h4>세션에 연결된 작업</h4>
    <ul class="dp-list">
      <li v-for="t in (s.tasks ?? [])" :key="t.taskId"><a href="#" class="mono" @click.prevent="openPanel({ type: 'task', id: t.taskId })">{{ t.key }}</a><span class="grow ellipsis">{{ t.title }}</span><Status :value="t.status" /><span v-if="!t.active" class="dim">이전</span></li>
      <li v-if="!s.tasks?.length" class="dim">연결된 작업이 없습니다.</li>
    </ul>
    <template v-if="s.skills.length"><h4>스킬</h4>
      <ul class="dp-list"><li v-for="k in s.skills" :key="k.id"><span class="mono grow">{{ k.skillName }}</span><Status kind="provenance" :value="k.provenance" /><span class="dim">{{ ago(k.createdAt) }}</span></li></ul></template>
    <template v-if="s.files.length"><h4>접근한 파일</h4>
      <ul class="dp-list"><li v-for="f in s.files" :key="f.path"><span class="mono grow ellipsis">{{ f.path }}</span><span class="dim">×{{ f.touchCount }} · {{ ago(f.lastTouchedAt) }}</span></li></ul></template>
    <h4>실행 로그 <span class="dim">(도구 호출 기록)</span></h4>
    <ul class="dp-list">
      <li v-for="l in s.logs" :key="l.id" style="font-size:12px"><span class="mono dim">{{ dt(l.createdAt) }}</span><span v-if="l.level !== 'INFO'" class="tag warn">{{ codeLabel(l.level) }}</span><span class="grow ellipsis" :title="l.message">{{ l.message }}</span></li>
      <li v-if="!s.logs.length" class="dim">실행 로그가 없습니다.</li>
    </ul>
  </div>
</template>
