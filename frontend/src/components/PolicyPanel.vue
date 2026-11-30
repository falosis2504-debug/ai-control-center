<script setup lang="ts">
// Versioned policy: GLOBAL (common security/cost rules) and PROJECT layers. Publishing creates a new version; runs snapshot it.
import { onMounted, ref, watch } from 'vue'
import { api, qs } from '../api'
import { ui, toast } from '../ui'
import { ago } from '../meta'
const projects = ref<any[]>([]); const projectId = ref(''); const versions = ref<any[]>([]); const effective = ref<any>(null)
const scope = ref<'GLOBAL' | 'PROJECT'>('PROJECT'); const text = ref('{\n  "budget": {"amount": 50, "currency": "USD", "warnPct": 80, "hard": true}\n}'); const note = ref('')
async function load() {
  versions.value = await api.get('/policies' + qs({ projectId: projectId.value }))
  effective.value = await api.get('/policies/effective' + qs({ projectId: projectId.value }))
}
onMounted(async () => { projects.value = await api.get('/projects'); load() })
watch(projectId, load)
function edit(v: any) { scope.value = v.scope; text.value = JSON.stringify(v.body, null, 2) }
async function publish() {
  let body
  try { body = JSON.parse(text.value) } catch (e: any) { toast('Invalid JSON: ' + e.message, 'bad'); return }
  try { await api.post('/policies', { scope: scope.value, projectId: scope.value === 'PROJECT' ? projectId.value : null, body, note: note.value }); toast('Policy version published'); note.value = ''; load() }
  catch (e: any) { toast(e.code + ': ' + e.message, 'bad') }
}
</script>
<template>
  <div class="grid" style="grid-template-columns: minmax(0, 1fr) minmax(0, 1fr)">
    <section>
      <div class="row" style="margin-bottom:8px"><select v-model="projectId" class="input" aria-label="Project"><option value="">(global only)</option><option v-for="p in projects" :key="p.id" :value="p.id">{{ p.key }}</option></select>
        <span class="dim">Effective = global ⊕ project ⊕ task overrides</span></div>
      <div class="tbl-wrap" tabindex="0" role="region" aria-label="Policy versions"><table class="tbl"><thead><tr><th>Scope</th><th>Version</th><th>Note</th><th>By</th><th>When</th><th></th></tr></thead>
        <tbody><tr v-for="v in versions" :key="v.id" style="cursor:default"><td><span class="tag">{{ v.scope }}</span></td><td class="num">v{{ v.version }}</td><td class="ellipsis">{{ v.note }}</td>
          <td class="mono dim">{{ v.createdBy }}</td><td class="dim">{{ ago(v.createdAt) }}</td><td><button class="btn sm" @click="edit(v)">Edit as new</button></td></tr></tbody></table></div>
      <h4 class="dim" style="margin:12px 0 4px">Effective policy {{ effective ? JSON.stringify(effective.refs) : '' }}</h4>
      <pre class="code" style="max-height:300px">{{ effective ? JSON.stringify(effective.body, null, 2) : '…' }}</pre>
    </section>
    <section v-if="ui.me?.role === 'OPERATOR'">
      <div class="row" style="margin-bottom:8px"><div class="seg" role="group" aria-label="Scope"><button :aria-pressed="scope === 'PROJECT'" @click="scope = 'PROJECT'">Project</button><button :aria-pressed="scope === 'GLOBAL'" @click="scope = 'GLOBAL'">Global</button></div>
        <span v-if="scope === 'PROJECT' && !projectId" class="tag warn">select a project</span></div>
      <textarea v-model="text" class="input mono" rows="18" style="width:100%" aria-label="Policy JSON" spellcheck="false" />
      <div class="row" style="margin-top:6px"><input v-model="note" class="input grow" placeholder="change note (audited)" aria-label="Change note" />
        <button class="btn primary" :disabled="scope === 'PROJECT' && !projectId" @click="publish">Publish new version</button></div>
      <p class="dim" style="font-size:12px">Keys: budget{amount,currency,warnPct,hard}, taskBudget, limits{maxConcurrentRuns,maxAttempts,maxRunSeconds,maxToolCalls,failuresBeforeEscalation,runReserve},
        completion{TYPE:[TEST|BUILD|LINT|SECURITY_SCAN|ARTIFACT], acceptReported}, models{allowed,byRisk{HIGH,MEDIUM,LOW},fallback}, review{maxQueuePerReviewer}, commandRules[{id,pattern,action:DENY|ASK,reason}].
        Agents cannot publish policy; agent-written context never becomes policy.</p>
    </section>
    <p v-else class="dim">Only operators publish policy versions.</p>
  </div>
</template>
