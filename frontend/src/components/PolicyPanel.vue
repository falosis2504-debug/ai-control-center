<script setup lang="ts">
import { codeLabel } from '../meta'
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
  try { body = JSON.parse(text.value) } catch (e: any) { toast('JSON 형식 오류 · ' + e.message, 'bad'); return }
  try { await api.post('/policies', { scope: scope.value, projectId: scope.value === 'PROJECT' ? projectId.value : null, body, note: note.value }); toast('정책 버전을 발행했습니다.'); note.value = ''; load() }
  catch (e: any) { toast(e.code + ': ' + e.message, 'bad') }
}
</script>
<template>
  <div class="grid" style="grid-template-columns: minmax(0, 1fr) minmax(0, 1fr)">
    <section>
      <div class="row" style="margin-bottom:8px"><select v-model="projectId" class="input" aria-label="프로젝트"><option value="">전역만</option><option v-for="p in projects" :key="p.id" :value="p.id">{{ p.key }}</option></select>
        <span class="dim">전역 → 프로젝트 → 작업 순서로 재정의합니다.</span></div>
      <div class="tbl-wrap" tabindex="0" role="region" aria-label="정책 버전"><table class="tbl"><thead><tr><th>적용 범위</th><th>버전</th><th>메모</th><th>작성자</th><th>일시</th><th></th></tr></thead>
        <tbody><tr v-for="v in versions" :key="v.id" style="cursor:default"><td><span class="tag">{{ codeLabel(v.scope) }}</span></td><td class="num">v{{ v.version }}</td><td class="ellipsis">{{ v.note }}</td>
          <td class="mono dim">{{ v.createdBy }}</td><td class="dim">{{ ago(v.createdAt) }}</td><td><button class="btn sm" @click="edit(v)">새 버전으로 편집</button></td></tr></tbody></table></div>
      <h4 class="dim" style="margin:12px 0 4px">적용 중인 정책 {{ effective ? JSON.stringify(effective.refs) : '' }}</h4>
      <pre class="code" style="max-height:300px">{{ effective ? JSON.stringify(effective.body, null, 2) : '…' }}</pre>
    </section>
    <section v-if="ui.me?.role === 'OPERATOR'">
      <div class="row" style="margin-bottom:8px"><div class="seg" role="group" aria-label="적용 범위"><button :aria-pressed="scope === 'PROJECT'" @click="scope = 'PROJECT'">프로젝트</button><button :aria-pressed="scope === 'GLOBAL'" @click="scope = 'GLOBAL'">전역</button></div>
        <span v-if="scope === 'PROJECT' && !projectId" class="tag warn">프로젝트 선택</span></div>
      <textarea v-model="text" class="input mono" rows="18" style="width:100%" aria-label="정책 JSON" spellcheck="false" />
      <div class="row" style="margin-top:6px"><input v-model="note" class="input grow" placeholder="변경 사유 (감사 로그에 기록)" aria-label="변경 사유" />
        <button class="btn primary" :disabled="scope === 'PROJECT' && !projectId" @click="publish">새 버전 발행</button></div>
      <p class="dim" style="font-size:12px">Keys: budget{amount,currency,warnPct,hard}, taskBudget, limits{maxConcurrentRuns,maxAttempts,maxRunSeconds,maxToolCalls,failuresBeforeEscalation,runReserve},
        completion{TYPE:[TEST|BUILD|LINT|SECURITY_SCAN|ARTIFACT], acceptReported}, models{allowed,byRisk{HIGH,MEDIUM,LOW},fallback}, review{maxQueuePerReviewer}, commandRules[{id,pattern,action:DENY|ASK,reason}].
        에이전트는 정책을 발행할 수 없습니다. 공유 컨텍스트는 정책에 반영되지 않습니다.</p>
    </section>
    <p v-else class="dim">운영자가 정책 버전을 발행할 수 있습니다.</p>
  </div>
</template>
