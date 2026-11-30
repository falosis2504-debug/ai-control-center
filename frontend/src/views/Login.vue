<script setup lang="ts">
import { ref } from 'vue'
import { api, auth } from '../api'
const token = ref(''); const err = ref(''); const busy = ref(false)
async function submit() {
  busy.value = true; err.value = ''
  auth.set(token.value.trim())
  try { await api.get('/me'); location.href = '/overview' } catch (e: any) { auth.set(null); err.value = e.status === 401 ? '유효하지 않은 토큰입니다.' : e.message } finally { busy.value = false }
}
</script>
<template>
  <main class="login">
    <form class="card card-pad" @submit.prevent="submit" aria-labelledby="lt">
      <h1 id="lt"><span style="color:var(--accent)">◈</span> AI 제어 센터</h1>
      <label for="tok" class="muted">운영자 토큰</label>
      <input id="tok" v-model="token" class="input" type="password" autocomplete="current-password" placeholder="acc_…" required />
      <div v-if="err" class="banner bad" role="alert">{{ err }}</div>
      <button class="btn primary" :disabled="busy || !token">로그인</button>
      <p class="dim" style="font-size:12px">최초 로그인 토큰 위치 <span class="mono">$ACC_DATA_DIR/bootstrap-token</span>. 개인 토큰은 설정 → 보안·토큰에서 발급합니다.</p>
    </form>
  </main>
</template>
<style>
.login { min-height: 100%; display: grid; place-items: center; padding: 20px; }
.login form { width: min(380px, 100%); display: flex; flex-direction: column; gap: 10px; }
.login h1 { font-size: 18px; margin: 0 0 6px; }
</style>
