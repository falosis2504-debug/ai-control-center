<script setup lang="ts">
// Progress always states its source: checklist (evidence) vs self-reported vs none.
defineProps<{ p?: { percent: number | null; source: string; done: number; total: number } }>()
</script>
<template>
  <span v-if="!p || p.percent === null" class="dim" title="체크리스트와 진행 보고가 없어 진행률을 확인할 수 없습니다.">—</span>
  <span v-else class="prog" :class="{ self: p.source === 'SELF_REPORTED' }"
        :title="p.source === 'CHECKLIST' ? `${p.done}/${p.total}개 항목 완료` : p.source === 'SELF_REPORTED' ? '에이전트가 직접 보고한 진행률' : '완료'">
    <span class="bar"><i :style="{ width: p.percent + '%' }" /></span>
    <span class="num" style="min-width:52px">{{ p.percent }}%<template v-if="p.source === 'CHECKLIST'">&nbsp;<span class="dim">{{ p.done }}/{{ p.total }}</span></template><template v-else-if="p.source === 'SELF_REPORTED'">&nbsp;<span class="dim">자기보고</span></template></span>
  </span>
</template>
