<script setup lang="ts">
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
  try { await api.post('/verifications', { taskId: props.t.id, kind: 'REVIEW', status, summary: reason.value || (status === 'PASSED' ? 'accepted' : 'changes requested') }); toast('Review recorded'); reason.value = ''; emit('changed') }
  catch (e: any) { toast(e.code + ': ' + e.message, 'bad') } finally { busy.value = false }
}
function budgetLine(b: any) {
  if (!b?.configured) return 'no budget configured'
  return `${money(b.spent, b.currency)} spent + ${money(b.reserved, b.currency)} reserved of ${money(b.amount, b.currency)} (${b.usedPct}%)${b.hard ? ' · hard limit' : ' · soft'}`
}
</script>

<template>
  <div class="ev">
    <h4>상태 근거 <span class="dim">(separated by source)</span></h4>
    <dl class="kv">
      <dt>AI reported</dt><dd>
        <template v-if="lastRun?.reportedSummary">“{{ lastRun.reportedSummary }}”</template>
        <template v-if="t.reportedProgress != null"> · {{ t.reportedProgress }}% <span class="dim">(self-reported)</span></template>
        <span v-if="!lastRun?.reportedSummary && t.reportedProgress == null" class="dim">nothing reported</span></dd>
      <dt>Observed</dt><dd>
        <template v-if="run"><Status kind="run" value="RUNNING" /> attempt #{{ run.attempt }} · <Status kind="control" :value="run.controlLevel" /> · {{ run.model ?? 'model ?' }}</template>
        <template v-else-if="lastRun"><Status kind="run" :value="lastRun.status" /> attempt #{{ lastRun.attemptNo }} · {{ lastRun.endReason }}</template>
        <span v-else class="dim">no attempt yet</span></dd>
      <dt>Verified</dt><dd>
        <template v-if="observed.length"><span v-for="v in observed.slice(0, 3)" :key="v.id" style="margin-right:6px"><Status kind="verification" :value="v.status" /> {{ v.kind }}</span></template>
        <span v-else class="dim">no observed verification</span>
        <span v-if="reported.length" class="dim"> · {{ reported.length }} self-reported (not counted)</span></dd>
      <dt>Connection</dt><dd>
        <template v-if="t.sessions?.find((s: any) => !s.unlinkedAt)"><Status kind="liveness" :value="t.sessions.find((s: any) => !s.unlinkedAt).liveness" /></template>
        <span v-else class="dim">no live session</span> · updated {{ ago(t.updatedAt) }}</dd>
    </dl>

    <div v-if="run?.cancelRequestedAt" class="banner warn">⏹ Stop requested {{ ago(run.cancelRequestedAt) }} ({{ run.cancelReason }}) —
      {{ run.controlLevel === 'CONTROLLED' ? 'waiting for the executor to confirm.' : 'observe-only executor: cannot be enforced; still running until its session ends.' }}</div>

    <h4>책임 · 다음 행동</h4>
    <dl class="kv">
      <dt>Owner</dt><dd>{{ t.ownerName ?? '—' }}</dd>
      <dt>Reviewer</dt><dd>{{ t.reviewerName ?? (t.requiresReview ? 'any reviewer' : '—') }}</dd>
      <dt>Risk</dt><dd><span class="tag" :class="t.risk === 'HIGH' ? 'bad' : t.risk === 'MEDIUM' ? 'warn' : ''">{{ t.risk }}</span></dd>
      <dt>Next</dt><dd><b>{{ t.nextAction ?? '—' }}</b> <span class="dim">→ {{ t.nextActor }}</span></dd>
    </dl>

    <h4>완료 조건 (gate)</h4>
    <div class="row wrap">
      <span v-for="r in t.completionGate.requirements" :key="r" class="tag" :class="t.completionGate.missing.includes(r) ? 'warn' : ''">
        {{ t.completionGate.missing.includes(r) ? '○' : '✓' }} {{ r }}</span>
      <span v-if="!t.completionGate.requirements.length" class="dim">checklist only (no verification required by policy for {{ t.type }})</span>
    </div>
    <p class="dim" style="font-size:12px;margin:4px 0 0">Requirements need an OBSERVED pass (acc verify / CI){{ t.completionGate.acceptReported ? ' or a report (policy accepts reports)' : '' }}; REVIEW needs a human.</p>

    <h4>실행 시도 ({{ t.runs.length }})</h4>
    <div class="tbl-wrap" tabindex="0" role="region" aria-label="Attempts">
      <table class="tbl" v-if="t.runs.length">
        <thead><tr><th>#</th><th>Outcome</th><th>Agent · model</th><th>Control</th><th>Commits</th><th>Cost</th><th>When</th></tr></thead>
        <tbody><tr v-for="r in t.runs" :key="r.id" style="cursor:default">
          <td class="num">{{ r.attemptNo }}<span v-if="r.retryOf" class="dim" title="retry of a failed attempt"> ↻</span><span v-if="r.resumeOf" class="dim" title="resumed from previous attempt"> ⇢</span></td>
          <td><Status kind="run" :value="r.status" /><div v-if="r.endReason" class="dim" style="font-size:11px">{{ r.endReason }}</div></td>
          <td>{{ r.agentName }} <span class="dim">{{ r.model ?? '' }}</span></td>
          <td><Status kind="control" :value="r.controlLevel" /></td>
          <td class="mono" style="font-size:11px">{{ r.baseCommit?.slice(0, 8) ?? '?' }} → {{ r.headCommit?.slice(0, 8) ?? '?' }}<div class="dim">{{ r.branch ?? '' }}</div></td>
          <td class="num">{{ fmtNum(r.tokens) }} tok<div><template v-for="c in (r.costs ?? [])" :key="c.currency">{{ money(c.amount, c.currency) }} </template>
            <span v-if="r.unpricedRecords" class="tag warn" title="usage without a known price">+{{ r.unpricedRecords }} unpriced</span></div></td>
          <td class="dim" style="font-size:11px">{{ dt(r.startedAt) }}<br>{{ r.endedAt ? '→ ' + dt(r.endedAt) : 'running' }}</td>
        </tr></tbody>
      </table>
      <div v-else class="empty">No attempts yet.</div>
    </div>

    <h4>검증 결과</h4>
    <ul class="dp-list">
      <li v-for="v in t.verifications" :key="v.id"><Status kind="verification" :value="v.status" /><b>{{ v.kind }}</b>
        <Status kind="provenance" :value="v.provenance" /><span class="grow ellipsis" :title="v.command ?? v.summary">{{ v.summary }}</span>
        <span class="dim" style="font-size:11px">{{ v.source }} · {{ v.createdByName ?? '' }} · {{ ago(v.createdAt) }}</span></li>
      <li v-if="!t.verifications.length" class="dim">No results. Run <span class="mono">acc verify --task {{ t.key }} -- &lt;test command&gt;</span></li>
    </ul>

    <h4>비용 · 예산 · 정책</h4>
    <dl class="kv">
      <dt>Task usage</dt><dd><span v-for="c in t.costs" :key="c.usageKind + c.currency + c.costStatus" style="margin-right:8px">
        <Status kind="cost" :value="c.costStatus" /> {{ money(c.amount, c.currency) }} · {{ fmtNum(c.inputTokens + c.outputTokens) }} tok</span>
        <span v-if="!t.costs.length" class="dim">no usage attributed</span></dd>
      <dt>Task budget</dt><dd>{{ budgetLine(t.budget.task) }}</dd>
      <dt>Project budget</dt><dd :class="{ bad: t.budget.project.state === 'EXCEEDED' }">{{ budgetLine(t.budget.project) }}
        <span v-if="t.budget.project.state && t.budget.project.state !== 'OK'" class="tag" :class="t.budget.project.state === 'EXCEEDED' ? 'bad' : 'warn'">{{ t.budget.project.state }}</span>
        <span v-if="t.budget.project.unpricedTokens > 0" class="dim"> · {{ fmtNum(t.budget.project.unpricedTokens) }} unpriced tokens not counted</span></dd>
      <dt>Policy</dt><dd class="mono" style="font-size:11.5px">global v{{ t.policy.refs.global ?? '?' }}<template v-if="t.policy.refs.project"> · project v{{ t.policy.refs.project }}</template><template v-if="t.policy.refs.taskOverrides"> · task overrides</template>
        · models: {{ (t.policy.allowedModels ?? []).join(', ') || 'any' }}</dd>
      <dt>Limits</dt><dd class="mono dim" style="font-size:11px">{{ t.policy.limits ? Object.entries(t.policy.limits).filter(([k]) => k !== 'runReserve').map(([k, v]) => k + '=' + v).join(' ') : '—' }}</dd>
    </dl>

    <h4>출처 · 공급망</h4>
    <template v-if="prov">
      <ul class="dp-list">
        <li v-for="d in prov.dependencies" :key="d.id"><span class="tag">{{ d.change }}</span><span class="mono">{{ d.ecosystem }}:{{ d.name }}</span>
          <span class="dim">{{ d.oldVersion ?? '' }} → {{ d.newVersion ?? '' }}</span><span class="grow" />
          <span class="tag" :class="d.licenseSource === 'UNKNOWN' ? 'warn' : ''" :title="d.licenseSource">{{ d.license ?? 'license unknown' }}</span></li>
        <li v-for="s in prov.sources" :key="s.id"><span class="tag">{{ s.kind }}</span><span class="grow ellipsis mono" style="font-size:11.5px">{{ s.ref }}</span>
          <span class="tag" :class="s.verification === 'VERIFIED' ? '' : 'warn'">{{ s.verification === 'AI_STATEMENT' ? 'AI statement' : s.verification }}</span></li>
        <li v-if="!prov.dependencies.length && !prov.sources.length" class="dim">No dependency changes or references recorded. Training sources of generated code cannot be identified and are not claimed.</li>
      </ul>
    </template>

    <h4>제어</h4>
    <p v-if="t.controls.note" class="dim" style="font-size:12px;margin:0 0 6px">{{ t.controls.note }}</p>
    <div class="row wrap" v-if="(isOp || isOwner || isReviewer) && (t.controls.stop || t.controls.resume || t.controls.retry || t.controls.cancel || t.status === 'REVIEW')">
      <input v-model="reason" class="input grow" placeholder="Reason / review note (audited)" aria-label="Reason" style="min-width:180px" />
      <button v-if="t.controls.stop && (isOp || isOwner)" class="btn sm" :disabled="busy" @click="act('stop', { reason: reason || 'stopped by operator' }, 'Stop requested')">⏸ Stop attempt</button>
      <button v-if="t.controls.resume && (isOp || isOwner)" class="btn sm" :disabled="busy" @click="act('resume', { note: reason || null }, 'Resumed')">▶ Resume</button>
      <button v-if="t.controls.retry" class="btn sm" :disabled="busy" @click="act('retry', { note: reason || null }, 'Ready for retry')">↻ Retry</button>
      <button v-if="t.controls.cancel && (isOp || isOwner)" class="btn sm danger" :disabled="busy" @click="act('cancel', { reason: reason || 'cancelled' }, 'Cancel requested')">✕ Cancel task</button>
      <template v-if="isReviewer && t.status === 'REVIEW'">
        <button class="btn sm primary" :disabled="busy" @click="review('PASSED')">✓ Accept (review)</button>
        <button class="btn sm danger" :disabled="busy" @click="review('FAILED')">✕ Request changes</button>
      </template>
    </div>
    <p v-else-if="!(isOp || isOwner || isReviewer)" class="dim" style="font-size:12px">Controls are available to operators, the task owner and reviewers.</p>
    <p v-else class="dim" style="font-size:12px">No control applies in status {{ t.status }}.</p>
  </div>
</template>
<style>
.ev .kv > dd.bad { color: var(--s-bad); }
</style>
