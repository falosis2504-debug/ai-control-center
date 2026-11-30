<script setup lang="ts">
import { ui, openPanel } from '../ui'
import { ago } from '../meta'
import Status from './Status.vue'
import Progress from './Progress.vue'
import Who from './Who.vue'
import Empty from './Empty.vue'
const props = defineProps<{ rows: any[] | null; showProject?: boolean; empty?: string }>()
function key(e: KeyboardEvent, i: number) {
  const rows = (e.currentTarget as HTMLElement).parentElement!.children
  if (e.key === 'j' || e.key === 'ArrowDown') { (rows[i + 1] as HTMLElement)?.focus(); e.preventDefault() }
  if (e.key === 'k' || e.key === 'ArrowUp') { (rows[i - 1] as HTMLElement)?.focus(); e.preventDefault() }
  if (e.key === 'Enter') openPanel({ type: 'task', id: props.rows![i].id })
}
</script>
<template>
  <div class="tbl-wrap">
    <Empty v-if="!rows" loading />
    <table v-else-if="rows.length" class="tbl">
      <thead><tr><th>Key</th><th v-if="showProject">Project</th><th>Status</th><th>P</th><th style="width:34%">Title</th><th>Assignee</th><th>Next</th><th>Progress</th><th>Signals</th><th>Updated</th></tr></thead>
      <tbody>
        <tr v-for="(t, i) in rows" :key="t.id" tabindex="0" :aria-selected="ui.panel?.id === t.id" @click="openPanel({ type: 'task', id: t.id })" @keydown="key($event, i)">
          <td class="mono">{{ t.key }}</td>
          <td v-if="showProject" class="dim">{{ t.projectKey }}</td>
          <td><Status :value="t.status" /></td>
          <td><span class="prio" :class="t.priority">{{ t.priority }}</span></td>
          <td class="ellipsis" :title="t.title">{{ t.title }}</td>
          <td><Who :type="t.assigneeType" :name="t.assigneeName" :provider="t.assigneeProvider" /></td>
          <td class="dim ellipsis" style="max-width:180px" :title="t.nextAction ?? ''">{{ t.nextActor }}</td>
          <td><Progress :p="t.progress" /></td>
          <td>
            <span v-if="t.orphaned" class="tag warn" title="Lease expired / session ended">orphaned</span>
            <span v-if="t.unmetDependencies" class="tag" :title="t.unmetDependencies + ' unmet dependencies'">⛓ {{ t.unmetDependencies }}</span>
            <span v-if="t.pendingApprovals" class="tag warn">⏸ {{ t.pendingApprovals }}</span>
            <span v-if="t.activeSessions" class="tag" :title="t.activeSessions + ' active session(s)'">⚙ {{ t.activeSessions }}</span>
            <span v-if="t.activeRun?.cancelRequestedAt" class="tag warn" :title="t.activeRun.cancelReason">⏹ stop requested</span>
            <span v-if="t.lastVerification" class="tag" :class="t.lastVerification.status === 'PASSED' ? '' : 'bad'" :title="t.lastVerification.provenance">
              {{ t.lastVerification.status === 'PASSED' ? '✓' : '✕' }} {{ t.lastVerification.kind }}</span>
            <span v-if="t.attempts > 1" class="tag" :title="t.attempts + ' attempts'">#{{ t.attempts }}</span>
          </td>
          <td class="dim">{{ ago(t.updatedAt) }}</td>
        </tr>
      </tbody>
    </table>
    <Empty v-else :text="empty ?? 'No tasks match.'" />
  </div>
</template>
