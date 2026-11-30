<script setup lang="ts">
import { codeLabel } from '../meta'
import { ref, onMounted } from 'vue'
import { useRouter } from 'vue-router'
import { api } from '../api'
import { onLive } from '../live'
import { toast, ui } from '../ui'
import { ago, fmtNum, usd } from '../meta'
import Empty from '../components/Empty.vue'

const rows = ref<any[] | null>(null)
const router = useRouter()
const creating = ref(false)
const f = ref({ key: '', name: '', goal: '', repoPath: '', phase: '' })
async function load() { rows.value = await api.get('/projects') }
onMounted(load)
onLive(load, m => !!m.projectId)
async function create() {
  try { const p = await api.post('/projects', f.value); toast('프로젝트 ' + p.key + ' 생성 완료'); creating.value = false; router.push('/projects/' + p.key) }
  catch (e: any) { toast(e.code + ': ' + e.message, 'bad') }
}
</script>
<template>
  <div class="page">
    <div class="page-h"><h1>프로젝트</h1><span class="grow" /><button v-if="ui.me?.role !== 'VIEWER'" class="btn primary" @click="creating = !creating">+ 새 프로젝트</button></div>
    <form v-if="creating" class="card card-pad grid" style="grid-template-columns: 120px 1fr 1fr; margin-bottom:12px" @submit.prevent="create">
      <input v-model="f.key" class="input" placeholder="키" required pattern="[A-Za-z][A-Za-z0-9]{1,9}" aria-label="프로젝트 키" />
      <input v-model="f.name" class="input" placeholder="이름" required aria-label="이름" />
      <input v-model="f.repoPath" class="input mono" placeholder="저장소 경로 (작업 디렉터리로 세션 연결)" aria-label="저장소 경로" />
      <input v-model="f.goal" class="input" style="grid-column: span 2" placeholder="목표" aria-label="목표" />
      <div class="row"><input v-model="f.phase" class="input grow" placeholder="단계" aria-label="단계" /><button class="btn primary">만들기</button></div>
    </form>
    <div class="tbl-wrap">
      <Empty v-if="!rows" loading />
      <table v-else-if="rows.length" class="tbl">
        <thead><tr><th>키</th><th>이름</th><th>상태</th><th>단계</th><th>완료율</th><th>잔여</th><th>실행 중</th><th>차단</th><th>승인 요청</th><th>AI / 세션</th><th>충돌</th><th>토큰</th><th>비용</th><th>수정 일시</th></tr></thead>
        <tbody>
          <tr v-for="p in rows" :key="p.id" tabindex="0" @click="router.push('/projects/' + p.key)" @keydown.enter="router.push('/projects/' + p.key)">
            <td class="mono"><b>{{ p.key }}</b></td><td>{{ p.name }}</td><td><span class="tag">{{ codeLabel(p.status) }}</span></td><td class="dim">{{ p.phase ?? '—' }}</td>
            <td><span class="prog"><span class="bar"><i :style="{ width: (p.taskTotal ? p.taskDone * 100 / p.taskTotal : 0) + '%' }" /></span><span class="num">{{ p.taskDone }}/{{ p.taskTotal }}</span></span></td>
            <td class="num">{{ p.taskRemaining }}</td><td class="num">{{ p.taskRunning }}</td>
            <td><span v-if="p.taskBlocked" class="tag bad">{{ p.taskBlocked }}</span><span v-else class="dim">0</span></td>
            <td><span v-if="p.approvalsPending" class="tag warn">{{ p.approvalsPending }}</span><span v-else class="dim">0</span></td>
            <td class="num">{{ p.agentsActive }} / {{ p.sessionsActive }}</td>
            <td><span v-if="p.conflictsOpen" class="tag warn">{{ p.conflictsOpen }}</span><span v-else class="dim">0</span></td>
            <td class="num">{{ fmtNum(p.tokensTotal) }}</td><td class="num dim">{{ usd(p.costUsd) }}</td><td class="dim">{{ ago(p.updatedAt) }}</td>
          </tr>
        </tbody>
      </table>
      <Empty v-else text="등록된 프로젝트가 없습니다." />
    </div>
  </div>
</template>
