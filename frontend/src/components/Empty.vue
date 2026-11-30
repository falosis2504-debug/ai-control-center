<script setup lang="ts">
defineProps<{ text?: string; loading?: boolean; rows?: number }>()
</script>
<template>
  <div v-if="loading" style="padding:10px" aria-busy="true" aria-label="Loading">
    <div v-for="i in (rows ?? 4)" :key="i" class="sk" :style="{ width: (60 + (i * 13) % 35) + '%', margin: '9px 0' }" />
  </div>
  <div v-else class="empty"><slot>{{ text ?? 'Nothing here.' }}</slot></div>
</template>
