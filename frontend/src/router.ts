import { createRouter, createWebHistory } from 'vue-router'
import { auth } from './api'

export const router = createRouter({
  history: createWebHistory(),
  routes: [
    { path: '/', redirect: '/overview' },
    { path: '/login', component: () => import('./views/Login.vue'), meta: { bare: true } },
    { path: '/overview', component: () => import('./views/Overview.vue'), meta: { title: '종합 현황' } },
    { path: '/projects', component: () => import('./views/Projects.vue'), meta: { title: 'Projects' } },
    { path: '/projects/:id', component: () => import('./views/ProjectDetail.vue'), meta: { title: 'Project' } },
    { path: '/tasks', component: () => import('./views/Tasks.vue'), meta: { title: 'Tasks' } },
    { path: '/agents', component: () => import('./views/Agents.vue'), meta: { title: 'Agents & Sessions' } },
    { path: '/workspace', component: () => import('./views/Workspace.vue'), meta: { title: 'Shared Workspace' } },
    { path: '/actions', component: () => import('./views/MyActions.vue'), meta: { title: 'My Actions' } },
    { path: '/observability', component: () => import('./views/Observability.vue'), meta: { title: 'Observability' } },
    { path: '/settings', component: () => import('./views/Settings.vue'), meta: { title: 'Settings' } },
    { path: '/:p(.*)*', redirect: '/overview' },
  ],
})

router.beforeEach(to => {
  if (!to.meta.bare && !auth.token) return '/login'
  document.title = (to.meta.title ? to.meta.title + ' · ' : '') + 'AI Control Center'
})
