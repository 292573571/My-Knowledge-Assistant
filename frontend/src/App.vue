<script setup>
import { computed, defineAsyncComponent, nextTick, onBeforeUnmount, onMounted, ref } from 'vue'
import { changePassword, clearLegacyAccessToken, fetchAvatarUrl, fetchCurrentUser, logout } from './api/authApi'
import { AUTH_UNAUTHORIZED_EVENT } from './api/apiError'
import AuthPage from './components/AuthPage.vue'
import LearningAssistantPage from './components/LearningAssistantPage.vue'
import GlobalSearch from './components/GlobalSearch.vue'
import HomePage from './components/HomePage.vue'
import ModelConfig from './components/ModelConfig.vue'
import { fetchWorkspaces, initializePersonalWorkspace, setActiveWorkspaceId } from './api/workspaceApi'

const LearningRecords = defineAsyncComponent(() => import('./components/LearningRecords.vue'))
const KnowledgeBase = defineAsyncComponent(() => import('./components/KnowledgeBase.vue'))
const WikiPages = defineAsyncComponent(() => import('./components/WikiPages.vue'))
const UserProfile = defineAsyncComponent(() => import('./components/UserProfile.vue'))
const ConfirmDialog = defineAsyncComponent(() => import('./components/ConfirmDialog.vue'))
const WorkspaceManager = defineAsyncComponent(() => import('./components/WorkspaceManager.vue'))
const UserManagement = defineAsyncComponent(() => import('./components/UserManagement.vue'))
const SystemMaintenance = defineAsyncComponent(() => import('./components/SystemMaintenance.vue'))
const FeedbackReview = defineAsyncComponent(() => import('./components/FeedbackReview.vue'))
const SupportAgentPanel = defineAsyncComponent(() => import('./components/SupportAgentPanel.vue'))

const currentUser = ref(null)
const checkingSession = ref(true)
const restoringWorkspace = ref(false)
const appReady = ref(false)
const authOpen = ref(false)
const activeSection = ref('home')
// 知识库内部子视图: 'docs'=文档库(上传文件), 'wiki'=知识笔记(写 markdown)
const knowledgeTab = ref('docs')
// 全局搜索直达：目标 wiki 页 / 文档（子组件打开后清空，保证同一目标可重复跳转）
const wikiOpenPageId = ref(null)
const docsOpenDocumentId = ref(null)
// 「文档 → 笔记」AI 草稿：交给 WikiPages 预填新建页
const wikiIncomingDraft = ref(null)

function onSearchNavigate(hit) {
  if (!hit) return
  if (hit.type === 'WIKI' && hit.wikiPageId) {
    navigateTo('knowledge', 'wiki')
    wikiOpenPageId.value = hit.wikiPageId
  } else if (hit.documentId) {
    navigateTo('knowledge', 'docs')
    docsOpenDocumentId.value = hit.documentId
  }
}

function onWikiDraftReady(draft) {
  if (!draft) return
  navigateTo('knowledge', 'wiki')
  wikiIncomingDraft.value = draft
}
// Wiki 子视图: 'pages'=页面列表/编辑器, 'graph'=知识图谱（与 Wiki 同页面，仅切换视图）
const wikiView = ref('pages')
const assistantMounted = ref(false)
const accountMenuOpen = ref(false)
const passwordFormOpen = ref(false)
const currentPassword = ref('')
const newPassword = ref('')
const confirmPassword = ref('')
const passwordError = ref('')
const passwordSuccess = ref('')
const modelConfigOpen = ref(false)
const modelConfigVersion = ref(0)
const changingPassword = ref(false)
const avatarSrc = ref('')
const logoutConfirmOpen = ref(false)
const loggingOut = ref(false)
const workspaces = ref([])
const activeWorkspaceId = ref('')
const workspaceError = ref('')
const switchingWorkspace = ref(false)
const workspaceManagerOpen = ref(false)
const mobileNavOpen = ref(false)
const accountMenuRef = ref(null)
let revealObserver = null
let revealMutationObserver = null

// 'graph' 已并入 knowledge 的 Wiki 视图，不再是独立导航项（旧链接在 readUrlState 里兼容）
const navigableSections = new Set(['home', 'assistant', 'records', 'knowledge', 'users', 'maintenance', 'feedback', 'profile'])

function readUrlState() {
  const params = new URLSearchParams(window.location.search)
  let section = params.get('section') || window.location.hash.slice(1)
  let tab = params.get('tab') === 'wiki' ? 'wiki' : 'docs'
  let view = params.get('view') === 'graph' ? 'graph' : 'pages'
  if (section === 'wiki') { section = 'knowledge'; tab = 'wiki' }
  // 兼容旧链接：知识图谱以前是独立导航项 ?section=graph
  if (section === 'graph') { section = 'knowledge'; tab = 'wiki'; view = 'graph' }
  return {
    section: navigableSections.has(section) ? section : 'home',
    tab,
    view,
    workspaceId: params.get('workspace') || ''
  }
}

function canAccessSection(section, user) {
  return !['users', 'maintenance', 'feedback'].includes(section)
    || user?.systemRole === 'ADMIN'
    || user?.systemRole === 'SUPER_ADMIN'
}

function syncUrlState({ replace = false } = {}) {
  const url = new URL(window.location.href)
  url.searchParams.set('section', activeSection.value)
  if (activeSection.value === 'knowledge') {
    url.searchParams.set('tab', knowledgeTab.value)
    if (knowledgeTab.value === 'wiki' && wikiView.value === 'graph') url.searchParams.set('view', 'graph')
    else url.searchParams.delete('view')
  } else {
    url.searchParams.delete('tab')
    url.searchParams.delete('view')
  }
  if (activeWorkspaceId.value) url.searchParams.set('workspace', activeWorkspaceId.value)
  else url.searchParams.delete('workspace')
  url.hash = ''
  window.history[replace ? 'replaceState' : 'pushState']({}, '', url)
}

function applyUrlState() {
  const state = readUrlState()
  activeSection.value = canAccessSection(state.section, currentUser.value) ? state.section : 'assistant'
  // URL 直接恢复到 assistant 时（强刷 / 前进后退）也必须挂载页面组件，
  // 否则只有导航高亮、内容区空白（assistantMounted 仅在 navigateTo 里设置的漏网场景）
  if (activeSection.value === 'assistant') assistantMounted.value = true
  if (state.section === 'knowledge') {
    knowledgeTab.value = state.tab || 'docs'
    wikiView.value = state.view || 'pages'
  }
  const workspace = workspaces.value.find(item => item.id === state.workspaceId)
  if (workspace) {
    activeWorkspaceId.value = workspace.id
    setActiveWorkspaceId(workspace.id)
  }
}

function handlePopState() {
  if (!currentUser.value) return
  applyUrlState()
  nextTick(() => window.scrollTo({ top: 0, behavior: 'auto' }))
}

function handleAccountKeydown(event) {
  if (event.key === 'Escape') {
    accountMenuOpen.value = false
    authOpen.value = false
  }
}

function handleAccountFocusout(event) {
  if (accountMenuOpen.value && accountMenuRef.value && !accountMenuRef.value.contains(event.relatedTarget)) {
    accountMenuOpen.value = false
  }
}

function handleDocumentClick(event) {
  if (accountMenuOpen.value && accountMenuRef.value && !accountMenuRef.value.contains(event.target)) {
    accountMenuOpen.value = false
  }
}

function scrollPublicTop() {
  window.scrollTo({ top: 0, behavior: 'smooth' })
}

onMounted(async () => {
  setupScrollReveal()
  window.addEventListener('popstate', handlePopState)
  window.addEventListener(AUTH_UNAUTHORIZED_EVENT, handleUnauthorized)
  document.addEventListener('keydown', handleAccountKeydown)
  document.addEventListener('click', handleDocumentClick)
  clearLegacyAccessToken()
  try {
    const user = await fetchCurrentUser()
    await restoreWorkspace(user)
  } catch {
    currentUser.value = null
    setActiveWorkspaceId('')
    authOpen.value = false
  } finally {
    checkingSession.value = false
    appReady.value = true
  }
})

function revealPendingElements() {
  document.querySelectorAll('[data-reveal]:not(.is-visible)').forEach((element) => {
    if (!revealObserver) element.classList.add('is-visible')
    else revealObserver.observe(element)
  })
}

function setupScrollReveal() {
  if (!('IntersectionObserver' in window)) {
    revealPendingElements()
    return
  }
  revealObserver = new IntersectionObserver((entries, observer) => {
    entries.forEach((entry) => {
      if (!entry.isIntersecting) return
      entry.target.classList.add('is-visible')
      observer.unobserve(entry.target)
    })
  }, { rootMargin: '0px 0px -10% 0px', threshold: 0.08 })
  revealMutationObserver = new MutationObserver(revealPendingElements)
  revealMutationObserver.observe(document.body, { childList: true, subtree: true })
  revealPendingElements()
}

function resetSessionState() {
  if (avatarSrc.value) URL.revokeObjectURL(avatarSrc.value)
  avatarSrc.value = ''
  currentUser.value = null
  workspaces.value = []
  activeWorkspaceId.value = ''
  setActiveWorkspaceId('')
  activeSection.value = 'home'
  syncUrlState({ replace: true })
  accountMenuOpen.value = false
  passwordFormOpen.value = false
  workspaceManagerOpen.value = false
  logoutConfirmOpen.value = false
  modelConfigOpen.value = false
}

function handleUnauthorized() {
  const wasAuthenticated = Boolean(currentUser.value)
  clearLegacyAccessToken()
  resetSessionState()
  // 首次打开页面时 /api/auth/me 的 401 只代表未登录，不主动弹窗；会话过期才提示重登。
  if (wasAuthenticated) authOpen.value = true
}

async function handleLogout() {
  loggingOut.value = true
  try {
    await logout()
    resetSessionState()
  } finally {
    loggingOut.value = false
  }
}

async function restoreWorkspace(user) {
  appReady.value = false
  restoringWorkspace.value = true
  try {
    activeSection.value = 'home'
    accountMenuOpen.value = false
    passwordFormOpen.value = false
    workspaceManagerOpen.value = false
    currentUser.value = user
    avatarSrc.value = user?.avatarUrl || ''
    workspaces.value = await initializePersonalWorkspace()
    activeWorkspaceId.value = workspaces.value.find(workspace => workspace.type === 'PERSONAL')?.id || ''
    applyUrlState()
    syncUrlState({ replace: true })
    await nextTick()
    window.scrollTo({ top: 0, behavior: 'auto' })
  } finally {
    restoringWorkspace.value = false
    appReady.value = true
  }
}

async function switchWorkspace(event) {
  const workspaceId = event.target.value
  if (!workspaceId || workspaceId === activeWorkspaceId.value || switchingWorkspace.value) return
  switchingWorkspace.value = true
  workspaceError.value = ''
  try {
    setActiveWorkspaceId(workspaceId)
    activeWorkspaceId.value = workspaceId
    syncUrlState()
  } catch {
    workspaceError.value = '空间切换失败，请稍后重试。'
  } finally {
    switchingWorkspace.value = false
  }
}

function workspaceTypeLabel(type) {
  return { PERSONAL: '个人', TEAM: '团队', ORG: '组织', PUBLIC: '公共' }[type] || '空间'
}

function workspaceDisplayName(workspace) {
  return workspace.type === 'PERSONAL' ? `${currentUser.value.userName}的个人空间` : workspace.name
}

const personalWorkspaces = computed(() => workspaces.value.filter(workspace => workspace.type === 'PERSONAL'))
const publicWorkspaces = computed(() => workspaces.value.filter(workspace => workspace.type === 'PUBLIC'))
const orgTree = computed(() => workspaces.value
  .filter(workspace => workspace.type === 'ORG')
  .map(org => ({ ...org, children: workspaces.value.filter(workspace => workspace.parentId === org.id) })))

async function handleWorkspaceCreated(workspace) {
  workspaceError.value = ''
  try {
    workspaces.value = await fetchWorkspaces()
    workspaceManagerOpen.value = false
    await switchWorkspace({ target: { value: workspace.id } })
  } catch {
    workspaceError.value = '团队空间已创建，但空间列表刷新失败。'
  }
}

async function refreshAvatar() {
  try {
    const nextAvatar = await fetchAvatarUrl()
    if (avatarSrc.value) URL.revokeObjectURL(avatarSrc.value)
    avatarSrc.value = nextAvatar
  } catch {
    avatarSrc.value = ''
  }
}

function updateCurrentUser(user) {
  currentUser.value = { ...currentUser.value, ...user }
}

function openProfile() {
  navigateTo('profile')
  accountMenuOpen.value = false
  mobileNavOpen.value = false
}

// 知识库子视图切换：写回 URL，刷新/分享链接后仍停在同一个 tab
function selectKnowledgeTab(tab) {
  const next = tab === 'wiki' ? 'wiki' : 'docs'
  if (knowledgeTab.value === next) return
  knowledgeTab.value = next
  syncUrlState()
}

function onWikiViewChange(next) {
  wikiView.value = next === 'graph' ? 'graph' : 'pages'
  syncUrlState()
}

function navigateTo(section, tab) {
  if (!navigableSections.has(section) || !canAccessSection(section, currentUser.value)) return
  const update = () => {
    if (section === 'assistant') assistantMounted.value = true
    // 首页入口卡可直达知识库的指定标签页（docs=文档库 / wiki=知识笔记）
    if (section === 'knowledge' && tab) {
      knowledgeTab.value = tab === 'wiki' ? 'wiki' : 'docs'
    }
    activeSection.value = section
    mobileNavOpen.value = false
    syncUrlState()
    nextTick(() => window.scrollTo({ top: 0, behavior: 'auto' }))
  }
  if (document.startViewTransition && !window.matchMedia('(prefers-reduced-motion: reduce)').matches) {
    document.startViewTransition(update)
  } else {
    update()
  }
}

onBeforeUnmount(() => {
  if (avatarSrc.value) URL.revokeObjectURL(avatarSrc.value)
  revealObserver?.disconnect()
  revealMutationObserver?.disconnect()
  window.removeEventListener('popstate', handlePopState)
  window.removeEventListener(AUTH_UNAUTHORIZED_EVENT, handleUnauthorized)
  document.removeEventListener('keydown', handleAccountKeydown)
  document.removeEventListener('click', handleDocumentClick)
})

async function submitPasswordChange() {
  passwordError.value = ''
  passwordSuccess.value = ''
  changingPassword.value = true
  try {
    await changePassword({
      currentPassword: currentPassword.value,
      newPassword: newPassword.value,
      confirmPassword: confirmPassword.value
    })
    currentPassword.value = ''
    newPassword.value = ''
    confirmPassword.value = ''
    passwordSuccess.value = '密码已更新，其他设备已退出登录。'
  } catch (error) {
    passwordError.value = error.message || '修改密码失败，请稍后重试。'
  } finally {
    changingPassword.value = false
  }
}
</script>

<template>
  <div v-if="checkingSession || restoringWorkspace || !appReady" class="auth-page"><p>{{ currentUser ? '正在打开工作台...' : '正在恢复登录状态...' }}</p></div>
  <template v-else-if="currentUser">
    <div class="learning-portal" :class="{ 'content-page': activeSection !== 'assistant' }" @keydown.esc="mobileNavOpen = false">
      <header class="portal-header">
        <button type="button" class="portal-brand" @click="navigateTo('home')">
           <img class="portal-mark" src="/brand/ChatGPT%20Image%202026%E5%B9%B48%E6%9C%8817%E6%97%A5%2016_29_03.png" width="40" height="40" alt="识海" />
          <span>识海 <small>LEARNING STUDIO</small></span>
        </button>
         <button type="button" class="portal-mobile-menu-button" :aria-expanded="mobileNavOpen" aria-controls="portal-navigation" :aria-label="mobileNavOpen ? '关闭主导航' : '打开主导航'" @click="mobileNavOpen = !mobileNavOpen"><span></span><span></span><span></span></button>
        <nav id="portal-navigation" class="portal-nav" :class="{ 'mobile-open': mobileNavOpen }" aria-label="主导航">
          <button type="button" class="portal-nav-close" aria-label="关闭主导航" @click="mobileNavOpen = false">×</button>
          <button :class="{ active: activeSection === 'home' }" type="button" @click="navigateTo('home')">
            <svg viewBox="0 0 24 24" aria-hidden="true"><path d="M4 11.5 12 4l8 7.5-1.5 1.3-.5-.5V20a1 1 0 0 1-1 1H7a1 1 0 0 1-1-1v-7.7l-.5.5zM9.5 21v-6h5v6"/></svg>
            <span>首页</span>
          </button>
          <button :class="{ active: activeSection === 'assistant' }" type="button" @click="navigateTo('assistant')">
            <svg viewBox="0 0 24 24" aria-hidden="true"><path d="M12 3a7 7 0 0 0-7 7v2.5a3.5 3.5 0 0 0 3.5 3.5H10v2H8.5a1.5 1.5 0 0 0 0 3H12a3 3 0 0 0 3-3v-2h.5a3.5 3.5 0 0 0 3.5-3.5V10a7 7 0 0 0-7-7Z"/><path d="M9 10h.01M15 10h.01M9.5 13.5c1.4 1 3.6 1 5 0"/></svg>
            <span>AI 学习助手</span>
          </button>
          <button :class="{ active: activeSection === 'records' }" type="button" @click="navigateTo('records')">
            <svg viewBox="0 0 24 24" aria-hidden="true"><path d="M5.5 4.5A2.5 2.5 0 0 1 8 2h9.5a1 1 0 0 1 1 1v15.5a.5.5 0 0 1-.8.4L15 17l-2.7 1.9a.5.5 0 0 1-.6 0L9 17l-2.7 1.9a.5.5 0 0 1-.8-.4V4.5Z"/><path d="M9 6.5h5.5M9 10h5.5"/></svg>
            <span>学习记录</span>
          </button>
          <button :class="{ active: activeSection === 'knowledge' }" type="button" @click="navigateTo('knowledge')">
            <svg viewBox="0 0 24 24" aria-hidden="true"><path d="M4 6.5 12 3l8 3.5-8 3.5-8-3.5Z"/><path d="m6 9.5 6 2.7 6-2.7M6 13l6 2.7 6-2.7M6 16.5l6 2.7 6-2.7"/></svg>
            <span>知识库</span>
          </button>
          <button v-if="currentUser.systemRole === 'ADMIN' || currentUser.systemRole === 'SUPER_ADMIN'" :class="{ active: activeSection === 'users' }" type="button" @click="navigateTo('users')">
            <svg viewBox="0 0 24 24" aria-hidden="true"><circle cx="9" cy="8" r="3"/><path d="M3.5 19a5.5 5.5 0 0 1 11 0M16 7.5a2.5 2.5 0 0 1 0 5M17 15a4 4 0 0 1 3.5 4"/></svg>
            <span>用户管理</span>
          </button>
          <button v-if="currentUser.systemRole === 'ADMIN' || currentUser.systemRole === 'SUPER_ADMIN'" :class="{ active: activeSection === 'maintenance' }" type="button" @click="navigateTo('maintenance')">
            <svg viewBox="0 0 24 24" aria-hidden="true"><path d="M14.7 6.3a4 4 0 0 0-5 5L4 17l3 3 5.7-5.7a4 4 0 0 0 5-5l-2.2 2.2-3-3 2.2-2.2Z"/></svg>
            <span>系统维护</span>
          </button>
          <button v-if="currentUser.systemRole === 'ADMIN' || currentUser.systemRole === 'SUPER_ADMIN'" :class="{ active: activeSection === 'feedback' }" type="button" @click="navigateTo('feedback')">
            <svg viewBox="0 0 24 24" aria-hidden="true"><path d="M4 5.5A1.5 1.5 0 0 1 5.5 4h13A1.5 1.5 0 0 1 20 5.5v9a1.5 1.5 0 0 1-1.5 1.5H10l-4 4v-4H5.5A1.5 1.5 0 0 1 4 14.5z"/><path d="M8.5 8.5h7M8.5 11.5h4"/></svg>
            <span>用户反馈</span>
          </button>
          </nav>
        <div class="portal-user-tools">
          <GlobalSearch @navigate="onSearchNavigate" />
          <label class="portal-workspace-select" title="当前知识空间">
            <svg viewBox="0 0 24 24" aria-hidden="true"><path d="M4 6.5 12 3l8 3.5-8 3.5-8-3.5Z"/><path d="m6 10 6 2.7 6-2.7M6 14l6 2.7 6-2.7"/></svg>
            <select :value="activeWorkspaceId" :disabled="switchingWorkspace" aria-label="切换知识空间" @change="switchWorkspace">
              <option v-for="workspace in personalWorkspaces" :key="workspace.id" :value="workspace.id">
                {{ workspaceDisplayName(workspace) }} · {{ workspaceTypeLabel(workspace.type) }}
              </option>
              <optgroup v-for="org in orgTree" :key="org.id" :label="`${org.name}（组织）`">
                <option :value="org.id">{{ org.name }} · 组织根空间</option>
                <option v-for="child in org.children" :key="child.id" :value="child.id">↳ {{ child.name }} · {{ workspaceTypeLabel(child.type) }}</option>
              </optgroup>
              <option v-for="workspace in publicWorkspaces" :key="workspace.id" :value="workspace.id">
                {{ workspaceDisplayName(workspace) }} · {{ workspaceTypeLabel(workspace.type) }}
              </option>
            </select>
          </label>
          <span v-if="workspaceError" class="portal-workspace-error">{{ workspaceError }}</span>
           <div ref="accountMenuRef" class="portal-account-menu" @focusout="handleAccountFocusout">
             <button type="button" class="portal-avatar-button" :aria-label="accountMenuOpen ? '关闭账户菜单' : '打开账户菜单'" :aria-expanded="accountMenuOpen" aria-controls="portal-account-dropdown" @click="accountMenuOpen = !accountMenuOpen">
              <img v-if="avatarSrc" :src="avatarSrc" width="38" height="38" loading="lazy" alt="">
              <span v-else>{{ currentUser.userName.slice(0, 1) }}</span>
            </button>
            <strong class="portal-user-name">{{ currentUser.userName }}</strong>
             <div v-if="accountMenuOpen" id="portal-account-dropdown" class="portal-account-dropdown">
              <div class="portal-account-profile"><img v-if="avatarSrc" :src="avatarSrc" width="34" height="34" loading="lazy" alt=""><span v-else>{{ currentUser.userName.slice(0, 1) }}</span><strong>{{ currentUser.userName }}</strong></div>
               <button type="button" @click="openProfile">个人资料</button>
              <button type="button" @click="passwordFormOpen = !passwordFormOpen">修改密码</button>
           <form v-if="passwordFormOpen" class="portal-password-form" aria-live="polite" @submit.prevent="submitPasswordChange">
             <input v-model="currentPassword" type="password" autocomplete="current-password" placeholder="当前密码" required aria-label="当前密码">
             <input v-model="newPassword" type="password" autocomplete="new-password" minlength="8" maxlength="128" placeholder="新密码（至少 8 位）" required aria-label="新密码">
             <input v-model="confirmPassword" type="password" autocomplete="new-password" minlength="8" maxlength="128" placeholder="确认新密码" required aria-label="确认新密码">
                <p v-if="passwordError" class="portal-password-error">{{ passwordError }}</p>
                <p v-if="passwordSuccess" class="portal-password-success">{{ passwordSuccess }}</p>
                 <button class="portal-password-submit" type="submit" :disabled="changingPassword" :aria-busy="changingPassword">{{ changingPassword ? '正在更新...' : '确认修改' }}</button>
              </form>
              <button type="button" class="portal-logout" @click="logoutConfirmOpen = true; accountMenuOpen = false">退出登录</button>
            </div>
          </div>
        </div>
      </header>
      <div v-if="mobileNavOpen" class="portal-nav-backdrop" role="presentation" @click="mobileNavOpen = false"></div>
       <HomePage
        v-if="activeSection === 'home'"
        :user="currentUser"
        :workspace-id="activeWorkspaceId"
        :workspace="workspaces.find(item => item.id === activeWorkspaceId) || null"
        @navigate="navigateTo"
      />
         <LearningAssistantPage v-if="assistantMounted" v-show="activeSection === 'assistant'" :key="`learning-${activeWorkspaceId}`" :workspace-id="activeWorkspaceId" :current-user="currentUser" :model-config-version="modelConfigVersion" @manage-models="modelConfigOpen = true" @wiki-draft-ready="onWikiDraftReady" />
       <LearningRecords v-if="activeSection === 'records'" :key="`records-${activeWorkspaceId}`" :workspace="workspaces.find(item => item.id === activeWorkspaceId)" />
      <UserManagement v-else-if="activeSection === 'users'" :current-user="currentUser" />
       <SystemMaintenance v-else-if="activeSection === 'maintenance'" :key="`maintenance-${activeWorkspaceId}`" :workspace="workspaces.find(item => item.id === activeWorkspaceId)" :current-user="currentUser" />
       <FeedbackReview v-else-if="activeSection === 'feedback'" :key="`feedback-${activeWorkspaceId}`" :workspace="workspaces.find(item => item.id === activeWorkspaceId)" :current-user="currentUser" />
      <template v-else-if="activeSection === 'knowledge'">
        <div class="knowledge-shell">
          <div class="knowledge-tabs" role="tablist" aria-label="知识库子视图">
            <button :class="{ active: knowledgeTab === 'docs' }" type="button" role="tab" :aria-selected="knowledgeTab === 'docs'" @click="selectKnowledgeTab('docs')">文档库</button>
            <button :class="{ active: knowledgeTab === 'wiki' }" type="button" role="tab" :aria-selected="knowledgeTab === 'wiki'" @click="selectKnowledgeTab('wiki')">知识笔记</button>
          </div>
          <KnowledgeBase v-show="knowledgeTab === 'docs'" :key="`knowledge-${activeWorkspaceId}`" :workspace="workspaces.find(item => item.id === activeWorkspaceId)" :current-user="currentUser" :initial-document-id="docsOpenDocumentId" @manage-workspace="workspaceManagerOpen = true" @document-opened="docsOpenDocumentId = null" @wiki-draft-ready="onWikiDraftReady" />
          <WikiPages v-show="knowledgeTab === 'wiki'" :key="`wiki-${activeWorkspaceId}`" :workspace="workspaces.find(item => item.id === activeWorkspaceId)" :initial-view="wikiView" :open-page-id="wikiOpenPageId" :incoming-draft="wikiIncomingDraft" @wiki-page-opened="wikiOpenPageId = null" @wiki-draft-consumed="wikiIncomingDraft = null" @view-change="onWikiViewChange" />
        </div>
      </template>
      <UserProfile v-else-if="activeSection === 'profile'" :user="currentUser" :avatar-src="avatarSrc" @updated="updateCurrentUser" @avatar-updated="refreshAvatar" />
      <ConfirmDialog v-if="logoutConfirmOpen" title="确认退出登录？" message="退出后需要重新输入账号和密码才能进入学习工作台。" confirm-text="退出登录" :busy="loggingOut" danger @confirm="handleLogout" @cancel="logoutConfirmOpen = false" />
      <WorkspaceManager v-if="workspaceManagerOpen" :workspace="workspaces.find(item => item.id === activeWorkspaceId)" :can-create-public="currentUser.systemRole === 'ADMIN' || currentUser.systemRole === 'SUPER_ADMIN'" :can-create-org="currentUser.systemRole === 'SUPER_ADMIN'" @close="workspaceManagerOpen = false" @created="handleWorkspaceCreated" />
        <ModelConfig v-if="modelConfigOpen" :current-user="currentUser" @close="modelConfigOpen = false" @saved="modelConfigVersion += 1" />
        <SupportAgentPanel v-if="currentUser" :key="`${currentUser.account}-${currentUser.systemRole}-${activeWorkspaceId}`" :workspace="workspaces.find(item => item.id === activeWorkspaceId)" :current-user="currentUser" />
      <footer class="site-footer">
        <a href="https://beian.miit.gov.cn/" target="_blank" rel="noopener noreferrer">鄂ICP备2026046031号</a>
      </footer>
    </div>
  </template>
  <template v-else>
    <div class="public-site">
      <header class="public-header">
        <button type="button" class="public-brand" @click="scrollPublicTop">
          <img class="public-brand-mark" src="/brand/ChatGPT%20Image%202026%E5%B9%B48%E6%9C%8817%E6%97%A5%2016_29_03.png" width="42" height="42" alt="识海" />
          <span>识海 <small>LEARNING STUDIO</small></span>
        </button>
        <nav class="public-nav" aria-label="公开页面导航">
          <a href="#features">核心能力</a>
          <a href="#workflow">使用流程</a>
          <button type="button" class="public-primary-button" @click="authOpen = true">开始使用</button>
        </nav>
      </header>

      <main class="public-landing">
        <section class="public-hero">
          <div class="public-hero-copy">
            <span class="public-kicker">PERSONAL KNOWLEDGE · AI LEARNING</span>
            <h1>把散落的资料，<em>变成真正会用的知识。</em></h1>
            <p>识海帮助你整理个人与团队资料，让 AI 基于你自己的知识空间回答问题、辅助学习，并把每一次理解沉淀成可复用的知识资产。</p>
            <div class="public-hero-actions">
              <button type="button" class="public-primary-button" @click="authOpen = true">免费开始使用</button>
              <a href="#workflow" class="public-secondary-button">了解它如何工作</a>
            </div>
            <div class="public-trust-line"><span>无需先登录即可了解</span><i></i><span>个人、团队与公共空间</span><i></i><span>资料权限隔离</span></div>
          </div>
          <div class="public-hero-visual" aria-label="知识库工作流程示意图">
            <div class="public-visual-orbit"><span>你的知识</span><strong>可检索<br>可理解<br>可复用</strong></div>
            <div class="public-visual-card public-visual-card-top"><small>INGEST</small><strong>导入资料</strong><span>PDF · Markdown · Office</span></div>
            <div class="public-visual-card public-visual-card-left"><small>RETRIEVE</small><strong>精准检索</strong><span>语义 + 关键词</span></div>
            <div class="public-visual-card public-visual-card-right"><small>LEARN</small><strong>AI 学习</strong><span>回答 · 练习 · 复习</span></div>
          </div>
        </section>

        <section id="features" class="public-section public-features">
          <div class="public-section-heading"><span class="public-kicker">WHY SHIHAI</span><h2>让知识从“存下来”<br>走向“用起来”。</h2><p>从资料进入系统，到成为你可以随时调用的学习能力，识海负责处理复杂的底层工作。</p></div>
          <div class="public-feature-grid">
            <article><span class="public-feature-number">01</span><h3>属于你的知识空间</h3><p>个人空间保护隐私，团队空间促进协作，组织和公共空间承载共享知识。</p></article>
            <article><span class="public-feature-number">02</span><h3>资料自动变得可检索</h3><p>上传文档后，系统自动解析、OCR、切分和建立索引，不需要手动整理成数据库。</p></article>
            <article><span class="public-feature-number">03</span><h3>回答有依据，更可靠</h3><p>AI 基于你有权限访问的资料回答，并保留来源、页码和片段信息，方便回看核对。</p></article>
          </div>
        </section>

        <section id="workflow" class="public-section public-workflow">
          <div class="public-workflow-heading"><span class="public-kicker">HOW IT WORKS</span><h2>三步，让资料开始工作。</h2></div>
          <div class="public-workflow-grid"><div><span>01</span><strong>导入资料</strong><p>上传 PDF、Word、Markdown、表格、演示文稿或图片。</p></div><b>→</b><div><span>02</span><strong>自动建立索引</strong><p>系统完成解析、OCR、内容切分和向量化处理。</p></div><b>→</b><div><span>03</span><strong>提问与沉淀</strong><p>AI 基于授权知识回答，学习内容还能沉淀为正式笔记。</p></div></div>
        </section>

        <section class="public-final-cta"><div><span class="public-kicker">START YOUR KNOWLEDGE JOURNEY</span><h2>让下一次提问，<br>从你的知识出发。</h2></div><button type="button" class="public-primary-button" @click="authOpen = true">进入识海</button></section>
      </main>
      <footer class="site-footer"><a href="https://beian.miit.gov.cn/" target="_blank" rel="noopener noreferrer">鄂ICP备2026046031号</a></footer>
    </div>
    <div v-if="authOpen" class="auth-modal-backdrop" @click.self="authOpen = false">
      <section class="auth-modal" role="dialog" aria-modal="true" aria-label="登录或注册">
        <button type="button" class="auth-modal-close" aria-label="关闭" @click="authOpen = false">×</button>
        <AuthPage @authenticated="restoreWorkspace" />
      </section>
    </div>
  </template>
</template>
