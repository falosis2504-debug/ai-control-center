<script setup lang="ts">
import { codeLabel } from '../meta'
// Task detail, phase 2: separates what the AI reported / what the executor observed / what was verified / connection,
// and shows attempts, completion gate, cost vs budget, provenance and only the controls the system can carry out.
import { computed, onMounted, ref } from 'vue'
import { api } from '../api'
import { ui, toast } from '../ui'
import { ago, dt, fmtNum, money } from '../meta'
import Status from './Status.vue'

const props = defineProps<{ t: any }>()
const emit = defineEmits<{ changed: [] }>()
const prov = ref<any>(null)
const busy = ref(false)
const reason = ref('')
const isOp = computed(() => ui.me?.role === 'OPERATOR')
const isReviewer = computed(() => ui.me?.kind === 'HUMAN' && (ui.me?.role === 'REVIEWER' || ui.me?.role === 'OPERATOR'))
const isOwner = computed(() => ui.me?.id && ui.me.id === props.t.ownerId)
const run = computed(() => props.t.activeRun)
const lastRun = computed(() => props.t.runs?.[0])
const observed = computed(() => (props.t.verifications ?? []).filter((v: any) => v.provenance === 'OBSERVED'))
const reported = computed(() => (props.t.verifications ?? []).filter((v: any) => v.provenance === 'REPORTED'))
onMounted(async () => { try { prov.value = await api.get(`/tasks/${props.t.id}/provenance`) } catch { prov.value = { dependencies: [], sources: [] } } })

async function act(path: string, body: any, ok: string) {
  busy.value = true
  try { await api.post(`/tasks/${props.t.id}/${path}`, body); toast(ok); reason.value = ''; emit('changed') }
  catch (e: any) { toast(e.code + ': ' + e.message, 'bad') } finally { busy.value = false }
}
async function review(status: 'PASSED' | 'FAILED') {
  busy.value = true
  try { await api.post('/verifications', { taskId: props.t.id, kind: 'REVIEW', status, summary: reason.value || (status === 'PASSED' ? 'accepted' : 'changes requested') }); toast('검토를 기록했습니다.'); reason.value = ''; emit('changed') }
  catch (e: any) { toast(e.code + ': ' + e.message, 'bad') } finally { busy.value = false }
}
function budgetLine(b: any) {
  if (!b?.configured) return '예산 미설정'
  return `${money(b.spent, b.currency)} 사용 + ${money(b.reserved, b.currency)} 예약 / 총예산 ${money(b.amount, b.currency)} (${b.usedPct}%)${b.hard ? ' · 강제 한도' : ' · 경고 한도'}`
}
</script>

<template>
  <div class="ev">
    <h4>상태 근거 <span class="dim"> (출처별)</span></h4>
    <dl class="kv">
      <dt>AI 보고</dt><dd>
        <template v-if="lastRun?.reportedSummary">“{{ lastRun.reportedSummary }}”</template>
        <template v-if="t.reportedProgress != null"> · {{ t.reportedProgress }}% <span class="dim"> (자기보고)</span></template>
        <span v-if="!lastRun?.reportedSummary && t.reportedProgress == null" class="dim">보고 없음</span></dd>
      <dt>관측 결과</dt><dd>
        <template v-if="run"><Status kind="run" value="RUNNING" /> 실행 #{{ run.attempt }} · <Status kind="control" :value="run.controlLevel" /> · {{ run.model ?? '모델 미상' }}</template>
        <template v-else-if="lastRun"><Status kind="run" :value="lastRun.status" /> 실행 #{{ lastRun.attemptNo }} · {{ codeLabel(lastRun.endReason) }}</template>
        <span v-else class="dim">실행 이력 없음</span></dd>
      <dt>검증 결과</dt><dd>
        <template v-if="observed.length"><span v-for="v in observed.slice(0, 3)" :key="v.id" style="margin-right:6px"><Status kind="verification" :value="v.status" /> {{ codeLabel(v.kind) }}</span></template>
        <span v-else class="dim">관측된 검증 없음</span>
        <span v-if="reported.length" class="dim"> · {{ reported.length }} 자기보고 (집계 제외)</span></dd>
      <dt>연결 상태</dt><dd>
        <template v-if="t.sessions?.find((s: any) => !s.unlinkedAt)"><Status kind="liveness" :value="t.sessions.find((s: any) => !s.unlinkedAt).liveness" /></template>
        <span v-else class="dim">활성 세션 없음</span> · 갱신 {{ ago(t.updatedAt) }}</dd>
    </dl>

    <div v-if="run?.cancelRequestedAt" class="banner warn">⏹ 중단 요청됨 {{ ago(run.cancelRequestedAt) }} ({{ run.cancelReason }}) —
      {{ run.controlLevel === 'CONTROLLED' ? '실행기의 중단 확인을 기다리는 중입니다.' : '관측 전용 실행기입니다. 세션이 끝나면 종료 상태가 반영됩니다.' }}</div>

    <h4>책임 · 다음 행동</h4>
    <dl class="kv">
      <dt>작업 책임자</dt><dd>{{ t.ownerName ?? '—' }}</dd>
      <dt>검토자</dt><dd>{{ t.reviewerName ?? (t.requiresReview ? '검토자 미지정' : '—') }}</dd>
      <dt>위험도</dt><dd><span class="tag" :class="t.risk === 'HIGH' ? 'bad' : t.risk === 'MEDIUM' ? 'warn' : ''">{{ codeLabel(t.risk) }}</span></dd>
      <dt>다음 단계</dt><dd><b>{{ t.nextAction ?? '—' }}</b> <span class="dim">→ {{ codeLabel(t.nextActor) }}</span></dd>
    </dl>

    <h4>완료 조건</h4>
    <div class="row wrap">
      <span v-for="r in t.completionGate.requirements" :key="r" class="tag" :class="t.completionGate.missing.includes(r) ? 'warn' : ''">
        {{ t.completionGate.missing.includes(r) ? '○' : '✓' }} {{ r }}</span>
      <span v-if="!t.completionGate.requirements.length" class="dim">체크리스트만 적용 · 검증 면제 대상 {{ codeLabel(t.type) }}</span>
    </div>
    <p class="dim" style="font-size:12px;margin:4px 0 0">검증은 acc verify 또는 CI에서 통과해야 합니다.{{ t.completionGate.acceptReported ? ' 정책에서 자기보고도 허용합니다.' : '' }} 검토는 담당자가 수행합니다.</p>

    <h4>실행 시도 ({{ t.runs.length }})</h4>
    <div class="tbl-wrap" tabindex="0" role="region" aria-label="실행 이력">
      <table class="tbl" v-if="t.runs.length">
        <thead><tr><th>#</th><th>결과</th><th>에이전트 · 모델</th><th>제어</th><th>커밋</th><th>비용</th><th>일시</th></tr></thead>
        <tbody><tr v-for="r in t.runs" :key="r.id" style="cursor:default">
          <td class="num">{{ r.attemptNo }}<span v-if="r.retryOf" class="dim" title="실패한 실행 재시도"> ↻</span><span v-if="r.resumeOf" class="dim" title="이전 실행에서 재개"> ⇢</span></td>
          <td><Status kind="run" :value="r.status" /><div v-if="r.endReason" class="dim" style="font-size:11px">{{ codeLabel(r.endReason) }}</div></td>
          <td>{{ r.agentName }} <span class="dim">{{ r.model ?? '' }}</span></td>
          <td><Status kind="control" :value="r.controlLevel" /></td>
          <td class="mono" style="font-size:11px">{{ r.baseCommit?.slice(0, 8) ?? '?' }} → {{ r.headCommit?.slice(0, 8) ?? '?' }}<div class="dim">{{ r.branch ?? '' }}</div></td>
          <td class="num">{{ fmtNum(r.tokens) }} 토큰<div><template v-for="c in (r.costs ?? [])" :key="c.currency">{{ money(c.amount, c.currency) }} </template>
            <span v-if="r.unpricedRecords" class="tag warn" title="가격이 없는 사용량">+{{ r.unpricedRecords }} 가격 미등록</span></div></td>
          <td class="dim" style="font-size:11px">{{ dt(r.startedAt) }}<br>{{ r.endedAt ? '→ ' + dt(r.endedAt) : '실행 중' }}</td>
        </tr></tbody>
      </table>
      <div v-else class="empty">실행 이력이 없습니다.</div>
    </div>

    <h4>검증 결과</h4>
    <ul class="dp-list">
      <li v-for="v in t.verifications" :key="v.id"><Status kind="verification" :value="v.status" /><b>{{ codeLabel(v.kind) }}</b>
        <Status kind="provenance" :value="v.provenance" /><span class="grow ellipsis" :title="v.command ?? v.summary">{{ v.summary }}</span>
        <span class="dim" style="font-size:11px">{{ v.source }} · {{ v.createdByName ?? '' }} · {{ ago(v.createdAt) }}</span></li>
      <li v-if="!t.verifications.length" class="dim">결과가 없습니다. 실행 명령 <span class="mono">acc verify --task {{ t.key }} -- &lt;테스트 명령&gt;</span></li>
    </ul>

    <h4>비용 · 예산 · 정책</h4>
    <dl class="kv">
      <dt>작업 사용량</dt><dd><span v-for="c in t.costs" :key="c.usageKind + c.currency + c.costStatus" style="margin-right:8px">
        <Status kind="cost" :value="c.costStatus" /> {{ money(c.amount, c.currency) }} · {{ fmtNum(c.inputTokens + c.outputTokens) }} 토큰</span>
        <span v-if="!t.costs.length" class="dim">집계된 사용량 없음</span></dd>
      <dt>작업 예산</dt><dd>{{ budgetLine(t.budget.task) }}</dd>
      <dt>프로젝트 예산</dt><dd :class="{ bad: t.budget.project.state === 'EXCEEDED' }">{{ budgetLine(t.budget.project) }}
        <span v-if="t.budget.project.state && t.budget.project.state !== 'OK'" class="tag" :class="t.budget.project.state === 'EXCEEDED' ? 'bad' : 'warn'">{{ t.budget.project.state }}</span>
        <span v-if="t.budget.project.unpricedTokens > 0" class="dim"> · {{ fmtNum(t.budget.project.unpricedTokens) }} 단가 미등록 토큰은 비용 집계에서 제외</span></dd>
      <dt>정책</dt><dd class="mono" style="font-size:11.5px">전역 버전{{ t.policy.refs.global ?? '?' }}<template v-if="t.policy.refs.project"> · 프로젝트 버전{{ t.policy.refs.project }}</template><template v-if="t.policy.refs.taskOverrides"> · 작업별 설정</template>
        · 모델 {{ (t.policy.allowedModels ?? []).join(', ') || 'any' }}</dd>
      <dt>제한</dt><dd class="mono dim" style="font-size:11px">{{ t.policy.limits ? Object.entries(t.policy.limits).filter(([k]) => k !== 'runReserve').map(([k, v]) => k + '=' + v).join(' ') : '—' }}</dd>
    </dl>

    <h4>출처 · 공급망</h4>
    <template v-if="prov">
      <ul class="dp-list">
        <li v-for="d in prov.dependencies" :key="d.id"><span class="tag">{{ d.change }}</span><span class="mono">{{ d.ecosystem }}:{{ d.name }}</span>
          <span class="dim">{{ d.oldVersion ?? '' }} → {{ d.newVersion ?? '' }}</span><span class="grow" />
          <span class="tag" :class="d.licenseSource === 'UNKNOWN' ? 'warn' : ''" :title="d.licenseSource">{{ d.license ?? '라이선스 미상' }}</span></li>
        <li v-for="s in prov.sources" :key="s.id"><span class="tag">{{ codeLabel(s.kind) }}</span><span class="grow ellipsis mono" style="font-size:11.5px">{{ s.ref }}</span>
          <span class="tag" :class="s.verification === 'VERIFIED' ? '' : 'warn'">{{ s.verification === 'AI_STATEMENT' ? 'AI 보고' : s.verification }}</span></li>
        <li v-if="!prov.dependencies.length && !prov.sources.length" class="dim">기록된 의존성 변경이나 참조가 없습니다. 생성 코드의 학습 출처는 확인할 수 없습니다.</li>
      </ul>
    </template>

    <h4>제어</h4>
    <p v-if="t.controls.note" class="dim" style="font-size:12px;margin:0 0 6px">{{ run?.controlLevel === 'CONTROLLED' ? '실행기가 중단을 확인하면 상태가 바뀝니다.' : '관측 전용 실행입니다. 중단 요청만 기록합니다.' }}</p>
    <div class="row wrap" v-if="(isOp || isOwner || isReviewer) && (t.controls.stop || t.controls.resume || t.controls.retry || t.controls.cancel || t.status === 'REVIEW')">
      <input v-model="reason" class="input grow" placeholder="사유 또는 검토 의견 (감사 로그에 기록)" aria-label="사유" style="min-width:180px" />
      <button v-if="t.controls.stop && (isOp || isOwner)" class="btn sm" :disabled="busy" @click="act('stop', { reason: reason || '운영자가 중단함' }, '중단을 요청했습니다.')">⏸ 실행 중단</button>
      <button v-if="t.controls.resume && (isOp || isOwner)" class="btn sm" :disabled="busy" @click="act('resume', { note: reason || null }, '재개했습니다.')">▶ 재개</button>
      <button v-if="t.controls.retry" class="btn sm" :disabled="busy" @click="act('retry', { note: reason || null }, '재시도 준비 완료')">↻ 재시도</button>
      <button v-if="t.controls.cancel && (isOp || isOwner)" class="btn sm danger" :disabled="busy" @click="act('cancel', { reason: reason || 'cancelled' }, '취소를 요청했습니다.')">✕ 작업 취소</button>
      <template v-if="isReviewer && t.status === 'REVIEW'">
        <button class="btn sm primary" :disabled="busy" @click="review('PASSED')">✓ 검토 승인</button>
        <button class="btn sm danger" :disabled="busy" @click="review('FAILED')">✕ 변경 요청</button>
      </template>
    </div>
    <p v-else-if="!(isOp || isOwner || isReviewer)" class="dim" style="font-size:12px">운영자·작업 책임자·검토자가 제어할 수 있습니다.</p>
    <p v-else class="dim" style="font-size:12px">현재 상태에서 가능한 조치 없음 {{ codeLabel(t.status) }}.</p>
  </div>
</template>
<style>
.ev .kv > dd.bad { color: var(--s-bad); }
</style>
