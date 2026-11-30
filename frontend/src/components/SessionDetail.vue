<script setup lang="ts">
import { ref, onMounted } from 'vue'
import { api } from '../api'
import { onLive } from '../live'
import { openPanel, toast } from '../ui'
import { ago, dt, fmtNum, usd } from '../meta'
import Status from './Status.vue'
import Empty from './Empty.vue'

const props = defineProps<{ id: string }>()
const s = ref<any>(null); const err = ref('')
async function load() { try { s.value = await api.get('/sessions/' + props.id) } catch (e: any) { err.value = e.message } }
onMounted(load)
onLive(load, m => m.sessionId === props.id)
function copy(text: string) { navigator.clipboard?.writeText(text).then(() => toast('Copied: ' + text)) }
</script>
<template>
  <div v-if="err" class="banner bad">{{ err }}</div>
  <Empty v-else-if="!s" loading :rows="8" />
  <div v-else>
    <div class="row wrap"><Status kind="session" :value="s.status" /><Status v-if="s.status !== 'ENDED'" kind="liveness" :value="s.liveness" /><Status kind="integration" :value="s.integrationLevel" /></div>
    <h3>{{ s.agentName }} <span class="dim" style="font-weight:400">· {{ s.providerName }}</span></h3>
    <div v-if="s.liveness === 'UNKNOWN' && s.status !== 'ENDED'" class="banner warn">◌ No signal for {{ ago(s.lastHeartbeatAt ?? s.lastActivityAt).replace(' ago', '') }}. The agent may still be running — state cannot be confirmed. Its work is not marked failed.</div>
    <div v-if="s.integrationLevel === 'MANUAL'" class="banner warn">✎ Manual session: state is self-reported, not observed by hooks or a wrapper.</div>
    <dl class="kv">
      <dt>Session</dt><dd class="mono">{{ s.id }}</dd>
      <dt>Provider session</dt><dd class="mono">{{ s.providerSessionId ?? '—' }}</dd>
      <dt>Project</dt><dd><router-link v-if="s.projectKey" :to="'/projects/' + s.projectKey">{{ s.projectKey }} · {{ s.projectName }}</router-link><span v-else class="tag warn">not mapped</span></dd>
      <dt>Model</dt><dd>{{ s.model ?? '—' }}</dd>
      <dt>Current step</dt><dd>{{ s.currentStep ?? '—' }}</dd>
      <dt>Host / PID</dt><dd>{{ s.hostname ?? '—' }} <span class="mono">{{ s.pid ?? '' }}</span> <span v-if="s.processAlive === false" class="tag bad">process gone</span></dd>
      <dt>tmux</dt><dd><template v-if="s.tmuxPane"><span class="mono">{{ s.tmuxSession }} {{ s.tmuxPane }}</span>
        <button class="btn ghost sm" @click="copy(`tmux switch-client -t ${s.tmuxSession} \; select-pane -t ${s.tmuxPane}`)" title="Copy a tmux command that jumps to this pane">⧉ jump cmd</button></template><span v-else class="dim">—</span></dd>
      <dt>Directory</dt><dd class="mono">{{ s.cwd ?? '—' }}</dd>
      <dt>Git</dt><dd><span class="mono">{{ s.gitBranch ?? '—' }}</span><span v-if="s.gitWorktree" class="tag">worktree</span> <span class="dim">{{ s.gitRepo }}</span></dd>
      <dt>Started</dt><dd>{{ dt(s.startedAt) }}</dd>
      <dt>Last signal</dt><dd>{{ ago(s.lastHeartbeatAt ?? s.lastActivityAt) }} <span class="dim">(heartbeat {{ ago(s.lastHeartbeatAt) }}, activity {{ ago(s.lastActivityAt) }})</span></dd>
      <dt v-if="s.endedAt">Ended</dt><dd v-if="s.endedAt">{{ dt(s.endedAt) }} · {{ s.endReason }}<span v-if="s.exitCode != null"> · exit {{ s.exitCode }}</span></dd>
      <dt>Tokens</dt><dd class="num">in {{ fmtNum(s.tokens.inputTokens) }} · out {{ fmtNum(s.tokens.outputTokens) }} · cache r/w {{ fmtNum(s.tokens.cacheReadTokens) }}/{{ fmtNum(s.tokens.cacheWriteTokens) }} · {{ usd(s.tokens.costUsd) }}</dd>
    </dl>
    <h4>Tasks in this session</h4>
    <ul class="dp-list">
      <li v-for="t in (s.tasks ?? [])" :key="t.taskId"><a href="#" class="mono" @click.prevent="openPanel({ type: 'task', id: t.taskId })">{{ t.key }}</a><span class="grow ellipsis">{{ t.title }}</span><Status :value="t.status" /><span v-if="!t.active" class="dim">past</span></li>
      <li v-if="!s.tasks?.length" class="dim">Not mapped to any task</li>
    </ul>
    <template v-if="s.skills.length"><h4>Skills</h4>
      <ul class="dp-list"><li v-for="k in s.skills" :key="k.id"><span class="mono grow">{{ k.skillName }}</span><Status kind="provenance" :value="k.provenance" /><span class="dim">{{ ago(k.createdAt) }}</span></li></ul></template>
    <template v-if="s.files.length"><h4>Files touched</h4>
      <ul class="dp-list"><li v-for="f in s.files" :key="f.path"><span class="mono grow ellipsis">{{ f.path }}</span><span class="dim">×{{ f.touchCount }} · {{ ago(f.lastTouchedAt) }}</span></li></ul></template>
    <h4>Execution log <span class="dim">(tool calls; no prompt or file content is stored)</span></h4>
    <ul class="dp-list">
      <li v-for="l in s.logs" :key="l.id" style="font-size:12px"><span class="mono dim">{{ dt(l.createdAt) }}</span><span v-if="l.level !== 'INFO'" class="tag warn">{{ l.level }}</span><span class="grow ellipsis" :title="l.message">{{ l.message }}</span></li>
      <li v-if="!s.logs.length" class="dim">No log lines</li>
    </ul>
  </div>
</template>
