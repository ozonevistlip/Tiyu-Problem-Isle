import { createRouter, createWebHistory, type RouteRecordRaw } from 'vue-router'
import { useUserStore } from '@/stores/user'

const routes: RouteRecordRaw[] = [
  { path: '/', redirect: '/login' },
  ...(import.meta.env.DEV
    ? [{ path: '/pet-preview', component: () => import('@/views/common/PetPreviewView.vue'), meta: { public: true } }]
    : []),
  {
    path: '/',
    component: () => import('@/layouts/AuthLayout.vue'),
    children: [
      { path: 'login', component: () => import('@/views/auth/LoginView.vue'), meta: { public: true } },
      { path: 'register', component: () => import('@/views/auth/RegisterView.vue'), meta: { public: true } }
    ]
  },
  {
    path: '/super-admin',
    component: () => import('@/layouts/SuperAdminLayout.vue'),
    meta: { role: 'SUPER_ADMIN' },
    children: [
      { path: '', component: () => import('@/views/super-admin/AdminDashboardView.vue') },
      { path: 'classes', component: () => import('@/views/teacher/ClassListView.vue'), props: { readOnly: true } },
      { path: 'classes/:classId', component: () => import('@/views/teacher/ClassDetailView.vue'), props: { readOnly: true } },
      { path: 'users', component: () => import('@/views/super-admin/UserManagementView.vue') },
      { path: 'acgo-sync', component: () => import('@/views/super-admin/AcgoSyncView.vue') },
      { path: 'acgo', component: () => import('@/views/common/AcgoTeams.vue'), props: { admin: true } },
      { path: 'learning', component: () => import('@/views/super-admin/LearningManagementView.vue') },
      { path: 'exam-videos', component: () => import('@/views/common/ExamVideosView.vue') },
      { path: 'pets', component: () => import('@/views/super-admin/PetManagementView.vue') },
      { path: 'online', component: () => import('@/views/super-admin/OnlineUsersView.vue') },
      { path: 'announcements', component: () => import('@/views/super-admin/AnnouncementManagementView.vue') },
      { path: 'settings', component: () => import('@/views/super-admin/SiteSettingsView.vue') }
    ]
  },
  {
    path: '/teacher',
    component: () => import('@/layouts/TeacherLayout.vue'),
    meta: { role: 'teacher' },
    children: [
      { path: '', component: () => import('@/views/teacher/TeacherHomeView.vue') },
      { path: 'acgo', redirect: '/teacher/classes?tab=acgo' },
      { path: 'classes', component: () => import('@/views/teacher/ClassListView.vue') },
      { path: 'classes/:classId', component: () => import('@/views/teacher/ClassDetailView.vue') },
      { path: 'students', redirect: '/teacher/classes?tab=accounts' },
      { path: 'exam-videos', component: () => import('@/views/common/ExamVideosView.vue') },
      { path: 'pets', component: () => import('@/views/student/PetCatalogView.vue') },
      { path: 'problems', component: () => import('@/views/teacher/ProblemListView.vue') },
      { path: 'problems/create', component: () => import('@/views/teacher/ProblemEditView.vue') },
      { path: 'problems/:problemId/edit', component: () => import('@/views/teacher/ProblemEditView.vue') },
      { path: 'problems/:problemId/testcases', component: () => import('@/views/teacher/TestcaseEditView.vue') },
      { path: 'problems/:problemId/hints', component: () => import('@/views/teacher/ProblemHintEditView.vue') },
      { path: 'contests', component: () => import('@/views/teacher/ContestListView.vue') },
      { path: 'code-visualizer', component: () => import('@/views/common/CodeVisualizerView.vue') },
      { path: 'account', component: () => import('@/views/common/AccountManagementView.vue') },
      { path: 'contests/create', component: () => import('@/views/teacher/ContestEditView.vue') },
      { path: 'contests/:contestId/edit', component: () => import('@/views/teacher/ContestEditView.vue') },
      { path: 'contests/:contestId/problems', component: () => import('@/views/teacher/ContestProblemSelectView.vue') },
      { path: 'contests/:contestId/rank', component: () => import('@/views/teacher/ContestRankView.vue') },
      { path: 'contests/:contestId/submissions', component: () => import('@/views/teacher/ContestSubmissionView.vue') }
    ]
  },
  {
    path: '/student',
    component: () => import('@/layouts/StudentLayout.vue'),
    meta: { role: 'student' },
    children: [
      { path: '', component: () => import('@/views/student/StudentHomeView.vue') },
      { path: 'contests', component: () => import('@/views/student/StudentContestListView.vue') },
      { path: 'after-class', component: () => import('@/views/student/AfterClassView.vue') },
      { path: 'code-visualizer', component: () => import('@/views/common/CodeVisualizerView.vue') },
      { path: 'exam-videos', component: () => import('@/views/common/ExamVideosView.vue') },
      { path: 'pets', component: () => import('@/views/student/PetCatalogView.vue') },
      { path: 'account', component: () => import('@/views/common/AccountManagementView.vue') },
      { path: 'contests/:contestId', component: () => import('@/views/student/StudentContestDetailView.vue') },
      { path: 'contests/:contestId/problems/:problemId', component: () => import('@/views/student/StudentProblemView.vue') },
      { path: 'contests/:contestId/submissions', component: () => import('@/views/student/StudentSubmissionListView.vue') },
      { path: 'contests/:contestId/rank', component: () => import('@/views/student/StudentRankView.vue') }
    ]
  },
  { path: '/403', component: () => import('@/views/error/ForbiddenView.vue') },
  { path: '/:pathMatch(.*)*', component: () => import('@/views/error/NotFoundView.vue') }
]

const router = createRouter({
  history: createWebHistory(),
  routes
})

router.beforeEach(async (to) => {
  const user = useUserStore()
  if (to.meta.public) {
    if (user.isLogin && user.role) return homeForRole(user.role)
    return true
  }
  if (!user.isLogin) return `/login?redirect=${encodeURIComponent(to.fullPath)}`
  if (!user.userInfo) {
    try {
      await user.fetchMe()
    } catch {
      user.logout()
      return '/login'
    }
  }
  const requiredRole = to.meta.role
  if (requiredRole && user.role !== requiredRole) return '/403'
  return true
})

function homeForRole(role: string) {
  if (role === 'SUPER_ADMIN') return '/super-admin'
  return role === 'teacher' ? '/teacher' : '/student'
}

router.afterEach((to) => {
  const keyName = 'cppkid_visitor_key'
  let visitorKey = localStorage.getItem(keyName)
  if (!visitorKey) {
    visitorKey = typeof crypto.randomUUID === 'function'
      ? crypto.randomUUID()
      : `${Date.now()}-${Math.random().toString(36).slice(2)}`
    localStorage.setItem(keyName, visitorKey)
  }
  void fetch(`${import.meta.env.VITE_API_BASE_URL}/public/visits`, {
    method: 'POST',
    headers: { 'Content-Type': 'application/json' },
    body: JSON.stringify({ visitorKey, path: to.path }),
    keepalive: true
  }).catch(() => undefined)
})

export default router
