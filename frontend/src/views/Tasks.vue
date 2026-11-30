<script setup lang="ts">
import { ref, onMounted, computed, watch } from 'vue'
import { useRoute, useRouter } from 'vue-router'
import { api, qs } from '../api'
import { onLive } from '../live'
import { ui, openPanel } from '../ui'
import { TASK_STATUS, TASK_ORDER, PHASES } from '../meta'
import { toast } from '../ui'
import TaskTable from '../components/TaskTable.vue'
import Status from '../components/Status.vue'
import Who from '../components/Who.vue'
import Progress from '../components/Progress.vue'
import Empty from '../components/Empty.vue'

const route = useRoute(); const router = useRouter()
const view = ref<'table' | 'kanban' | 'deps'>((route.query.view as any) ?? 'table')
const projects = ref<any[]>([]); const agents = ref<any[]>([])
const q0 = route.query
const f = ref({ projectId: String(q0.projectId ?? ''), status: String(q0.status ?? ''), priority: String(q0.priority ?? ''), assigneeType: String(q0.assigneeType ?? ''),
  provider: String(q0.provider ?? ''), q: String(q0.q ?? ''), remaining: q0.remaining === 'true', reviewerId: String(q0.reviewerId ?? ''), ownerId: String(q0.ownerId ?? ''), risk: String(q0.risk ?? '') })
// saved views (server-side, per user); a default view applies when the page opens without explicit filters
const views = ref<any[]>([])
const appliedView = ref<string | null>(null)
const viewName = ref('')
async function loadViews() { views.value = await api.get('/views?route=tasks') }
function clearView() { appliedView.value = null; Object.assign(f.value, { projectId: '', status: '', priority: '', assigneeType: '', provider: '', q: '', remaining: false, reviewerId: '', ownerId: '', risk: '' }) }
function applyView(v: any) { appliedView.value = v.name; Object.assign(f.value, { projectId: '', status: '', priority: '', assigneeType: '', provider: '', q: '', remaining: false, reviewerId: '', ownerId: '', risk: '' }, v.query.filters ?? {}); if (v.query.view) view.value = v.query.view }
async function saveView(isDefault: boolean) {
  const name = viewName.value.trim() || (isDefault ? 'default' : '')
  if (!name) { toast('Name the view first', 'bad'); return }
  await api.post('/views', { name, route: 'tasks', isDefault, query: { filters: f.value, view: view.value } })
  viewName.value = ''; await loadViews(); toast('View saved' + (isDefault ? ' as default' : ''))
}
async function deleteView(v: any) { await api.del('/views/' + v.id); await loadViews() }
function setPhase(ph: string) { f.value.status = ph ? PHASES[ph].statuses.join(',') : '' }
const rows = ref<any[] | null>(null)
const graph = ref<any[]>([])

async function load() {
  const params: any = { ...f.value, remaining: f.value.remaining ? 'true' : '' }
  rows.value = await api.get('/tasks' + qs(params))
  if (view.value === 'deps') graph.value = await api.get('/tasks/graph' + qs({ projectId: f.value.projectId }))
}
onMounted(async () => {
  [projects.value, agents.value] = await Promise.all([api.get('/projects'), api.get('/providers')])
  await loadViews()
  const explicit = Object.keys(route.query).some(k => k !== 'view')
  const def = views.value.find(v => v.isDefault)
  if (!explicit && def) applyView(def)
  load()
})
let t: number | undefined
watch(f, () => { clearTimeout(t); t = window.setTimeout(load, 200); router.replace({ query: { view: view.value, ...Object.fromEntries(Object.entries(f.value).filter(([, v]) => v).map(([k, v]) => [k, String(v)])) } }) }, { deep: true })
watch(view, v => { router.replace({ query: { ...route.query, view: v } }); load() })
onLive(load, m => m.eventType.startsWith('task') || m.eventType.startsWith('approval') || m.eventType.startsWith('handoff'))

const columns = computed(() => TASK_ORDER.filter(s => s !== 'CANCELLED').map(s => ({ s, items: (rows.value ?? []).filter(r => r.status === s) })))

// dependency view: tasks grouped into levels (0 = no deps) — same data, no duplication
const levels = computed(() => {
  const list = rows.value ?? []
  const byId = new Map(list.map(r => [r.id, r]))
  const deps = new Map<string, string[]>()
  graph.value.forEach(e => { if (byId.has(e.fromId)) deps.set(e.fromId, [...(deps.get(e.fromId) ?? []), e.toId]) })
  const lvl = new Map<string, number>()
  const depth = (id: string, seen = new Set<string>()): number => {
    if (lvl.has(id)) return lvl.get(id)!
    if (seen.has(id)) return 0
    seen.add(id)
    const d = (deps.get(id) ?? []).filter(x => byId.has(x)).map(x => depth(x, seen) + 1)
    const v = d.length ? Math.max(...d) : 0
    lvl.set(id, v); return v
  }
  list.forEach(r => depth(r.id))
  const out: any[][] = []
  list.forEach(r => { const l = lvl.get(r.id) ?? 0; (out[l] ??= []).push({ ...r, deps: (deps.get(r.id) ?? []).map(x => byId.get(x)?.key ?? '…') }) })
  return out
})
</script>
<template>
  <div class="page">
    <div class="page-h">
      <h1>Tasks</h1>
      <div class="seg" role="group" aria-label="View">
        <button :aria-pressed="view === 'table'" @click="view = 'table'">☰ Table</button>
        <button :aria-pressed="view === 'kanban'" @click="view = 'kanban'">▥ Kanban</button>
        <button :aria-pressed="view === 'deps'" @click="view = 'deps'">⛓ Dependencies</button>
      </div>
      <span class="dim">{{ rows?.length ?? '…' }} tasks</span>
      <span class="grow" />
      <div class="row" role="group" aria-label="Saved views">
        <select class="input" aria-label="Apply saved view" @change="(e: any) => { const v = views.find(x => x.id === e.target.value); if (v) applyView(v); e.target.value = '' }">
          <option value="">Saved views…</option><option v-for="v in views" :key="v.id" :value="v.id">{{ v.isDefault ? '★ ' : '' }}{{ v.name }}</option></select>
        <input v-model="viewName" class="input" placeholder="view name" aria-label="View name" style="width:120px" />
        <button class="btn sm" @click="saveView(false)">Save</button><button class="btn sm" title="Open this view by default" @click="saveView(true)">★ Default</button>
        <button v-if="views.length" class="btn sm ghost" title="Delete last applied/first view" @click="deleteView(views[views.length - 1])">✕</button>
      </div>
    </div>
    <div v-if="appliedView" class="banner warn" role="status" style="margin-bottom:8px">★ Saved view “{{ appliedView }}” is applied (your default for this page).
      <button class="btn sm" @click="clearView">Show all tasks</button></div>
    <div class="row wrap" style="margin-bottom:8px" role="group" aria-label="Phase">
      <button v-for="(m, k) in PHASES" :key="k" class="btn sm" :aria-pressed="f.status === m.statuses.join(',')" @click="setPhase(f.status === m.statuses.join(',') ? '' : String(k))">
        <span aria-hidden="true">{{ m.glyph }}</span>{{ m.ko }}</button>
      <button class="btn sm" :aria-pressed="f.reviewerId === 'me'" @click="f.reviewerId = f.reviewerId === 'me' ? '' : 'me'">◎ 내가 검토</button>
      <button class="btn sm" :aria-pressed="f.ownerId === 'me'" @click="f.ownerId = f.ownerId === 'me' ? '' : 'me'">👤 내 소유</button>
      <select v-model="f.risk" class="input" aria-label="Risk"><option value="">Any risk</option><option>HIGH</option><option>MEDIUM</option><option>LOW</option></select>
    </div>
    <div class="row wrap" style="margin-bottom:10px" role="search">
      <input v-model="f.q" class="input" placeholder="Filter title / key" aria-label="Filter by title or key" style="width:200px" />
      <select v-model="f.projectId" class="input" aria-label="Project"><option value="">All projects</option><option v-for="p in projects" :key="p.id" :value="p.id">{{ p.key }} · {{ p.name }}</option></select>
      <select v-model="f.status" class="input" aria-label="Status"><option value="">Any status</option><option v-for="s in TASK_ORDER" :key="s" :value="s">{{ TASK_STATUS[s].label }}</option>
        <option value="BLOCKED,FAILED">Blocked or failed</option><option value="WAITING_APPROVAL,WAITING_INPUT">Waiting on human</option></select>
      <select v-model="f.priority" class="input" aria-label="Priority"><option value="">Any priority</option><option>P0</option><option>P1</option><option>P2</option><option>P3</option></select>
      <select v-model="f.assigneeType" class="input" aria-label="Assignee type"><option value="">Anyone</option><option value="AGENT">⚙ AI</option><option value="HUMAN">👤 Human</option><option value="NONE">Unassigned</option></select>
      <select v-model="f.provider" class="input" aria-label="AI provider"><option value="">Any AI</option><option v-for="a in agents" :key="a.id" :value="a.id">{{ a.name }}</option></select>
      <label class="row"><input v-model="f.remaining" type="checkbox" /> 잔여만 (remaining)</label>
    </div>

    <TaskTable v-if="view === 'table'" :rows="rows" show-project />

    <div v-else-if="view === 'kanban'" class="kanban">
      <Empty v-if="!rows" loading />
      <section v-for="c in columns" v-else :key="c.s" class="kcol" :aria-label="TASK_STATUS[c.s].label">
        <header><Status :value="c.s" /><span class="dim num">{{ c.items.length }}</span></header>
        <button v-for="t in c.items" :key="t.id" class="kcard" :aria-current="ui.panel?.id === t.id" @click="openPanel({ type: 'task', id: t.id })">
          <div class="row"><span class="mono dim">{{ t.key }}</span><span class="prio" :class="t.priority">{{ t.priority }}</span><span class="grow" /><span v-if="t.orphaned" class="tag warn">orphaned</span><span v-if="t.pendingApprovals" class="tag warn">⏸</span></div>
          <div class="kt">{{ t.title }}</div>
          <div class="row" style="font-size:12px"><Who :type="t.assigneeType" :name="t.assigneeName" /></div>
          <Progress :p="t.progress" />
        </button>
        <div v-if="!c.items.length" class="dim" style="padding:8px;font-size:12px">—</div>
      </section>
    </div>

    <div v-else class="deps">
      <Empty v-if="!rows" loading />
      <div v-else-if="!f.projectId" class="banner warn">Pick a project to see its dependency graph clearly (showing all).</div>
      <section v-for="(lv, i) in levels" :key="i" class="dcol">
        <header class="dim">{{ i === 0 ? 'No prerequisites' : 'Level ' + i }}</header>
        <button v-for="t in lv" :key="t.id" class="kcard" @click="openPanel({ type: 'task', id: t.id })">
          <div class="row"><span class="mono">{{ t.key }}</span><Status :value="t.status" /></div>
          <div class="kt">{{ t.title }}</div>
          <div v-if="t.deps.length" class="dim" style="font-size:12px">⛓ needs {{ t.deps.join(', ') }}</div>
        </button>
      </section>
    </div>
  </div>
</template>
<style>
.kanban, .deps { display: flex; gap: 10px; overflow-x: auto; align-items: flex-start; padding-bottom: 10px; }
.kcol, .dcol { flex: 0 0 250px; background: var(--bg-1); border: 1px solid var(--line); border-radius: var(--r); padding: 6px; max-height: calc(100vh - 210px); overflow-y: auto; }
.kcol header, .dcol header { display: flex; justify-content: space-between; align-items: center; padding: 4px 4px 8px; font-size: 12px; position: sticky; top: -6px; background: var(--bg-1); }
.kcard { display: flex; flex-direction: column; gap: 5px; width: 100%; text-align: left; background: var(--bg-2); border: 1px solid var(--line); border-radius: var(--r); padding: 8px; margin-bottom: 6px; cursor: pointer; }
.kcard:hover { border-color: var(--line-2); }
.kcard[aria-current="true"] { border-color: var(--accent); }
.kt { font-weight: 550; line-height: 1.3; }
</style>
