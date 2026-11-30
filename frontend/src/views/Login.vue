<script setup lang="ts">
import { ref } from 'vue'
import { api, auth } from '../api'
const token = ref(''); const err = ref(''); const busy = ref(false)
async function submit() {
  busy.value = true; err.value = ''
  auth.set(token.value.trim())
  try { await api.get('/me'); location.href = '/overview' } catch (e: any) { auth.set(null); err.value = e.status === 401 ? 'Invalid token' : e.message } finally { busy.value = false }
}
</script>
<template>
  <main class="login">
    <form class="card card-pad" @submit.prevent="submit" aria-labelledby="lt">
      <h1 id="lt"><span style="color:var(--accent)">◈</span> AI Control Center</h1>
      <label for="tok" class="muted">Operator token</label>
      <input id="tok" v-model="token" class="input" type="password" autocomplete="current-password" placeholder="acc_…" required />
      <div v-if="err" class="banner bad" role="alert">{{ err }}</div>
      <button class="btn primary" :disabled="busy || !token">Sign in</button>
      <p class="dim" style="font-size:12px">First start: the bootstrap token is in <span class="mono">$ACC_DATA_DIR/bootstrap-token</span>. Issue personal tokens under Settings → Tokens.</p>
    </form>
  </main>
</template>
<style>
.login { min-height: 100%; display: grid; place-items: center; padding: 20px; }
.login form { width: min(380px, 100%); display: flex; flex-direction: column; gap: 10px; }
.login h1 { font-size: 18px; margin: 0 0 6px; }
</style>
