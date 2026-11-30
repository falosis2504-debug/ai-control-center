<script setup lang="ts">
// Progress always states its source: checklist (evidence) vs self-reported vs none.
defineProps<{ p?: { percent: number | null; source: string; done: number; total: number } }>()
</script>
<template>
  <span v-if="!p || p.percent === null" class="dim" title="No checklist and no report: progress unknown">—</span>
  <span v-else class="prog" :class="{ self: p.source === 'SELF_REPORTED' }"
        :title="p.source === 'CHECKLIST' ? `${p.done}/${p.total} checklist items done` : p.source === 'SELF_REPORTED' ? 'Self-reported by the agent (not verified)' : 'Completed'">
    <span class="bar"><i :style="{ width: p.percent + '%' }" /></span>
    <span class="num" style="min-width:52px">{{ p.percent }}%<template v-if="p.source === 'CHECKLIST'">&nbsp;<span class="dim">{{ p.done }}/{{ p.total }}</span></template><template v-else-if="p.source === 'SELF_REPORTED'">&nbsp;<span class="dim">self</span></template></span>
  </span>
</template>
