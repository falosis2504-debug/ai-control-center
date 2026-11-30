<script setup lang="ts">
import { ref, onMounted } from 'vue'
import { api } from '../api'
import { toast } from '../ui'
const props = defineProps<{ projectId: string }>()
const emit = defineEmits<{ done: [] }>()
const humans = ref<any[]>([])
const f = ref({ title: '', description: '', priority: 'P2', status: 'READY', checklist: '', dependsOn: '', acceptanceCriteria: '', requiresReview: false, human: '' })
onMounted(async () => { humans.value = await api.get('/humans') })
async function submit() {
  const body: any = { projectId: props.projectId, title: f.value.title, description: f.value.description || null, priority: f.value.priority, status: f.value.status,
    checklist: f.value.checklist.split('\n').map(s => s.trim()).filter(Boolean), dependsOn: f.value.dependsOn.split(/[,\s]+/).filter(Boolean),
    acceptanceCriteria: f.value.acceptanceCriteria || null, requiresReview: f.value.requiresReview }
  if (f.value.human) { body.assigneeType = 'HUMAN'; body.assigneeId = f.value.human }
  try { const t = await api.post('/tasks', body); toast(t.key + ' created' + (t.warnings ? ' — possible duplicate!' : ''), t.warnings ? 'bad' : 'ok'); emit('done') }
  catch (e: any) { toast(e.code + ': ' + e.message, 'bad') }
}
</script>
<template>
  <form class="card card-pad grid" style="grid-template-columns: 1fr 1fr; margin-top:12px" @submit.prevent="submit">
    <input v-model="f.title" class="input" style="grid-column: span 2" placeholder="Title" required aria-label="Title" />
    <textarea v-model="f.description" class="input" rows="2" placeholder="Purpose / description" aria-label="Description" />
    <textarea v-model="f.acceptanceCriteria" class="input" rows="2" placeholder="Acceptance criteria" aria-label="Acceptance criteria" />
    <textarea v-model="f.checklist" class="input" rows="3" placeholder="Checklist — one item per line (drives progress)" aria-label="Checklist" />
    <div class="grid" style="gap:8px">
      <div class="row"><select v-model="f.priority" class="input" aria-label="Priority"><option>P0</option><option>P1</option><option>P2</option><option>P3</option></select>
        <select v-model="f.status" class="input" aria-label="Initial status"><option>READY</option><option>BACKLOG</option></select>
        <select v-model="f.human" class="input grow" aria-label="Assign to human"><option value="">AI / unassigned</option><option v-for="h in humans" :key="h.id" :value="h.id">👤 {{ h.name }}</option></select></div>
      <input v-model="f.dependsOn" class="input mono" placeholder="Depends on (keys, e.g. ACC-3 ACC-4)" aria-label="Depends on" />
      <label class="row"><input v-model="f.requiresReview" type="checkbox" /> Requires human review before DONE</label>
      <div class="row"><span class="grow" /><button type="button" class="btn" @click="emit('done')">Cancel</button><button class="btn primary">Create task</button></div>
    </div>
  </form>
</template>
