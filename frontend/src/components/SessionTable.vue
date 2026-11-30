<script setup lang="ts">
import { codeLabel } from '../meta'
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
      <thead><tr><th>프로젝트</th><th>호스트 / PID</th><th>AI</th><th>모델</th><th>세션</th><th>현재 작업</th><th>상태</th><th>연결 상태</th><th>단계</th><th>시작</th><th>마지막 신호</th><th>브랜치</th><th>연동 방식</th></tr></thead>
      <tbody>
        <tr v-for="s in rows" :key="s.id" tabindex="0" :aria-selected="ui.panel?.id === s.id" @click="openPanel({ type: 'session', id: s.id })" @keydown.enter="openPanel({ type: 'session', id: s.id })">
          <td>{{ s.projectKey ?? '—' }}</td>
          <td class="mono">{{ s.hostname ?? '—' }} · {{ s.pid ?? '—' }}</td>
          <td><b>{{ s.agentName }}</b> <span class="dim">{{ s.providerId }}</span></td>
          <td class="dim">{{ s.model ?? '—' }}</td>
          <td class="mono" :title="s.providerSessionId ?? s.id">{{ shortId(s.id) }}</td>
          <td class="ellipsis"><template v-if="current(s).length"><span class="mono">{{ current(s)[0].key }}</span> {{ current(s)[0].title }}<span v-if="current(s).length > 1" class="dim"> +{{ current(s).length - 1 }}</span></template><span v-else class="dim">—</span></td>
          <td><span v-if="s.integrationLevel === 'PROCESS' && s.status === 'ACTIVE'" class="tag">프로세스 실행 중</span><Status v-else kind="session" :value="s.status" /></td>
          <td><Status v-if="s.status !== 'ENDED'" kind="liveness" :value="s.liveness" /><span v-else class="dim">{{ codeLabel(s.endReason) }}</span></td>
          <td class="ellipsis dim" style="max-width:220px" :title="s.currentStep">{{ s.currentStep ?? '—' }}</td>
          <td class="dim">{{ ago(s.startedAt) }}</td>
          <td class="dim">{{ ago(s.lastHeartbeatAt ?? s.lastActivityAt) }}</td>
          <td class="mono dim">{{ s.gitBranch ?? '—' }}</td>
          <td><Status kind="integration" :value="s.integrationLevel" /></td>
        </tr>
      </tbody>
    </table>
    <Empty v-else :text="empty ?? '세션이 없습니다.'" />
  </div>
</template>
