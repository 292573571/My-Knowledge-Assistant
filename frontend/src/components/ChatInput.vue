<script setup>
import { computed, onBeforeUnmount, onMounted, ref } from 'vue'
import { ocrChatImage } from '../api/learningAssistantApi'

const props = defineProps({
  disabled: {
    type: Boolean,
    default: false
  },
  stoppable: {
    type: Boolean,
    default: false
  },
  mode: {
    type: String,
    default: 'AUTO'
  },
  modeLabels: {
    type: Object,
    default: () => ({})
  },
  modelId: {
    type: [Number, String],
    default: null
  },
  modelOptions: {
    type: Array,
    default: () => []
  },
  currentModel: {
    type: Object,
    default: null
  },
  canManageModels: {
    type: Boolean,
    default: false
  },
  webSearch: {
    type: Boolean,
    default: false
  }
})

const emit = defineEmits(['send', 'stop', 'update:mode', 'update:modelId', 'update:webSearch', 'manage-models'])
const MAX_IMAGES = 3
const MAX_IMAGE_BYTES = 10 * 1024 * 1024
const LONG_INPUT_WARN_CHARS = 16000

const text = ref('')
const isComposing = ref(false)
// 统一的「+」附件菜单：主菜单三项（截图提问 / 模式 / 模型），模式与模型点开子面板。
const plusMenuOpen = ref(false)
const plusSubmenu = ref(null) // null | 'mode' | 'model'
const modelQuery = ref('')
const plusButton = ref(null)
const fileInput = ref(null)
const attachments = ref([])
const dragActive = ref(false)

const modeLabel = computed(() => props.modeLabels[props.mode] || '选择模式')
const modelLabel = computed(() => {
  if (props.modelId !== null && props.modelId !== undefined) {
    return props.modelOptions.find(model => String(model.id) === String(props.modelId))?.name || '选择模型'
  }
  return props.currentModel?.name || props.currentModel?.model || '当前模型'
})
const currentModelSelected = computed(() => {
  if (props.modelId === null || props.modelId === undefined) return true
  const selected = props.modelOptions.find(model => String(model.id) === String(props.modelId))
  return selected?.name === props.currentModel?.name && selected?.model === props.currentModel?.model
})
const visibleModels = computed(() => props.modelOptions.filter(model => {
  if (!props.currentModel) return true
  return !(model.name === props.currentModel.name && model.model === props.currentModel.model)
}))
const filteredVisibleModels = computed(() => {
  const query = modelQuery.value.trim().toLowerCase()
  const models = visibleModels.value
  if (!query) return models
  return models.filter(model => `${model.name} ${model.model}`.toLowerCase().includes(query))
})
const recognizing = computed(() => attachments.value.some(item => item.status === 'loading'))
const attachmentChars = computed(() => attachments.value.reduce((total, item) => total + (item.text ? item.text.length : 0), 0))
const totalChars = computed(() => text.value.length + attachmentChars.value)
const showLongInputHint = computed(() => totalChars.value >= LONG_INPUT_WARN_CHARS)

const modeIcons = {
  AUTO: 'M7 5h10M5 9h14M7 13h10M9 17h6',
  CHAT: 'M5 6.5A2.5 2.5 0 0 1 7.5 4h9A2.5 2.5 0 0 1 19 6.5v5a2.5 2.5 0 0 1-2.5 2.5H11l-4 3v-3.4a2.5 2.5 0 0 1-2-2.4z',
  GUIDED: 'M12 4l1.8 5.2L19 11l-5.2 1.8L12 18l-1.8-5.2L5 11l5.2-1.8z',
  REVIEW: 'M6 5.5h12v13H6z M9 3.5v4M15 3.5v4M9 12h6M9 15h4',
  PRACTICE: 'M8 4h8v4H8z M6 8h12v11H6z M9 12h6M9 15h4'
}

function submit() {
  if (recognizing.value) return
  const value = text.value.trim()
  const imageBlocks = attachments.value
    .filter(item => item.status === 'ready' && item.text)
    .map(item => `[图片文字]\n${item.text}`)
  const fallback = imageBlocks.length ? '请阅读这张截图，说明其中的内容并回答其中的问题。' : ''
  const payload = [value || fallback, ...imageBlocks].filter(Boolean).join('\n\n')
  if (!payload) return
  emit('send', payload)
  text.value = ''
  clearAttachments()
}

function onKeydown(event) {
  // 中文等输入法会用 Enter 确认候选内容，不能将该事件当作发送指令。
  if (isComposing.value || event.isComposing || event.keyCode === 229) return

  if (event.key === 'Enter' && !event.shiftKey) {
    event.preventDefault()
    submit()
  }
}

function closePlusMenu() {
  plusMenuOpen.value = false
  plusSubmenu.value = null
}

function openPlusMenu() {
  if (props.disabled) return
  plusMenuOpen.value = !plusMenuOpen.value
  plusSubmenu.value = null
  modelQuery.value = ''
}

function chooseMode(value) {
  emit('update:mode', value)
  closePlusMenu()
}

function chooseModel(value) {
  emit('update:modelId', value)
  modelQuery.value = ''
  closePlusMenu()
}

function manageModels() {
  modelQuery.value = ''
  closePlusMenu()
  emit('manage-models')
}

function toggleWebSearch() {
  emit('update:webSearch', !props.webSearch)
}

function triggerPick() {
  if (props.disabled || attachments.value.length >= MAX_IMAGES) return
  fileInput.value?.click()
}

function onFileChange(event) {
  const files = Array.from(event.target.files || [])
  event.target.value = ''
  handleFiles(files)
}

function onPaste(event) {
  const files = Array.from(event.clipboardData?.items || [])
    .filter(item => item.kind === 'file' && item.type.startsWith('image/'))
    .map(item => item.getAsFile())
    .filter(Boolean)
  if (!files.length) return
  event.preventDefault()
  handleFiles(files)
}

function onDrop(event) {
  dragActive.value = false
  handleFiles(Array.from(event.dataTransfer?.files || []))
}

async function handleFiles(files) {
  if (props.disabled) return
  const images = files.filter(file => ['image/png', 'image/jpeg'].includes(file.type))
  const room = MAX_IMAGES - attachments.value.length
  for (const file of images.slice(0, Math.max(0, room))) {
    if (file.size > MAX_IMAGE_BYTES) {
      attachments.value.push({
        id: `${Date.now()}-${Math.random()}`,
        name: file.name,
        preview: '',
        text: '',
        status: 'error',
        error: '图片不能超过 10MB'
      })
      continue
    }
    const item = {
      id: `${Date.now()}-${Math.random()}`,
      name: file.name || '截图.png',
      preview: URL.createObjectURL(file),
      text: '',
      truncated: false,
      status: 'loading',
      error: ''
    }
    attachments.value.push(item)
    // 必须拿 push 之后数组里的响应式代理再改字段；直接改原始对象不会触发视图更新。
    const reactiveItem = attachments.value[attachments.value.length - 1]
    try {
      const result = await ocrChatImage(file)
      reactiveItem.text = result?.text || ''
      reactiveItem.truncated = result?.truncated === true
      reactiveItem.status = reactiveItem.text ? 'ready' : 'error'
      if (!reactiveItem.text) reactiveItem.error = '没有识别到文字'
    } catch (error) {
      reactiveItem.status = 'error'
      reactiveItem.error = error?.message || '识别失败'
    }
  }
}

function removeAttachment(item) {
  if (item.preview) URL.revokeObjectURL(item.preview)
  attachments.value = attachments.value.filter(current => current.id !== item.id)
}

function clearAttachments() {
  for (const item of attachments.value) {
    if (item.preview) URL.revokeObjectURL(item.preview)
  }
  attachments.value = []
}

function closeMenus(event) {
  if (!event.target.closest('.chat-plus-menu')) {
    closePlusMenu()
  }
}

function onWindowKeydown(event) {
  if (event.key !== 'Escape') return
  modelQuery.value = ''
  closePlusMenu()
  plusButton.value?.focus()
}

onMounted(() => {
  document.addEventListener('click', closeMenus)
  document.addEventListener('keydown', onWindowKeydown)
})
onBeforeUnmount(() => {
  document.removeEventListener('click', closeMenus)
  document.removeEventListener('keydown', onWindowKeydown)
  clearAttachments()
})
</script>

<template>
  <form class="chat-input" :class="{ 'chat-input-dragging': dragActive }" @submit.prevent="submit"
        @dragover.prevent="dragActive = true" @dragleave.prevent="dragActive = false" @drop.prevent="onDrop">
    <input ref="fileInput" class="chat-file-input" type="file" accept="image/png,image/jpeg" multiple @change="onFileChange">
    <div v-if="attachments.length" class="chat-attachments">
      <div v-for="item in attachments" :key="item.id" class="chat-attachment" :class="`chat-attachment-${item.status}`">
        <img v-if="item.preview" :src="item.preview" :alt="item.name">
        <span v-else class="chat-attachment-placeholder" aria-hidden="true">
          <svg viewBox="0 0 24 24"><path d="M5 5h14v14H5zM8 15l3-3 2.5 2.5L16 12l3 3" /><circle cx="9" cy="9" r="1.4" /></svg>
        </span>
        <span class="chat-attachment-status">
          {{ item.status === 'loading' ? '正在识别…'
            : item.status === 'error' ? item.error
            : `已识别 ${item.text.length} 字${item.truncated ? '（已截断）' : ''}` }}
        </span>
        <button type="button" class="chat-attachment-remove" aria-label="移除图片" @click="removeAttachment(item)">×</button>
      </div>
    </div>
    <textarea
      v-model="text"
      :disabled="disabled"
      maxlength="32000"
      rows="1"
      placeholder="问点什么，或从知识库中检索答案...（可粘贴截图）"
      @keydown="onKeydown"
      @paste="onPaste"
      @compositionstart="isComposing = true"
      @compositionend="isComposing = false"
    ></textarea>
    <div class="send-row">
      <div class="chat-input-controls">
         <div class="chat-plus-menu">
           <button ref="plusButton" type="button" class="chat-plus-trigger" :disabled="disabled" :aria-expanded="plusMenuOpen" aria-haspopup="menu" aria-label="添加附件或选项" title="截图提问 / 模式 / 模型 / 联网搜索" @click.stop="openPlusMenu">
             <svg viewBox="0 0 24 24" aria-hidden="true"><path d="M12 5v14M5 12h14" /></svg>
           </button>
           <div v-if="plusMenuOpen" class="chat-plus-popover" role="menu" aria-label="输入选项">
             <!-- 主菜单：截图提问 / 模式 / 模型 -->
             <template v-if="!plusSubmenu">
               <button type="button" class="chat-plus-item" role="menuitem" :disabled="attachments.length >= MAX_IMAGES"
                       aria-label="截图提问" title="上传截图，或直接 Ctrl+V 粘贴" @click="closePlusMenu(); triggerPick()">
                 <span class="chat-plus-item-icon"><svg viewBox="0 0 24 24" aria-hidden="true"><path d="M5 5h14v14H5zM8 15l3-3 2.5 2.5L16 12l3 3" /><circle cx="9" cy="9" r="1.4" /></svg></span>
                 <span class="chat-plus-item-label">截图提问</span>
                 <svg class="chat-plus-item-arrow" viewBox="0 0 24 24" aria-hidden="true"><path d="m9 6 6 6-6 6" /></svg>
               </button>
               <div class="chat-plus-divider"></div>
               <button type="button" class="chat-plus-item" role="menuitem" aria-label="学习模式" @click.stop="plusSubmenu = 'mode'">
                 <span class="chat-plus-item-icon"><svg viewBox="0 0 24 24" aria-hidden="true"><path :d="modeIcons[mode] || modeIcons.AUTO" /></svg></span>
                 <span class="chat-plus-item-label">模式</span>
                 <span class="chat-plus-item-value">{{ modeLabel }}</span>
                 <svg class="chat-plus-item-arrow" viewBox="0 0 24 24" aria-hidden="true"><path d="m9 6 6 6-6 6" /></svg>
               </button>
               <button type="button" class="chat-plus-item" role="menuitem" aria-label="对话模型" @click.stop="plusSubmenu = 'model'">
                 <span class="chat-plus-item-icon"><svg viewBox="0 0 24 24" aria-hidden="true"><path d="M5 5h14v14H5zM8 9h8M8 12h5M8 15h8" /></svg></span>
                 <span class="chat-plus-item-label">模型</span>
                 <span class="chat-plus-item-value">{{ modelLabel }}</span>
                 <svg class="chat-plus-item-arrow" viewBox="0 0 24 24" aria-hidden="true"><path d="m9 6 6 6-6 6" /></svg>
               </button>
               <div class="chat-plus-divider"></div>
               <button type="button" class="chat-plus-item" role="menuitemcheckbox" :aria-checked="webSearch"
                       aria-label="联网搜索" title="开启后跳过本地知识库，直接检索最新网络信息" @click.stop="toggleWebSearch">
                 <span class="chat-plus-item-icon"><svg viewBox="0 0 24 24" aria-hidden="true"><circle cx="12" cy="12" r="8" /><path d="M4 12h16M12 4c2.5 3 2.5 13 0 16-2.5-3-2.5-13 0-16z" /></svg></span>
                 <span class="chat-plus-item-label">联网搜索</span>
                 <span class="chat-plus-item-value">{{ webSearch ? '已开启' : '已关闭' }}</span>
                 <b v-if="webSearch" class="chat-plus-item-check" aria-hidden="true">✓</b>
               </button>
             </template>

             <!-- 子菜单：模式 -->
             <template v-else-if="plusSubmenu === 'mode'">
               <div class="chat-plus-subheader">
                 <button type="button" class="chat-plus-back" aria-label="返回" @click.stop="plusSubmenu = null">
                   <svg viewBox="0 0 24 24" aria-hidden="true"><path d="m15 6-6 6 6 6" /></svg>
                 </button>
                 <span>模式</span>
               </div>
               <button v-for="(label, value) in modeLabels" :key="value" type="button" class="chat-plus-item" role="menuitemradio" :aria-checked="mode === value" :class="{ active: mode === value }" @click="chooseMode(value)">
                 <span class="chat-plus-item-icon"><svg viewBox="0 0 24 24" aria-hidden="true"><path :d="modeIcons[value] || modeIcons.AUTO" /></svg></span>
                 <span class="chat-plus-item-label">{{ label }}</span>
                 <b v-if="mode === value" class="chat-plus-item-check" aria-hidden="true">✓</b>
               </button>
             </template>

             <!-- 子菜单：模型 -->
             <template v-else>
               <div class="chat-plus-subheader">
                 <button type="button" class="chat-plus-back" aria-label="返回" @click.stop="plusSubmenu = null">
                   <svg viewBox="0 0 24 24" aria-hidden="true"><path d="m15 6-6 6 6 6" /></svg>
                 </button>
                 <span>模型</span>
               </div>
               <label class="chat-model-search"><svg viewBox="0 0 24 24" aria-hidden="true"><circle cx="10.8" cy="10.8" r="6.8" /><path d="m16 16 4.5 4.5" /></svg><input v-model="modelQuery" type="search" placeholder="搜索模型" aria-label="搜索模型"></label>
               <button type="button" class="chat-plus-item" role="menuitemradio" :aria-checked="currentModelSelected" :class="{ active: currentModelSelected }" @click="chooseModel(null)">
                 <span class="chat-plus-item-label chat-plus-item-stack"><strong>{{ currentModel?.name || '当前配置' }}</strong><small>{{ currentModel?.model || '跟随当前配置' }}</small></span>
                 <b v-if="currentModelSelected" class="chat-plus-item-check" aria-hidden="true">✓</b>
               </button>
               <p v-if="!filteredVisibleModels.length && !modelQuery" class="chat-model-empty">暂无其他可用模型</p>
               <p v-if="!filteredVisibleModels.length && modelQuery" class="chat-model-empty">没有匹配的启用模型</p>
               <button v-for="model in filteredVisibleModels" :key="model.id" type="button" class="chat-plus-item" role="menuitemradio" :aria-checked="String(modelId) === String(model.id)" :class="{ active: String(modelId) === String(model.id) }" @click="chooseModel(model.id)">
                 <span class="chat-plus-item-label chat-plus-item-stack"><strong>{{ model.name }}</strong><small>{{ model.model }}<i v-if="model.isDefault"> · 默认</i></small></span>
                 <b v-if="String(modelId) === String(model.id)" class="chat-plus-item-check" aria-hidden="true">✓</b>
               </button>
               <button v-if="canManageModels" type="button" class="chat-plus-manage" @click="manageModels"><svg viewBox="0 0 24 24" aria-hidden="true"><path d="M4 7h10M18 7h2M4 12h3M11 12h9M4 17h10M18 17h2" /><circle cx="16" cy="7" r="2" /><circle cx="9" cy="12" r="2" /><circle cx="16" cy="17" r="2" /></svg><span>管理模型</span></button>
             </template>
           </div>
         </div>
        <span class="chat-input-hint" :class="{ 'chat-input-hint-warn': showLongInputHint }">
          <template v-if="webSearch">联网搜索已开启 · </template>
          <template v-if="showLongInputHint">内容较长，发送后会自动压缩（保留开头与结尾） · </template>
          {{ totalChars }} 字 · Enter 发送 · Shift + Enter 换行
        </span>
      </div>
      <div>
        <button v-if="disabled && stoppable" type="button" class="secondary" aria-label="停止生成" title="停止生成" @click="emit('stop')"><svg viewBox="0 0 24 24" aria-hidden="true"><rect x="7" y="7" width="10" height="10" rx="1.5" /></svg></button>
        <button v-else type="submit" class="send-button" :disabled="disabled || recognizing" :aria-label="recognizing ? '正在识别截图' : '发送问题'" :title="recognizing ? '正在识别截图' : '发送问题'"><svg viewBox="0 0 24 24" aria-hidden="true"><path d="m5 12 13-7-3.5 7L18 17zM14.5 12H5" /></svg></button>
      </div>
    </div>
  </form>
</template>
