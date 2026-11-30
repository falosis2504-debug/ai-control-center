<script setup lang="ts">
import { codeLabel } from '../meta'
import { ref, onMounted, watch } from 'vue'
import { useRoute, useRouter } from 'vue-router'
import { api } from '../api'
import { ui, toast } from '../ui'
import { ago } from '../meta'
import Status from '../components/Status.vue'
import Empty from '../components/Empty.vue'
import PolicyPanel from '../components/PolicyPanel.vue'

const route = useRoute(); const router = useRouter()
const tab = ref(String(route.query.tab ?? 'providers'))
const rows = ref<any[] | null>(null); const settings = ref<Record<string, string>>({}); const skillExec = ref<any[]>([])
const issued = ref<any>(null)
const tf = ref({ name: '', kind: 'AGENT', role: 'AGENT', projectId: '', label: '' })
const sf = ref({ key: '', value: '' })
const skf = ref({ name: '', description: '', location: '', providerScope: '*' })
async function load() {
  rows.value = null
  if (tab.value === 'providers') rows.value = await api.get('/providers')
  else if (tab.value === 'skills') { rows.value = await api.get('/skills'); skillExec.value = await api.get('/skill-executions') }
  else if (tab.value === 'tokens') rows.value = await api.get('/tokens')
  else if (tab.value === 'audit') rows.value = await api.get('/audit')
  else if (tab.value === 'prices') rows.value = await api.get('/prices')
  else if (tab.value === 'policy') rows.value = []
  else { settings.value = await api.get('/settings'); rows.value = [] }
}
onMounted(load)
watch(tab, () => { router.replace({ query: { tab: tab.value } }); load() })
async function issue() {
  try { issued.value = await api.post('/tokens', { ...tf.value, projectId: tf.value.projectId || null }); load() } catch (e: any) { toast(e.code + ': ' + e.message, 'bad') }
}
async function revoke(t: any) { if (confirm('토큰을 폐기할까요? ' + t.tokenPrefix + '… 이 토큰을 사용하는 에이전트의 접근이 중단됩니다.')) { await api.del('/tokens/' + t.id); load() } }
async function saveSetting(k: string, v: string) { try { settings.value = await api.put('/settings/' + encodeURIComponent(k), { value: v }); toast('저장 완료 · ' + k) } catch (e: any) { toast(e.message, 'bad') } }
const pf = ref({ model: '', provider: '', currency: 'USD', inputPerMtok: '', outputPerMtok: '', cacheReadPerMtok: '', cacheWritePerMtok: '', version: '', source: '', effectiveFrom: '' })
async function addPrice() {
  try { await api.post('/prices', Object.fromEntries(Object.entries(pf.value).filter(([, v]) => v !== ''))); toast('단가를 추가했습니다.'); load() } catch (e: any) { toast(e.code + ': ' + e.message, 'bad') }
}
async function trust(s: any, status: string) { try { await api.post(`/extensions/${s.id}/trust`, { status }); load() } catch (e: any) { toast(e.code + ': ' + e.message, 'bad') } }
async function addSkill() { try { await api.post('/skills', skf.value); skf.value = { name: '', description: '', location: '', providerScope: '*' }; load() } catch (e: any) { toast(e.message, 'bad') } }
const tabs = { providers: '공급자 관리', policy: '정책 버전', prices: '가격표', skills: '스킬 · MCP 공급망', settings: '실행 환경 설정', tokens: '보안 · 토큰', audit: '감사 로그' } as Record<string, string>
</script>
<template>
  <div class="page">
    <div class="page-h"><h1>설정</h1></div>
    <div class="tabs" role="tablist"><button v-for="(l, k) in tabs" :key="k" role="tab" :aria-selected="tab === k" @click="tab = String(k)">{{ l }}</button></div>
    <div v-if="ui.me?.role !== 'OPERATOR' && (tab === 'tokens' || tab === 'audit')" class="banner warn">운영자 권한이 필요합니다.</div>

    <div v-if="tab === 'providers'" class="tbl-wrap" tabindex="0" role="region" aria-label="공급자">
      <Empty v-if="!rows" loading />
      <table v-else class="tbl">
        <thead><tr><th>공급자</th><th>연동 수준</th><th>검증 여부</th><th>지원 기능</th><th>에이전트</th><th>활성 세션</th><th style="width:34%">검증 메모</th></tr></thead>
        <tbody><tr v-for="p in rows" :key="p.id"><td><b>{{ p.name }}</b> <span class="mono dim">{{ p.id }}</span></td><td><Status kind="integration" :value="p.integrationLevel" /></td>
          <td><span class="tag" :class="p.verified ? '' : 'warn'">{{ p.verified ? '✓ 검증됨' : '미검증' }}</span></td>
          <td class="mono dim ellipsis" :title="JSON.stringify(p.capabilities)">{{ Object.entries(p.capabilities).map(([k, v]) => k + '=' + v).join(' ') }}</td>
          <td class="num">{{ p.agents }}</td><td class="num">{{ p.activeSessions }}</td><td class="wrap dim" style="white-space:normal;padding:6px 10px">{{ p.verificationNote }}</td></tr></tbody>
      </table>
    </div>

    <PolicyPanel v-else-if="tab === 'policy'" />

    <template v-else-if="tab === 'prices'">
      <form v-if="ui.me?.role === 'OPERATOR'" class="row wrap" style="margin-bottom:10px" @submit.prevent="addPrice">
        <input v-model="pf.model" class="input mono" placeholder="모델 또는 접두어*" required aria-label="모델" />
        <input v-model="pf.provider" class="input" placeholder="공급자 (선택)" aria-label="공급자" style="width:120px" />
        <input v-model="pf.currency" class="input" style="width:64px" aria-label="통화" />
        <input v-model="pf.inputPerMtok" class="input num" placeholder="입력/100만" required aria-label="입력 토큰 100만 개당 단가" style="width:80px" />
        <input v-model="pf.outputPerMtok" class="input num" placeholder="출력/100만" required aria-label="출력 토큰 100만 개당 단가" style="width:80px" />
        <input v-model="pf.cacheReadPerMtok" class="input num" placeholder="캐시 읽기" aria-label="캐시 읽기 단가" style="width:72px" />
        <input v-model="pf.cacheWritePerMtok" class="input num" placeholder="캐시 쓰기" aria-label="캐시 쓰기 단가" style="width:72px" />
        <input v-model="pf.version" class="input" placeholder="가격표 버전" required aria-label="버전" style="width:130px" />
        <input v-model="pf.effectiveFrom" class="input" placeholder="적용 일시 (ISO)" aria-label="적용 시작일" style="width:170px" />
        <input v-model="pf.source" class="input grow" placeholder="출처 (URL / 계약)" aria-label="출처" />
        <button class="btn primary">단가 추가</button>
      </form>
      <p class="dim" style="font-size:12px">사용 시점의 단가를 적용합니다. 단가 미등록분은 별도 표시하며 확정 청구액은 운영 모니터링 → 토큰 및 비용에 입력합니다.</p>
      <div class="tbl-wrap" tabindex="0" role="region" aria-label="가격표"><Empty v-if="!rows" loading />
        <table v-else-if="rows.length" class="tbl"><thead><tr><th>모델</th><th>공급자</th><th>통화</th><th>입력/100만</th><th>출력/100만</th><th>캐시 읽기/쓰기</th><th>버전</th><th>적용 시작일</th><th>출처</th></tr></thead>
          <tbody><tr v-for="p in rows" :key="p.id" style="cursor:default"><td class="mono">{{ p.model }}</td><td>{{ p.providerId ?? 'any' }}</td><td>{{ p.currency }}</td><td class="num">{{ p.inputPerMtok }}</td><td class="num">{{ p.outputPerMtok }}</td>
            <td class="num">{{ p.cacheReadPerMtok ?? '—' }}/{{ p.cacheWritePerMtok ?? '—' }}</td><td>{{ p.version }}</td><td class="dim">{{ p.effectiveFrom }}</td><td class="dim ellipsis">{{ p.source }}</td></tr></tbody></table>
        <Empty v-else text="등록된 단가가 없어 비용을 계산할 수 없습니다." /></div>
    </template>

    <template v-else-if="tab === 'skills'">
      <form v-if="ui.me?.role !== 'VIEWER'" class="row wrap" style="margin-bottom:10px" @submit.prevent="addSkill">
        <span class="dim" style="font-size:12px">목록 수집 명령 <span class="mono">acc scan-extensions</span> (해시가 바뀌면 재검토가 필요합니다). 수동 등록</span>
        <input v-model="skf.name" class="input" placeholder="스킬 이름" required aria-label="스킬 이름" /><input v-model="skf.description" class="input grow" placeholder="설명" aria-label="설명" />
        <input v-model="skf.location" class="input mono" placeholder="SKILL.md 경로" aria-label="위치" /><input v-model="skf.providerScope" class="input" style="width:110px" aria-label="공급자 범위" /><button class="btn">등록</button>
      </form>
      <div class="tbl-wrap" tabindex="0" role="region" aria-label="표"><Empty v-if="!rows" loading />
        <table v-else-if="rows.length" class="tbl"><thead><tr><th>유형</th><th>이름</th><th>신뢰 상태</th><th>버전 · 해시</th><th style="width:28%">설명</th><th>권한</th><th>마지막 확인</th><th>사용</th><th></th></tr></thead>
          <tbody><tr v-for="s in rows" :key="s.id" style="cursor:default"><td><span class="tag">{{ codeLabel(s.kind) }}</span></td><td class="mono" :title="s.location">{{ s.name }}</td>
            <td><span class="tag" :class="s.trustStatus === 'APPROVED' ? '' : s.trustStatus === 'BLOCKED' ? 'bad' : 'warn'">{{ s.trustStatus }}</span></td>
            <td class="mono dim" style="font-size:11px">{{ s.version ?? '—' }} · {{ s.contentHash?.slice(0, 10) ?? '—' }}</td><td class="ellipsis">{{ s.description }}</td>
            <td class="mono dim ellipsis" style="font-size:11px">{{ (s.permissions ?? []).join(', ') || '—' }}</td><td class="dim">{{ ago(s.lastSeenAt) }}</td><td class="num">{{ s.executions }}</td>
            <td><template v-if="ui.me?.role === 'OPERATOR'"><button v-if="s.trustStatus !== 'APPROVED'" class="btn sm" @click="trust(s, 'APPROVED')">승인</button>
              <button v-if="s.trustStatus !== 'BLOCKED'" class="btn sm danger" @click="trust(s, 'BLOCKED')">차단</button></template></td></tr></tbody></table>
        <Empty v-else text="등록된 스킬이 없습니다. 훅으로 관측된 실행은 기록됩니다." /></div>
      <section class="section"><h2>스킬 실행 이력</h2>
        <div class="tbl-wrap" tabindex="0" role="region" aria-label="스킬 실행"><table v-if="skillExec.length" class="tbl"><thead><tr><th>스킬</th><th>단계</th><th>작업</th><th>상태</th><th>출처</th><th>사유 / 결과</th><th>일시</th></tr></thead>
          <tbody><tr v-for="e in skillExec" :key="e.id"><td class="mono">{{ e.skillName }}</td><td>{{ e.phase ?? '—' }}</td><td class="mono">{{ e.taskKey ?? '—' }}</td><td><span class="tag">{{ codeLabel(e.status) }}</span></td>
            <td><Status kind="provenance" :value="e.provenance" /></td><td class="ellipsis dim">{{ e.reason }} {{ e.result }}</td><td class="dim">{{ ago(e.createdAt) }}</td></tr></tbody></table>
          <Empty v-else text="스킬 실행 기록이 없습니다." /></div></section>
    </template>

    <div v-else-if="tab === 'settings'" class="card card-pad">
      <table class="tbl"><thead><tr><th>키</th><th>값</th><th></th></tr></thead>
        <tbody><tr v-for="(v, k) in settings" :key="k"><td class="mono">{{ k }}</td><td><input class="input mono" :value="v" :aria-label="String(k)" @change="saveSetting(String(k), ($event.target as HTMLInputElement).value)" :disabled="ui.me?.role !== 'OPERATOR'" /></td><td class="dim">변경 시 저장</td></tr></tbody></table>
      <form v-if="ui.me?.role === 'OPERATOR'" class="row" style="margin-top:10px" @submit.prevent="saveSetting(sf.key, sf.value); sf = { key: '', value: '' }">
        <input v-model="sf.key" class="input mono" placeholder="price.claude-x.input" aria-label="새 설정 키" /><input v-model="sf.value" class="input mono" placeholder="토큰 100만 개당 미국 달러" aria-label="새 설정값" /><button class="btn">추가</button></form>
      <p class="dim" style="font-size:12px">상태 신호가 지연되면 연결 상태를 갱신합니다. 실행 권한이 만료되면 다른 담당자가 작업을 맡을 수 있습니다.</p>
    </div>

    <template v-else-if="tab === 'tokens' && ui.me?.role === 'OPERATOR'">
      <div v-if="issued" class="banner warn" role="alert">새 토큰은 지금 한 번만 표시됩니다. 복사해 보관하세요. <span class="mono" style="user-select:all">{{ issued.token }}</span><button class="btn sm" @click="issued = null">완료</button></div>
      <form class="row wrap" style="margin-bottom:10px" @submit.prevent="issue">
        <input v-model="tf.name" class="input" placeholder="사용 주체 이름 (예: laptop-collector)" required aria-label="사용 주체 이름" />
        <select v-model="tf.kind" class="input" aria-label="유형"><option value="AGENT">에이전트</option><option value="COLLECTOR">수집기</option><option value="HUMAN">사람</option></select>
        <select v-model="tf.role" class="input" aria-label="역할"><option value="AGENT">에이전트</option><option value="VIEWER">조회자</option><option value="OPERATOR" v-if="tf.kind === 'HUMAN'">운영자</option></select>
        <input v-model="tf.projectId" class="input" placeholder="프로젝트 범위 (선택)" aria-label="프로젝트 범위" /><input v-model="tf.label" class="input" placeholder="설명" aria-label="설명" /><button class="btn primary">토큰 발급</button>
      </form>
      <div class="tbl-wrap" tabindex="0" role="region" aria-label="표"><Empty v-if="!rows" loading />
        <table v-else class="tbl"><thead><tr><th>접두어</th><th>사용 주체</th><th>유형</th><th>역할</th><th>적용 범위</th><th>설명</th><th>등록 일시</th><th>최근 사용</th><th></th></tr></thead>
          <tbody><tr v-for="t in rows" :key="t.id"><td class="mono">{{ t.tokenPrefix }}…</td><td>{{ t.name }}</td><td>{{ codeLabel(t.kind) }}</td><td>{{ codeLabel(t.role) }}</td><td class="mono dim">{{ t.projectScope ?? 'all' }}</td><td>{{ t.label }}</td>
            <td class="dim">{{ ago(t.createdAt) }}</td><td class="dim">{{ ago(t.lastUsedAt) }}</td><td><span v-if="t.revokedAt" class="tag bad">폐기됨</span><button v-else class="btn sm danger" @click="revoke(t)">폐기</button></td></tr></tbody></table></div>
    </template>

    <div v-else-if="tab === 'audit' && ui.me?.role === 'OPERATOR'" class="tbl-wrap"><Empty v-if="!rows" loading />
      <table v-else-if="rows.length" class="tbl"><thead><tr><th>일시</th><th>수행자</th><th>역할</th><th>동작</th><th>작업</th><th>대상</th><th>상세 내용</th></tr></thead>
        <tbody><tr v-for="a in rows" :key="a.id" style="cursor:default"><td class="dim">{{ ago(a.createdAt) }}</td><td>{{ a.principalName ?? a.principalId }}</td><td><span class="tag">{{ a.role ?? '—' }}</span></td>
          <td>{{ a.action }}</td><td class="mono">{{ a.taskKey ?? '—' }}</td><td class="mono dim">{{ a.targetType }} {{ a.targetId }}</td><td class="mono dim ellipsis">{{ JSON.stringify(a.detail) }}</td></tr></tbody></table>
      <Empty v-else text="감사 기록이 없습니다." /></div>
  </div>
</template>
