<script setup>
import { computed, onMounted, ref } from 'vue'
import { createEvalCaseFromFeedback, fetchAdminFeedback } from '../api/chatFeedbackApi'

const props = defineProps({
  workspace: { type: Object, default: null },
  currentUser: { type: Object, default: null },
  embedded: { type: Boolean, default: false }
})

const feedbacks = ref([])
const loading = ref(false)
const error = ref('')
const success = ref('')
const filter = ref('all') // all | bad | good
const query = ref('')
const promotingId = ref(null)

const workspaceId = computed(() => props.workspace?.id || '')

const counts = computed(() => ({
  total: feedbacks.value.length,
  bad: feedbacks.value.filter(item => item.rating === -1).length,
  good: feedbacks.value.filter(item => item.rating === 1).length
}))

const filteredFeedbacks = computed(() => {
  let list = feedbacks.value
  if (filter.value === 'bad') list = list.filter(item => item.rating === -1)
  else if (filter.value === 'good') list = list.filter(item => item.rating === 1)
  const keyword = query.value.trim().toLowerCase()
  if (keyword) {
    list = list.filter(item => [item.question, item.answer, item.reason]
      .some(value => String(value || '').toLowerCase().includes(keyword)))
  }
  return list
})

onMounted(load)

async function load() {
  if (!workspaceId.value) {
    error.value = '请选择一个知识空间后再查看反馈。'
    return
  }
  loading.value = true
  error.value = ''
  try {
    feedbacks.value = await fetchAdminFeedback(workspaceId.value, null)
  } catch (nextError) {
    error.value = nextError.message || '反馈列表加载失败。'
  } finally {
    loading.value = false
  }
}

async function promote(item) {
  if (promotingId.value) return
  promotingId.value = item.id
  error.value = ''
  success.value = ''
  try {
    await createEvalCaseFromFeedback(item.id)
    success.value = '已沉淀为评测草稿，可在评测面板的 DRAFT 套件中查看。'
  } catch (nextError) {
    error.value = nextError.message || '沉淀评测题失败。'
  } finally {
    promotingId.value = null
  }
}

function formatTime(value) {
  return value ? new Date(value).toLocaleString('zh-CN', { hour12: false }) : '-'
}

function truncate(value, max = 160) {
  const text = String(value || '').trim()
  return text.length > max ? `${text.slice(0, max)}…` : (text || '（空）')
}
</script>

<template>
  <main class="feedback-dashboard" :class="{ 'is-embedded': embedded }">
    <section v-if="!embedded" class="feedback-hero" data-reveal>
      <div>
        <p class="records-badge">知识闭环</p>
        <h1>用户反馈</h1>
        <p>查看用户对 AI 回答的 👍/👎 反馈，把答得不好的问题沉淀为评测题，形成持续改进闭环。</p>
      </div>
      <div class="feedback-stats">
        <span><strong>{{ counts.total }}</strong>全部反馈</span>
        <span><strong>{{ counts.bad }}</strong>差评</span>
        <span><strong>{{ counts.good }}</strong>好评</span>
      </div>
    </section>

    <section class="feedback-card" data-reveal>
      <header>
        <div>
          <h2>反馈列表</h2>
          <p>{{ workspace ? workspace.name : '未选择空间' }} · 最近 200 条</p>
        </div>
        <input v-model="query" type="search" placeholder="搜索问题、回答或原因" aria-label="搜索反馈">
      </header>

      <div class="feedback-tabs" role="tablist" aria-label="反馈筛选">
        <button :class="{ active: filter === 'all' }" type="button" role="tab" :aria-selected="filter === 'all'" @click="filter = 'all'">全部 {{ counts.total }}</button>
        <button :class="{ active: filter === 'bad' }" type="button" role="tab" :aria-selected="filter === 'bad'" @click="filter = 'bad'">差评 {{ counts.bad }}</button>
        <button :class="{ active: filter === 'good' }" type="button" role="tab" :aria-selected="filter === 'good'" @click="filter = 'good'">好评 {{ counts.good }}</button>
      </div>

      <p v-if="error" class="feedback-message error">{{ error }}</p>
      <p v-if="success" class="feedback-message success">{{ success }}</p>
      <p v-if="loading" class="feedback-empty">正在加载反馈...</p>
      <p v-else-if="!filteredFeedbacks.length" class="feedback-empty">暂无符合条件的反馈</p>

      <ul v-else class="feedback-list">
        <li v-for="item in filteredFeedbacks" :key="item.id" class="feedback-item">
          <div class="feedback-item-head">
            <span :class="['feedback-rating', item.rating === 1 ? 'good' : 'bad']">{{ item.rating === 1 ? '👍 好评' : '👎 差评' }}</span>
            <time>{{ formatTime(item.updatedAt) }}</time>
          </div>
          <div class="feedback-item-body">
            <p class="feedback-q"><strong>问：</strong>{{ truncate(item.question, 200) }}</p>
            <p class="feedback-a"><strong>答：</strong>{{ truncate(item.answer, 240) }}</p>
            <p v-if="item.reason" class="feedback-reason"><strong>用户原因：</strong>{{ truncate(item.reason, 200) }}</p>
            <p v-if="item.sourceFiles && item.sourceFiles.length" class="feedback-sources">
              <strong>引用：</strong>
              <code v-for="file in item.sourceFiles" :key="file">{{ file }}</code>
            </p>
          </div>
          <div class="feedback-item-foot">
            <button type="button" :disabled="promotingId === item.id" @click="promote(item)">
              {{ promotingId === item.id ? '沉淀中…' : '沉淀为评测题' }}
            </button>
          </div>
        </li>
      </ul>
    </section>
  </main>
</template>
