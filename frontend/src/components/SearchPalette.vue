<script setup lang="ts">
import { nextTick, onMounted, ref, watch } from 'vue'
import { useRouter } from 'vue-router'
import { api, qs } from '../api'
import { ui, openPanel } from '../ui'

const q = ref(''); const results = ref<any[]>([]); const idx = ref(0); const input = ref<HTMLInputElement>()
const router = useRouter()
let t: number | undefined
watch(q, v => { clearTimeout(t); t = window.setTimeout(async () => { results.value = v.trim() ? await api.get('/search' + qs({ q: v })) : []; idx.value = 0 }, 160) })
onMounted(() => nextTick(() => input.value?.focus()))

function go(r: any) {
  ui.search = false
  if (r.type === 'project') router.push('/projects/' + r.label)
  else if (r.type === 'task') openPanel({ type: 'task', id: r.id })
  else if (r.type === 'session') openPanel({ type: 'session', id: r.id })
  else if (r.type === 'context') openPanel({ type: 'context', id: r.id })
  else if (r.type === 'agent') router.push('/agents')
  else if (r.type === 'decision') router.push('/workspace?tab=decisions')
}
function key(e: KeyboardEvent) {
  if (e.key === 'ArrowDown') { idx.value = Math.min(idx.value + 1, results.value.length - 1); e.preventDefault() }
  if (e.key === 'ArrowUp') { idx.value = Math.max(idx.value - 1, 0); e.preventDefault() }
  if (e.key === 'Enter' && results.value[idx.value]) go(results.value[idx.value])
  if (e.key === 'Escape') ui.search = false
}
</script>
<template>
  <div class="pal-scrim" @click.self="ui.search = false">
    <div class="pal" role="dialog" aria-modal="true" aria-label="Search">
      <input ref="input" v-model="q" class="pal-in" placeholder="Search projects, tasks (ACC-12), sessions, context, decisions…" @keydown="key"
             role="combobox" aria-expanded="true" aria-controls="pal-list" :aria-activedescendant="results.length ? 'pal-' + idx : undefined" />
      <ul id="pal-list" class="pal-list" role="listbox">
        <li v-for="(r, i) in results" :id="'pal-' + i" :key="r.type + r.id" role="option" :aria-selected="i === idx" @mouseenter="idx = i" @click="go(r)">
          <span class="tag">{{ r.type }}</span><span class="mono dim">{{ r.label }}</span><span class="grow ellipsis">{{ r.title }}</span>
          <span v-if="r.status" class="dim">{{ r.status }}</span>
        </li>
        <li v-if="q && !results.length" class="dim" style="cursor:default">No matches</li>
      </ul>
      <div class="pal-foot dim">↑↓ navigate · Enter open · Esc close · <kbd>g</kbd> then <kbd>o/p/t/a/w/m/e/s</kbd> jumps · <kbd>[</kbd> <kbd>]</kbd> toggle panels</div>
    </div>
  </div>
</template>
<style>
.pal-scrim { position: fixed; inset: 0; background: rgba(0,0,0,.45); z-index: 70; display: flex; justify-content: center; align-items: flex-start; padding-top: 12vh; }
.pal { width: min(640px, 94vw); background: var(--bg-1); border: 1px solid var(--line-2); border-radius: 10px; box-shadow: var(--shadow); overflow: hidden; }
.pal-in { width: 100%; border: 0; border-bottom: 1px solid var(--line); background: transparent; padding: 14px 16px; font-size: 15px; outline: none; }
.pal-list { list-style: none; margin: 0; padding: 6px; max-height: 50vh; overflow: auto; }
.pal-list li { display: flex; gap: 8px; align-items: center; padding: 7px 10px; border-radius: 6px; cursor: pointer; }
.pal-list li[aria-selected="true"] { background: var(--accent-bg); }
.pal-foot { font-size: 11.5px; padding: 8px 14px; border-top: 1px solid var(--line); }
.pal-foot kbd { font: 11px var(--mono); border: 1px solid var(--line-2); border-radius: 3px; padding: 0 3px; }
</style>
