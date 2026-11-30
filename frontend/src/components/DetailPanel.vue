<script setup lang="ts">
import { codeLabel } from '../meta'
import { computed } from 'vue'
import { ui, closePanel } from '../ui'
import TaskDetail from './TaskDetail.vue'
import SessionDetail from './SessionDetail.vue'
import MiscDetail from './MiscDetail.vue'
const comp = computed(() => ui.panel?.type === 'task' ? TaskDetail : ui.panel?.type === 'session' ? SessionDetail : MiscDetail)
</script>
<template>
  <aside aria-label="상세 정보" class="dp">
    <div class="dp-h">
      <span class="tag">{{ codeLabel(ui.panel?.type) }}</span>
      <span class="grow" />
      <button class="btn ghost sm" aria-label="상세 패널 접기 (])" @click="ui.panelCollapsed = true">⇥</button>
      <button class="btn ghost sm" aria-label="상세 패널 닫기 (Esc)" @click="closePanel()">✕</button>
    </div>
    <div class="dp-b"><component :is="comp" v-if="ui.panel" :id="ui.panel.id" :key="ui.panel.type + ui.panel.id" /></div>
  </aside>
</template>
<style>
.dp { display: flex; flex-direction: column; height: 100%; }
.dp-h { display: flex; align-items: center; gap: 6px; padding: 6px 10px; border-bottom: 1px solid var(--line); }
.dp-b { overflow: auto; padding: 12px 14px 30px; flex: 1; }
.dp-b h3 { font-size: 15px; margin: 4px 0 8px; line-height: 1.35; }
.dp-b h4 { font-size: 11.5px; text-transform: uppercase; letter-spacing: .06em; color: var(--fg-3); margin: 16px 0 6px; }
.dp-list { list-style: none; padding: 0; margin: 0; }
.dp-list li { padding: 5px 0; border-bottom: 1px dashed var(--line); display: flex; gap: 8px; align-items: center; }
.dp-list li:last-child { border-bottom: 0; }
</style>
