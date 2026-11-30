<script setup lang="ts">
import { ui, openPanel } from '../ui'
import { ago, shortId } from '../meta'
import Status from './Status.vue'
import Empty from './Empty.vue'
defineProps<{ rows: any[] | null; empty?: string }>()
function current(s: any) { return (s.tasks ?? []).filter((t: any) => t.active) }
</script>
<template>
  <div class="tbl-wrap">
    <Empty v-if="!rows" loading />
    <table v-else-if="rows.length" class="tbl">
      <thead><tr><th>Project</th><th>AI</th><th>Model</th><th>Session</th><th>Current task</th><th>State</th><th>Liveness</th><th>Step</th><th>Started</th><th>Last signal</th><th>Branch</th><th>Integration</th></tr></thead>
      <tbody>
        <tr v-for="s in rows" :key="s.id" tabindex="0" :aria-selected="ui.panel?.id === s.id" @click="openPanel({ type: 'session', id: s.id })" @keydown.enter="openPanel({ type: 'session', id: s.id })">
          <td>{{ s.projectKey ?? '—' }}</td>
          <td><b>{{ s.agentName }}</b> <span class="dim">{{ s.providerId }}</span></td>
          <td class="dim">{{ s.model ?? '—' }}</td>
          <td class="mono" :title="s.providerSessionId ?? s.id">{{ shortId(s.id) }}</td>
          <td class="ellipsis"><template v-if="current(s).length"><span class="mono">{{ current(s)[0].key }}</span> {{ current(s)[0].title }}<span v-if="current(s).length > 1" class="dim"> +{{ current(s).length - 1 }}</span></template><span v-else class="dim">—</span></td>
          <td><Status kind="session" :value="s.status" /></td>
          <td><Status v-if="s.status !== 'ENDED'" kind="liveness" :value="s.liveness" /><span v-else class="dim">{{ s.endReason }}</span></td>
          <td class="ellipsis dim" style="max-width:220px" :title="s.currentStep">{{ s.currentStep ?? '—' }}</td>
          <td class="dim">{{ ago(s.startedAt) }}</td>
          <td class="dim">{{ ago(s.lastHeartbeatAt ?? s.lastActivityAt) }}</td>
          <td class="mono dim">{{ s.gitBranch ?? '—' }}</td>
          <td><Status kind="integration" :value="s.integrationLevel" /></td>
        </tr>
      </tbody>
    </table>
    <Empty v-else :text="empty ?? 'No sessions.'" />
  </div>
</template>
