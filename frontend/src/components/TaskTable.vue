<script setup lang="ts">
import { codeLabel } from '../meta'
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
      <thead><tr><th>키</th><th v-if="showProject">프로젝트</th><th>상태</th><th>우선도</th><th style="width:34%">제목</th><th>담당자</th><th>다음 단계</th><th>진행률</th><th>신호</th><th>수정 일시</th></tr></thead>
      <tbody>
        <tr v-for="(t, i) in rows" :key="t.id" tabindex="0" :aria-selected="ui.panel?.id === t.id" @click="openPanel({ type: 'task', id: t.id })" @keydown="key($event, i)">
          <td class="mono">{{ t.key }}</td>
          <td v-if="showProject" class="dim">{{ t.projectKey }}</td>
          <td><Status :value="t.status" /></td>
          <td><span class="prio" :class="t.priority">{{ t.priority }}</span></td>
          <td class="ellipsis" :title="t.title">{{ t.title }}</td>
          <td><Who :type="t.assigneeType" :name="t.assigneeName" :provider="t.assigneeProvider" /></td>
          <td class="dim ellipsis" style="max-width:180px" :title="t.nextAction ?? ''">{{ codeLabel(t.nextActor) }}</td>
          <td><Progress :p="t.progress" /></td>
          <td>
            <span v-if="t.orphaned" class="tag warn" title="실행 권한 만료 또는 세션 종료">재배정 필요</span>
            <span v-if="t.unmetDependencies" class="tag" :title="t.unmetDependencies + '개 선행 작업 미완료'">⛓ {{ t.unmetDependencies }}</span>
            <span v-if="t.pendingApprovals" class="tag warn">⏸ {{ t.pendingApprovals }}</span>
            <span v-if="t.activeSessions" class="tag" :title="t.activeSessions + '개 활성 세션'">⚙ {{ t.activeSessions }}</span>
            <span v-if="t.activeRun?.cancelRequestedAt" class="tag warn" :title="t.activeRun.cancelReason">⏹ 중단 요청됨</span>
            <span v-if="t.lastVerification" class="tag" :class="t.lastVerification.status === 'PASSED' ? '' : 'bad'" :title="t.lastVerification.provenance">
              {{ t.lastVerification.status === 'PASSED' ? '✓' : '✕' }} {{ codeLabel(t.lastVerification.kind) }}</span>
            <span v-if="t.attempts > 1" class="tag" :title="t.attempts + '회 실행'">#{{ t.attempts }}</span>
          </td>
          <td class="dim">{{ ago(t.updatedAt) }}</td>
        </tr>
      </tbody>
    </table>
    <Empty v-else :text="empty ?? '조건에 맞는 작업이 없습니다.'" />
  </div>
</template>
