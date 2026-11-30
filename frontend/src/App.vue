<script setup lang="ts">
import { computed, onMounted, onBeforeUnmount, ref, watch } from 'vue'
import { useRoute, useRouter } from 'vue-router'
import { api, auth } from './api'
import { connect, live, onLive } from './live'
import { ui, closePanel } from './ui'
import { ago } from './meta'
import DetailPanel from './components/DetailPanel.vue'
import SearchPalette from './components/SearchPalette.vue'

const route = useRoute()
const router = useRouter()
const bare = computed(() => !!route.meta.bare)
const badges = ref<Record<string, number>>({})

const nav = [
  { group: 'Monitor', items: [
    { to: '/overview', label: '종합 현황', en: 'Overview', icon: '◫', key: 'g o' },
    { to: '/actions', label: 'My Actions', en: '사용자 개입', icon: '⚑', key: 'g m', badge: 'actions' },
  ] },
  { group: 'Work', items: [
    { to: '/projects', label: 'Projects', en: '프로젝트', icon: '▤', key: 'g p' },
    { to: '/tasks', label: 'Tasks', en: '작업', icon: '☰', key: 'g t' },
    { to: '/agents', label: 'Agents · Sessions', en: 'AI 세션', icon: '⚙', key: 'g a', badge: 'degraded' },
    { to: '/workspace', label: 'Shared Workspace', en: '공유보드', icon: '⧉', key: 'g w' },
  ] },
  { group: 'Operate', items: [
    { to: '/observability', label: 'Observability', en: '관측', icon: '∿', key: 'g e', badge: 'conflicts' },
    { to: '/settings', label: 'Settings', en: '설정', icon: '⚙︎', key: 'g s' },
  ] },
]

async function loadBadges() {
  if (!auth.token) return
  try {
    const o = await api.get('/overview')
    const c = o.counts
    badges.value = { actions: c.approvalsPending + c.humanTasksOpen + c.tasksOrphaned, degraded: c.sessionsDegraded, conflicts: c.conflictsOpen }
  } catch { /* shell must not break on a failed count */ }
}

const liveLabel = computed(() => ({ live: 'Live', connecting: 'Connecting', reconnecting: 'Reconnecting', offline: 'Offline' })[live.state])
const tick = ref(0)
let ti: number | undefined

let gPressed = 0
function onKey(e: KeyboardEvent) {
  const t = e.target as HTMLElement
  const typing = t && (t.tagName === 'INPUT' || t.tagName === 'TEXTAREA' || t.tagName === 'SELECT' || t.isContentEditable)
  if ((e.key === 'k' && (e.ctrlKey || e.metaKey)) || (e.key === '/' && !typing)) { e.preventDefault(); ui.search = true; return }
  if (typing) return
  if (e.key === 'Escape') { if (ui.search) ui.search = false; else if (ui.panel) closePanel(); ui.mobileNav = false; return }
  if (e.key === '[') { ui.snbCollapsed = !ui.snbCollapsed; return }
  if (e.key === ']') { if (ui.panel) ui.panelCollapsed = !ui.panelCollapsed; return }
  if (e.key === 'g') { gPressed = Date.now(); return }
  if (Date.now() - gPressed < 900) {
    const item = nav.flatMap(g => g.items).find(i => i.key === 'g ' + e.key)
    if (item) { router.push(item.to); gPressed = 0 }
  }
}

function logout() { auth.set(null); location.href = '/login' }

onMounted(async () => {
  window.addEventListener('keydown', onKey)
  ti = window.setInterval(() => tick.value++, 5000)
  if (auth.token) {
    connect()
    loadBadges()
    try { ui.me = await api.get('/me') } catch { /* handled by api */ }
  }
})
onBeforeUnmount(() => { window.removeEventListener('keydown', onKey); clearInterval(ti) })
onLive(loadBadges)
watch(() => route.fullPath, () => { ui.mobileNav = false })
</script>

<template>
  <router-view v-if="bare" />
  <div v-else class="shell" :class="{ collapsed: ui.snbCollapsed, 'has-panel': ui.panel && !ui.panelCollapsed, 'nav-open': ui.mobileNav }">
    <a href="#main" class="sr-only skip">Skip to content</a>
    <header class="top">
      <button class="btn ghost only-mobile" aria-label="Open navigation" @click="ui.mobileNav = !ui.mobileNav">☰</button>
      <router-link to="/overview" class="brand" aria-label="AI Control Center home"><span class="logo" aria-hidden="true">◈</span><span class="brand-t">AI Control Center</span></router-link>
      <button class="search-btn" @click="ui.search = true" aria-keyshortcuts="Control+K /">
        <span aria-hidden="true">⌕</span><span class="grow ellipsis">Search projects, tasks, sessions…</span><kbd>Ctrl K</kbd>
      </button>
      <div class="grow" />
      <span class="live" :class="live.state" role="status" :title="live.state === 'live' ? 'Receiving real-time updates' : 'Not receiving updates: data on screen may be stale'">
        <span class="dot" aria-hidden="true" /><span class="lt">{{ liveLabel }}</span><span class="sr-only">{{ liveLabel }}</span>
        <span v-if="live.state !== 'live' && live.disconnectedAt" class="dim" :key="tick">· stale since {{ ago(live.disconnectedAt) }}</span>
      </span>
      <button class="btn ghost" :aria-label="'Switch to ' + (ui.theme === 'dark' ? 'light' : 'dark') + ' theme'" @click="ui.theme = ui.theme === 'dark' ? 'light' : 'dark'">{{ ui.theme === 'dark' ? '☀' : '☾' }}</button>
      <button v-if="ui.panel" class="btn ghost hide-mobile" :aria-pressed="!ui.panelCollapsed" aria-label="Toggle detail panel (])" @click="ui.panelCollapsed = !ui.panelCollapsed">◨</button>
      <span v-if="ui.me" class="me hide-mobile" :title="ui.me.role">{{ ui.me.name }}</span>
      <button class="btn ghost sm hide-mobile" @click="logout">Sign out</button>
    </header>

    <nav class="snb" aria-label="Main">
      <div v-for="g in nav" :key="g.group" class="snb-g">
        <div class="snb-gt">{{ g.group }}</div>
        <router-link v-for="i in g.items" :key="i.to" :to="i.to" class="snb-i" :title="ui.snbCollapsed ? i.label : i.key">
          <span class="ic" aria-hidden="true">{{ i.icon }}</span>
          <span class="lb">{{ i.label }}</span>
          <span v-if="i.badge && badges[i.badge]" class="cnt" :aria-label="badges[i.badge] + ' items'">{{ badges[i.badge] }}</span>
        </router-link>
      </div>
      <button class="snb-toggle only-mobile" @click="logout">⎋ Sign out<span v-if="ui.me">&nbsp;({{ ui.me.name }})</span></button>
      <button class="snb-toggle hide-mobile" :aria-label="ui.snbCollapsed ? 'Expand navigation' : 'Collapse navigation'" @click="ui.snbCollapsed = !ui.snbCollapsed">
        {{ ui.snbCollapsed ? '»' : '« Collapse' }}
      </button>
    </nav>
    <div class="scrim" @click="ui.mobileNav = false" />

    <main id="main" class="main" tabindex="-1"><router-view :key="route.path" /></main>

    <DetailPanel v-if="ui.panel" v-show="!ui.panelCollapsed" class="panel" />
    <SearchPalette v-if="ui.search" />
    <div v-if="ui.toast" class="toast" :class="ui.toast.tone" role="alert">{{ ui.toast.text }}</div>
  </div>
</template>

<style>
.shell { display: grid; grid-template-columns: var(--snb-w) minmax(0, 1fr); grid-template-rows: var(--top-h) 1fr; height: 100%; }
.shell.collapsed { grid-template-columns: var(--snb-w-collapsed) minmax(0, 1fr); }
.shell.has-panel { grid-template-columns: var(--snb-w) minmax(0, 1fr) var(--panel-w); }
.shell.collapsed.has-panel { grid-template-columns: var(--snb-w-collapsed) minmax(0, 1fr) var(--panel-w); }
.top { grid-column: 1 / -1; display: flex; align-items: center; gap: 10px; padding: 0 12px; border-bottom: 1px solid var(--line); background: var(--bg-1); min-width: 0; }
.brand { display: flex; align-items: center; gap: 8px; color: var(--fg); font-weight: 650; white-space: nowrap; }
.brand:hover { text-decoration: none; }
.logo { color: var(--accent); font-size: 18px; }
.search-btn { display: flex; align-items: center; gap: 8px; height: 30px; width: min(420px, 40vw); padding: 0 10px; border: 1px solid var(--line-2); border-radius: var(--r); background: var(--bg-2); color: var(--fg-3); cursor: pointer; margin-left: 12px; }
.search-btn kbd { font: 11px var(--mono); border: 1px solid var(--line-2); border-radius: 4px; padding: 0 4px; }
.live { display: inline-flex; align-items: center; gap: 6px; font-size: 12px; white-space: nowrap; }
.live .dot { width: 8px; height: 8px; border-radius: 50%; background: var(--s-idle); }
.live.live .dot { background: var(--s-ok); box-shadow: 0 0 0 3px color-mix(in srgb, var(--s-ok) 25%, transparent); }
.live.reconnecting .dot, .live.connecting .dot { background: var(--s-wait); }
.live.offline { color: var(--s-bad); } .live.offline .dot { background: var(--s-bad); }
.me { font-size: 12px; color: var(--fg-2); }
.snb { grid-row: 2; background: var(--bg-1); border-right: 1px solid var(--line); overflow-y: auto; display: flex; flex-direction: column; padding: 8px 6px; }
.snb-g { margin-bottom: 10px; }
.snb-gt { font-size: 10.5px; text-transform: uppercase; letter-spacing: .08em; color: var(--fg-3); padding: 6px 8px 4px; }
.snb-i { display: flex; align-items: center; gap: 9px; height: 32px; padding: 0 8px; border-radius: var(--r); color: var(--fg-2); white-space: nowrap; }
.snb-i:hover { background: var(--bg-2); text-decoration: none; color: var(--fg); }
.snb-i.router-link-active { background: var(--accent-bg); color: var(--fg); font-weight: 600; }
.snb-i .ic { width: 18px; text-align: center; flex: none; }
.snb-i .lb { flex: 1; overflow: hidden; text-overflow: ellipsis; }
.snb-i .cnt { font-size: 11px; font-weight: 700; min-width: 18px; height: 18px; border-radius: 9px; background: var(--s-wait); color: var(--bg); display: inline-flex; align-items: center; justify-content: center; padding: 0 5px; }
.snb-toggle { margin-top: auto; background: none; border: 0; color: var(--fg-3); cursor: pointer; padding: 8px; text-align: left; }
.collapsed .snb-gt, .collapsed .snb-i .lb { display: none; }
.collapsed .snb-i { justify-content: center; position: relative; }
.collapsed .snb-i .cnt { position: absolute; top: 2px; right: 2px; min-width: 14px; height: 14px; font-size: 9px; }
.main { grid-row: 2; overflow: auto; min-width: 0; outline: none; }
.panel { grid-row: 2; border-left: 1px solid var(--line); background: var(--bg-1); overflow: hidden; min-width: 0; }
.scrim { display: none; }
.only-mobile { display: none !important; }
.toast { position: fixed; bottom: 18px; left: 50%; transform: translateX(-50%); padding: 8px 14px; border-radius: var(--r); background: var(--bg-3); border: 1px solid var(--line-2); box-shadow: var(--shadow); z-index: 60; }
.toast.bad { color: var(--s-bad); }
@media (max-width: 1100px) {
  .shell.has-panel, .shell.collapsed.has-panel { grid-template-columns: var(--snb-w-collapsed) minmax(0, 1fr); }
  .shell.has-panel .snb-gt, .shell.has-panel .snb-i .lb { display: none; }
  .panel { position: fixed; top: var(--top-h); right: 0; bottom: 0; width: min(var(--panel-w), 100vw); z-index: 40; box-shadow: var(--shadow); }
}
@media (max-width: 760px) {
  .shell, .shell.collapsed, .shell.has-panel, .shell.collapsed.has-panel { grid-template-columns: minmax(0, 1fr); }
  .live .lt, .live .dim { display: none; }
  .top { gap: 6px; padding: 0 8px; }
  .snb { position: fixed; top: var(--top-h); bottom: 0; left: 0; width: 260px; z-index: 50; transform: translateX(-100%); transition: transform .18s; }
  .nav-open .snb { transform: none; }
  .nav-open .scrim { display: block; position: fixed; inset: var(--top-h) 0 0 0; background: rgba(0,0,0,.4); z-index: 45; }
  .shell .snb-gt, .shell .snb-i .lb { display: initial; }
  .only-mobile { display: inline-flex !important; }
  .hide-mobile, .brand-t { display: none !important; }
  .search-btn { width: auto; flex: 1; margin-left: 0; } .search-btn kbd { display: none; }
  .panel { width: 100vw; }
  .page { padding: 12px 10px 40px; }
}
</style>
