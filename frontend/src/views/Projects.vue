<script setup lang="ts">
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
  try { const p = await api.post('/projects', f.value); toast('Project ' + p.key + ' created'); creating.value = false; router.push('/projects/' + p.key) }
  catch (e: any) { toast(e.code + ': ' + e.message, 'bad') }
}
</script>
<template>
  <div class="page">
    <div class="page-h"><h1>Projects</h1><span class="grow" /><button v-if="ui.me?.role !== 'VIEWER'" class="btn primary" @click="creating = !creating">+ New project</button></div>
    <form v-if="creating" class="card card-pad grid" style="grid-template-columns: 120px 1fr 1fr; margin-bottom:12px" @submit.prevent="create">
      <input v-model="f.key" class="input" placeholder="KEY" required pattern="[A-Za-z][A-Za-z0-9]{1,9}" aria-label="Project key" />
      <input v-model="f.name" class="input" placeholder="Name" required aria-label="Name" />
      <input v-model="f.repoPath" class="input mono" placeholder="Repo path (maps sessions by cwd)" aria-label="Repository path" />
      <input v-model="f.goal" class="input" style="grid-column: span 2" placeholder="Goal" aria-label="Goal" />
      <div class="row"><input v-model="f.phase" class="input grow" placeholder="Phase" aria-label="Phase" /><button class="btn primary">Create</button></div>
    </form>
    <div class="tbl-wrap">
      <Empty v-if="!rows" loading />
      <table v-else-if="rows.length" class="tbl">
        <thead><tr><th>Key</th><th>Name</th><th>Status</th><th>Phase</th><th>Completion</th><th>Remaining</th><th>Running</th><th>Blocked</th><th>Approvals</th><th>AI / Sessions</th><th>Conflicts</th><th>Tokens</th><th>Cost</th><th>Updated</th></tr></thead>
        <tbody>
          <tr v-for="p in rows" :key="p.id" tabindex="0" @click="router.push('/projects/' + p.key)" @keydown.enter="router.push('/projects/' + p.key)">
            <td class="mono"><b>{{ p.key }}</b></td><td>{{ p.name }}</td><td><span class="tag">{{ p.status }}</span></td><td class="dim">{{ p.phase ?? '—' }}</td>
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
      <Empty v-else text="No projects yet." />
    </div>
  </div>
</template>
