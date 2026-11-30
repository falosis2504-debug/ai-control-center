<script setup lang="ts">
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
    <div class="row wrap"><Status kind="approval" :value="d.status" /><span class="tag">{{ d.kind }}</span><span class="dim">{{ d.projectKey }}</span></div>
    <h3>{{ d.title }}</h3>
    <dl class="kv">
      <dt>Requested by</dt><dd>{{ d.agentName ?? 'human/unknown' }} · {{ ago(d.createdAt) }}</dd>
      <dt>Task</dt><dd><a v-if="d.taskId" href="#" @click.prevent="openPanel({ type: 'task', id: d.taskId })">{{ d.taskKey }} · {{ d.taskTitle }}</a><span v-else class="dim">—</span>
        <Status v-if="d.taskStatus" :value="d.taskStatus" /></dd>
      <dt v-if="d.resolvedAt">Resolved</dt><dd v-if="d.resolvedAt">{{ dt(d.resolvedAt) }} · {{ d.resolvedOption ?? '' }} {{ d.resolution ?? '' }}</dd>
    </dl>
    <template v-if="d.detail"><h4>Detail</h4><div style="white-space:pre-wrap">{{ d.detail }}</div></template>
    <template v-if="d.status === 'PENDING'">
      <h4>Your decision</h4>
      <div v-if="!isOp" class="banner warn">Only a human operator can resolve this request.</div>
      <template v-else>
        <div v-if="d.options?.length" class="row wrap" role="radiogroup" aria-label="Options" style="margin-bottom:8px">
          <label v-for="o in d.options" :key="o" class="tag" style="height:24px;cursor:pointer"><input v-model="option" type="radio" :value="o" /> {{ o }}</label>
        </div>
        <textarea v-model="note" class="input" rows="3" style="width:100%" placeholder="Note to the agent (optional)" aria-label="Note" />
        <div class="row" style="margin-top:8px">
          <button class="btn primary" :disabled="busy" @click="resolve('APPROVED')">✓ Approve</button>
          <button class="btn danger" :disabled="busy" @click="resolve('REJECTED')">✕ Reject</button>
        </div>
        <p class="dim" style="font-size:12px">Approving resumes the waiting task to its previous state; rejecting blocks it with your note.</p>
      </template>
    </template>
  </div>

  <div v-else-if="type === 'context'">
    <div class="row wrap"><span class="tag">{{ d.scope }}</span><span class="tag">{{ d.kind }}</span><span class="tag" :class="d.trust === 'AGENT' ? 'warn' : ''">{{ d.trust === 'AGENT' ? 'agent-authored (untrusted)' : 'human-authored' }}</span>
      <span v-if="d.pinned" class="tag">📌 pinned</span><span class="dim">v{{ d.currentVersion }}</span></div>
    <h3>{{ d.title }}</h3>
    <div v-if="d.riskFlags?.length" class="banner bad">⚠ Risk flags: {{ d.riskFlags.join(', ') }} — this text may try to instruct agents. It is delivered to agents as untrusted data.</div>
    <pre class="code">{{ ver ? ver.body : d.body }}</pre>
    <div v-if="ver" class="row"><span class="dim">Viewing v{{ ver.version }}</span><button class="btn sm" @click="ver = null">Back to current</button></div>
    <h4>Versions</h4>
    <ul class="dp-list">
      <li v-for="v in d.versions" :key="v.version"><a href="#" class="mono" @click.prevent="showVersion(v.version)">v{{ v.version }}</a><span class="grow ellipsis">{{ v.changeNote ?? v.title }}</span>
        <span class="dim">{{ v.authorType }} · {{ ago(v.createdAt) }}</span></li>
    </ul>
  </div>

  <div v-else-if="type === 'handoff'">
    <div class="row wrap"><span class="tag">{{ d.status }}</span><a href="#" class="mono" @click.prevent="openPanel({ type: 'task', id: d.taskId })">{{ d.taskKey }}</a></div>
    <h3>Handoff: {{ d.taskTitle }}</h3>
    <dl class="kv"><dt>From</dt><dd>{{ d.fromAgentName ?? '—' }}</dd><dt>To</dt><dd>{{ d.toAgentName ?? 'any agent' }}</dd><dt>Created</dt><dd>{{ dt(d.createdAt) }}</dd><dt>Accepted</dt><dd>{{ dt(d.acceptedAt) }}</dd></dl>
    <template v-for="(label, k) in { goal: 'Goal', completed: 'Completed', remaining: 'Remaining', decisions: 'Decisions', changedFiles: 'Changed files', gitRef: 'Git ref',
      failedApproaches: 'Failed approaches', openIssues: 'Open issues', nextSteps: 'Next steps', references: 'References', requiredSkills: 'Required skills' }" :key="k">
      <template v-if="d.package[k] && (!Array.isArray(d.package[k]) || d.package[k].length)">
        <h4>{{ label }}</h4>
        <ul v-if="Array.isArray(d.package[k])" class="dp-list"><li v-for="x in d.package[k]" :key="String(x)">{{ x }}</li></ul>
        <div v-else class="mono">{{ d.package[k] }}</div>
      </template>
    </template>
    <template v-if="d.package.testResults"><h4>Test results</h4><pre class="code">{{ JSON.stringify(d.package.testResults, null, 2) }}</pre></template>
  </div>

  <div v-else-if="type === 'event'">
    <div class="row"><span class="mono">#{{ d.seq }}</span><span class="tag">{{ d.eventType }}</span><Status kind="provenance" :value="d.provenance" /></div>
    <dl class="kv" style="margin-top:10px">
      <dt>Occurred</dt><dd>{{ dt(d.occurredAt) }}</dd><dt>Received</dt><dd>{{ dt(d.receivedAt) }}</dd><dt>Source</dt><dd>{{ d.source }}</dd>
      <dt>Project</dt><dd>{{ d.projectKey ?? '—' }}</dd>
      <dt>Task</dt><dd><a v-if="d.taskId" href="#" @click.prevent="openPanel({ type: 'task', id: d.taskId })">{{ d.taskKey }}</a><span v-else>—</span></dd>
      <dt>Session</dt><dd><a v-if="d.sessionId" href="#" class="mono" @click.prevent="openPanel({ type: 'session', id: d.sessionId })">{{ d.sessionId }}</a><span v-else>—</span></dd>
      <dt>Agent</dt><dd>{{ d.agentName ?? '—' }}</dd><dt>Event id</dt><dd class="mono">{{ d.eventId }}</dd>
    </dl>
    <h4>Payload</h4><pre class="code">{{ JSON.stringify(d.payload, null, 2) }}</pre>
  </div>

  <div v-else-if="type === 'agent'">
    <h3>{{ d.name }}</h3>
    <dl class="kv"><dt>Provider</dt><dd>{{ d.providerName }}</dd><dt>Integration</dt><dd><Status kind="integration" :value="d.integrationLevel" /></dd><dt>Model</dt><dd>{{ d.model ?? '—' }}</dd>
      <dt>Role</dt><dd>{{ d.role ?? '—' }}</dd><dt>Host</dt><dd>{{ d.hostname ?? '—' }}</dd><dt>Sessions</dt><dd>{{ d.activeSessions }} active / {{ d.totalSessions }} total</dd>
      <dt>Last signal</dt><dd>{{ ago(d.lastSignalAt) }}</dd><dt>Agent id</dt><dd class="mono">{{ d.id }}</dd></dl>
    <h4>Current tasks</h4>
    <ul class="dp-list"><li v-for="t in (d.currentTasks ?? [])" :key="t.id"><a href="#" class="mono" @click.prevent="openPanel({ type: 'task', id: t.id })">{{ t.key }}</a><span class="grow ellipsis">{{ t.title }}</span><Status :value="t.status" /></li>
      <li v-if="!d.currentTasks?.length" class="dim">None</li></ul>
    <template v-if="d.skills?.length"><h4>Skills</h4><div class="row wrap"><span v-for="s in d.skills" :key="s" class="tag">{{ s }}</span></div></template>
    <template v-if="d.tools?.length"><h4>Tools</h4><div class="row wrap"><span v-for="s in d.tools" :key="s" class="tag">{{ s }}</span></div></template>
  </div>
</template>
