import { createRouter, createWebHistory } from 'vue-router'
import { auth } from './api'

export const router = createRouter({
  history: createWebHistory(),
  routes: [
    { path: '/', redirect: '/overview' },
    { path: '/login', component: () => import('./views/Login.vue'), meta: { bare: true } },
    { path: '/overview', component: () => import('./views/Overview.vue'), meta: { title: '종합 현황' } },
    { path: '/projects', component: () => import('./views/Projects.vue'), meta: { title: '프로젝트' } },
    { path: '/projects/:id', component: () => import('./views/ProjectDetail.vue'), meta: { title: '프로젝트' } },
    { path: '/tasks', component: () => import('./views/Tasks.vue'), meta: { title: '작업' } },
    { path: '/agents', component: () => import('./views/Agents.vue'), meta: { title: 'AI 세션' } },
    { path: '/workspace', component: () => import('./views/Workspace.vue'), meta: { title: '공유 작업공간' } },
    { path: '/actions', component: () => import('./views/MyActions.vue'), meta: { title: '내 처리함' } },
    { path: '/observability', component: () => import('./views/Observability.vue'), meta: { title: '운영 모니터링' } },
    { path: '/settings', component: () => import('./views/Settings.vue'), meta: { title: '설정' } },
    { path: '/:p(.*)*', redirect: '/overview' },
  ],
})

router.beforeEach(to => {
  if (!to.meta.bare && !auth.token) return '/login'
  document.title = (to.meta.title ? to.meta.title + ' · ' : '') + 'AI 제어 센터'
})
