<script setup lang="ts">
// Assignee chip: makes human vs AI ownership explicit (scenario 14).
defineProps<{ type?: string | null; name?: string | null; provider?: string | null }>()
</script>
<template>
  <span v-if="!type || type === 'NONE'" class="dim">unassigned</span>
  <span v-else class="row" style="gap:5px;display:inline-flex">
    <span class="tag" :title="type === 'HUMAN' ? 'Human' : 'AI agent'">{{ type === 'HUMAN' ? '👤 Human' : '⚙ AI' }}</span>
    <span class="ellipsis">{{ name ?? '?' }}</span><span v-if="provider" class="dim">· {{ provider }}</span>
  </span>
</template>
