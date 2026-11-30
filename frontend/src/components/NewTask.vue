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
  try { const t = await api.post('/tasks', body); toast(t.key + ' 생성 완료' + (t.warnings ? ' · 중복 가능성 있음' : ''), t.warnings ? 'bad' : 'ok'); emit('done') }
  catch (e: any) { toast(e.code + ': ' + e.message, 'bad') }
}
</script>
<template>
  <form class="card card-pad grid" style="grid-template-columns: 1fr 1fr; margin-top:12px" @submit.prevent="submit">
    <input v-model="f.title" class="input" style="grid-column: span 2" placeholder="제목" required aria-label="제목" />
    <textarea v-model="f.description" class="input" rows="2" placeholder="목적 및 설명" aria-label="설명" />
    <textarea v-model="f.acceptanceCriteria" class="input" rows="2" placeholder="인수 기준" aria-label="인수 기준" />
    <textarea v-model="f.checklist" class="input" rows="3" placeholder="체크리스트 (한 줄에 한 항목, 진행률에 반영)" aria-label="체크리스트" />
    <div class="grid" style="gap:8px">
      <div class="row"><select v-model="f.priority" class="input" aria-label="우선순위"><option>P0</option><option>P1</option><option>P2</option><option>P3</option></select>
        <select v-model="f.status" class="input" aria-label="초기 상태"><option value="READY">실행 가능</option><option value="BACKLOG">미착수</option></select>
        <select v-model="f.human" class="input grow" aria-label="담당자 지정"><option value="">AI / 미배정</option><option v-for="h in humans" :key="h.id" :value="h.id">👤 {{ h.name }}</option></select></div>
      <input v-model="f.dependsOn" class="input mono" placeholder="선행 작업 키 (예: ACC-3 ACC-4)" aria-label="선행 작업" />
      <label class="row"><input v-model="f.requiresReview" type="checkbox" /> 완료 전 담당자 검토 필요</label>
      <div class="row"><span class="grow" /><button type="button" class="btn" @click="emit('done')">취소</button><button class="btn primary">작업 만들기</button></div>
    </div>
  </form>
</template>
