<script setup lang="ts">
import { codeLabel } from '../meta'
import { ref, onMounted } from 'vue'
import { api } from '../api'
import { onLive } from '../live'
import { openPanel, toast } from '../ui'
import { ago } from '../meta'
import TaskTable from '../components/TaskTable.vue'
import Status from '../components/Status.vue'
import Empty from '../components/Empty.vue'

const d = ref<any>(null)
async function load() { d.value = await api.get('/my-actions') }
onMounted(load)
onLive(load)
async function quick(a: any, decision: string) {
  try { await api.post(`/approvals/${a.id}/resolve`, { decision }); toast(a.title + ' → ' + decision.toLowerCase()); load() }
  catch (e: any) { toast(e.code + ': ' + e.message, 'bad') }
}
async function resolveConflict(c: any) { await api.post(`/conflicts/${c.id}/resolve`, { status: 'RESOLVED' }); load() }
</script>
<template>
  <div class="page">
    <div class="page-h"><h1>내 처리함 <span class="dim" style="font-weight:400">사용자 개입이 필요한 일</span></h1></div>
    <Empty v-if="!d" loading :rows="8" />
    <template v-else>
      <section class="section">
        <h2>승인 대기 <span class="tag" :class="d.approvals.length ? 'warn' : ''">{{ d.approvals.length }}</span></h2>
        <div class="tbl-wrap">
          <table v-if="d.approvals.length" class="tbl">
            <thead><tr><th>유형</th><th style="width:38%">요청</th><th>프로젝트</th><th>작업</th><th>요청자</th><th>대기</th><th>처리</th></tr></thead>
            <tbody><tr v-for="a in d.approvals" :key="a.id" tabindex="0" @click="openPanel({ type: 'approval', id: a.id })" @keydown.enter="openPanel({ type: 'approval', id: a.id })">
              <td><span class="tag warn">{{ codeLabel(a.kind) }}</span></td><td class="ellipsis"><b>{{ a.title }}</b> <span class="dim">{{ a.detail }}</span></td><td>{{ a.projectKey }}</td>
              <td class="mono">{{ a.taskKey ?? '—' }}</td><td>⚙ {{ a.agentName ?? '?' }}</td><td class="dim">{{ ago(a.createdAt) }}</td>
              <td @click.stop><template v-if="!a.options?.length"><button class="btn sm primary" @click="quick(a, 'APPROVED')">승인</button> <button class="btn sm danger" @click="quick(a, 'REJECTED')">반려</button></template>
                <button v-else class="btn sm" @click="openPanel({ type: 'approval', id: a.id })">선택…</button></td></tr></tbody>
          </table>
          <Empty v-else text="승인 대기 중인 요청이 없습니다." />
        </div>
      </section>
      <section class="section"><h2>사용자 담당 작업 <span class="tag">{{ d.humanTasks.length }}</span></h2><TaskTable :rows="d.humanTasks" show-project empty="사람에게 배정된 작업이 없습니다." /></section>
      <section class="section"><h2>검토 대기 <span class="dim" style="text-transform:none;letter-spacing:0">· 작업 상세에서 담당자가 승인 또는 반려합니다.</span></h2><TaskTable :rows="d.review" show-project empty="검토 대기 작업이 없습니다." /></section>
      <section class="section"><h2>검증 중 <span class="dim" style="text-transform:none;letter-spacing:0">· acc verify 또는 CI 검증이 필요합니다.</span></h2><TaskTable :rows="d.verifying" show-project empty="검증 대기 작업이 없습니다." /></section>
      <section class="section"><h2>개입 요청: 차단 · 실패 · 입력 대기</h2><TaskTable :rows="d.blocked" show-project empty="차단된 작업이 없습니다." /></section>
      <section class="section"><h2>재배정 필요</h2><TaskTable :rows="d.orphaned" show-project empty="재배정할 작업이 없습니다." /></section>
      <section class="section"><h2>충돌</h2>
        <div class="tbl-wrap">
          <table v-if="d.conflicts.length" class="tbl"><thead><tr><th>유형</th><th>대상</th><th>프로젝트</th><th>상세 내용</th><th>탐지 일시</th><th></th></tr></thead>
            <tbody><tr v-for="c in d.conflicts" :key="c.id"><td><span class="tag warn">{{ codeLabel(c.kind) }}</span></td><td class="mono">{{ c.subject }}</td><td>{{ c.projectKey }}</td>
              <td class="ellipsis dim" :title="JSON.stringify(c.detail)">{{ JSON.stringify(c.detail) }}</td><td class="dim">{{ ago(c.createdAt) }}</td>
              <td><button class="btn sm" @click="resolveConflict(c)">해결 처리</button></td></tr></tbody></table>
          <Empty v-else text="미해결 충돌이 없습니다." />
        </div>
      </section>
    </template>
  </div>
</template>
