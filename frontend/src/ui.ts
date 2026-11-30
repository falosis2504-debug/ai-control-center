import { reactive, watch } from 'vue'

export type PanelRef = { type: 'task' | 'session' | 'approval' | 'context' | 'handoff' | 'event' | 'agent'; id: string; data?: any }

const saved = (k: string, d: string) => localStorage.getItem('acc.ui.' + k) ?? d

export const ui = reactive({
  theme: saved('theme', matchMedia('(prefers-color-scheme: light)').matches ? 'light' : 'dark') as 'dark' | 'light',
  snbCollapsed: saved('snb', 'false') === 'true',
  mobileNav: false,
  panel: null as PanelRef | null,
  panelCollapsed: false,
  search: false,
  me: null as null | { id: string; name: string; role: string; kind: string },
  toast: null as null | { text: string; tone: 'ok' | 'bad' },
})

watch(() => ui.theme, t => { document.documentElement.dataset.theme = t; localStorage.setItem('acc.ui.theme', t) }, { immediate: true })
watch(() => ui.snbCollapsed, v => localStorage.setItem('acc.ui.snb', String(v)))

export function openPanel(p: PanelRef) { ui.panel = p; ui.panelCollapsed = false }
export function closePanel() { ui.panel = null }

let tt: number | undefined
export function toast(text: string, tone: 'ok' | 'bad' = 'ok') {
  ui.toast = { text, tone }
  clearTimeout(tt); tt = window.setTimeout(() => (ui.toast = null), 4000)
}
