<script setup lang="ts">
import { computed } from 'vue'
import { TASK_STATUS, LIVENESS, SESSION_STATUS, APPROVAL_STATUS, INTEGRATION, PROVENANCE, PHASES, RUN_STATUS, CONTROL, VERIFICATION, COST_STATUS, type Meta } from '../meta'
const props = defineProps<{ value?: string | null; kind?: 'task' | 'liveness' | 'session' | 'approval' | 'integration' | 'provenance' | 'phase' | 'run' | 'control' | 'verification' | 'cost'; ko?: boolean }>()
const maps: Record<string, Record<string, Meta>> = { task: TASK_STATUS, liveness: LIVENESS, session: SESSION_STATUS, approval: APPROVAL_STATUS, integration: INTEGRATION, provenance: PROVENANCE, phase: PHASES, run: RUN_STATUS, control: CONTROL, verification: VERIFICATION, cost: COST_STATUS }
const m = computed<Meta>(() => maps[props.kind ?? 'task'][props.value ?? ''] ?? { label: props.value ?? '—', ko: props.value ?? '—', glyph: '·', tone: 'idle' })
</script>
<template>
  <span class="badge" :class="'t-' + m.tone" :title="m.hint ?? m.ko"><span class="g" aria-hidden="true">{{ m.glyph }}</span>{{ ko ? m.ko : m.label }}</span>
</template>
