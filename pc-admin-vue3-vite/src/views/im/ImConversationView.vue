<template>
  <div>
    <h2 class="page-title">{{ 'IM 消息中心' }}</h2>

    <el-card class="page-card" shadow="never">
      <div class="im-layout">
        <!-- 左侧：会话列表 -->
        <div class="conv-list">
          <div class="conv-header">
            <span>{{ '我的会话' }}</span>
            <el-badge :value="totalUnread" :hidden="!totalUnread" type="danger">
              <el-button link :icon="Refresh" @click="loadConversations" />
            </el-badge>
          </div>
          <el-scrollbar height="480px">
            <div
              v-for="conv in conversations"
              :key="conv.id"
              class="conv-item"
              :class="{ active: conv.id === activeConversationId }"
              @click="selectConversation(conv)"
            >
              <div class="conv-item-main">
                <div class="conv-item-title">
                  <el-tag size="small" :type="conv.conversationType === 'GROUP' ? 'warning' : 'primary'">
                    {{ conv.conversationType === 'GROUP' ? '群聊' : '单聊' }}
                  </el-tag>
                  <span class="title-text">{{ conv.title || '（未命名会话）' }}</span>
                </div>
                <div class="conv-item-preview">{{ conv.lastMessagePreview || '暂无消息' }}</div>
              </div>
              <div class="conv-item-side">
                <span class="conv-item-time">{{ shortTime(conv.lastMessageAt) }}</span>
                <el-badge v-if="conv.unreadCount" :value="conv.unreadCount" type="danger" />
              </div>
            </div>
            <el-empty v-if="!loadingConversations && conversations.length === 0" :description="'暂无会话'" />
          </el-scrollbar>
        </div>

        <el-divider direction="vertical" class="layout-divider" />

        <!-- 右侧：消息区 -->
        <div class="msg-panel">
          <template v-if="activeConversationId">
            <div class="msg-header">
              <span>{{ activeTitle }}</span>
              <el-pagination
                v-model:current-page="msgPage"
                :page-size="msgSize"
                :total="msgTotal"
                layout="prev, pager, next"
                small
                @current-change="loadMessages"
              />
            </div>
            <el-scrollbar ref="msgScrollbar" height="380px" class="msg-scroll">
              <div class="msg-list" v-loading="loadingMessages">
                <div
                  v-for="msg in messages"
                  :key="msg.id"
                  class="msg-row"
                  :class="{ mine: isMine(msg) }"
                >
                  <div class="msg-bubble-wrap">
                    <div class="msg-meta">
                      <span>{{ '发送者' }} #{{ msg.senderId }}</span>
                      <span>{{ formatTime(msg.createdAt) }}</span>
                    </div>
                    <div v-if="isRecalled(msg)" class="msg-recalled">{{ '消息已撤回' }}</div>
                    <div v-else class="msg-bubble">{{ msg.content }}</div>
                    <el-button
                      v-if="isMine(msg) && !isRecalled(msg)"
                      link
                      type="danger"
                      size="small"
                      class="msg-recall"
                      @click="onRecall(msg)"
                    >
                      {{ '撤回' }}
                    </el-button>
                  </div>
                </div>
                <el-empty v-if="!loadingMessages && messages.length === 0" :description="'暂无消息'" />
              </div>
            </el-scrollbar>
            <div class="msg-input">
              <el-input
                v-model="draft"
                type="textarea"
                :rows="2"
                :placeholder="'输入消息，Enter 发送'"
                maxlength="4000"
                show-word-limit
                @keydown.enter.exact.prevent="onSend"
              />
              <el-button type="primary" :loading="sending" @click="onSend">{{ '发送' }}</el-button>
            </div>
          </template>
          <el-empty v-else :description="'请从左侧选择一个会话开始聊天'" class="msg-empty" />
        </div>
      </div>
    </el-card>
  </div>
</template>

<script setup>

import { ref, computed, nextTick, onMounted, onBeforeUnmount } from 'vue'
import { useRoute } from 'vue-router'
import { ElMessage, ElMessageBox } from 'element-plus'
import { Refresh } from '@element-plus/icons-vue'
import {
  listMyConversations,
  listConversationMessages,
  sendMessage,
  recallMessage,
  markConversationRead,
  unreadCount
} from '@/api/im'
import { getProfile } from '@/api/profile'

const route = useRoute()
const loadingConversations = ref(false)
const loadingMessages = ref(false)
const sending = ref(false)
const conversations = ref([])
const messages = ref([])
const activeConversationId = ref(null)
const myUserId = ref(null)
const msgPage = ref(1)
const msgSize = ref(30)
const msgTotal = ref(0)
const draft = ref('')
const msgScrollbar = ref()
let unmounted = false
let recalling = false

const totalUnread = computed(() =>
  conversations.value.reduce((sum, conv) => sum + (conv.unreadCount || 0), 0)
)
const activeTitle = computed(() => {
  const conv = conversations.value.find((c) => c.id === activeConversationId.value)
  return conv ? conv.title || '（未命名会话）' : ''
})

function isMine(msg) {
  return myUserId.value != null && msg.senderId != null
    && String(msg.senderId) === String(myUserId.value)
}
function isRecalled(msg) {
  return msg.status === 'RECALLED' || msg.content == null
}
function formatTime(value) {
  if (!value) return '-'
  return String(value).replace('T', ' ').slice(0, 19)
}
function shortTime(value) {
  if (!value) return ''
  return String(value).replace('T', ' ').slice(5, 16)
}

let conversationSeq = 0
let messageSeq = 0

async function loadMyId() {
  try {
    const profile = await getProfile()
    if (unmounted) return
    myUserId.value = profile?.id ?? null
  } catch {
    if (unmounted) return
    myUserId.value = null
  }
}

async function loadConversations() {
  const seq = ++conversationSeq
  const stale = () => seq !== conversationSeq || unmounted
  loadingConversations.value = true
  try {
    const data = await listMyConversations()
    if (stale()) return
    conversations.value = Array.isArray(data) ? data : []
  } catch (e) {
    // 拦截器已统一提示
  } finally {
    if (!stale()) loadingConversations.value = false
  }
}

async function selectConversation(conv) {
  activeConversationId.value = conv.id
  msgPage.value = 1
  await loadMessages()
  if (unmounted || conv.id !== activeConversationId.value) return
  // 打开会话即标记已读，并同步列表未读数
  try {
    await markConversationRead(conv.id)
    if (unmounted || conv.id !== activeConversationId.value) return
    conv.unreadCount = 0
  } catch {
    // 已读失败不阻断浏览
  }
}

async function loadMessages() {
  // 分页事件会传入页码，因此统一在函数内部递增代次，不接受外部序号参数
  const seq = ++messageSeq
  const convId = activeConversationId.value
  if (!convId) return
  loadingMessages.value = true
  try {
    const data = await listConversationMessages(convId, {
      page: msgPage.value,
      size: msgSize.value
    })
    if (unmounted || seq !== messageSeq || convId !== activeConversationId.value) return
    messages.value = data.records || []
    msgTotal.value = data.total ?? 0
    await nextTick()
    // 消息按时间正序，滚动到底部展示最新
    msgScrollbar.value?.setScrollTop(999999)
  } finally {
    if (!unmounted && seq === messageSeq) loadingMessages.value = false
  }
}

async function onSend() {
  // Enter 键不受按钮 loading 限制，需显式防重避免连按重复发送
  if (sending.value || unmounted) return
  const content = draft.value.trim()
  if (!content) return
  sending.value = true
  try {
    await sendMessage({ conversationId: activeConversationId.value, content, msgType: 'TEXT' })
    if (unmounted) return
    draft.value = ''
    await loadMessages()
    await loadConversations()
  } catch (e) {
    // 响应拦截器已统一提示业务错误
  } finally {
    sending.value = false
  }
}

async function onRecall(msg) {
  if (recalling || unmounted) return
  const confirmed = await ElMessageBox.confirm('确认撤回这条消息吗？', '提示', {
    type: 'warning',
    confirmButtonText: '确认',
    cancelButtonText: '取消'
  }).catch(() => false)
  // 确认弹窗返回后复核卸载状态与在途锁，避免重复撤回或销毁后发请求
  if (!confirmed || recalling || unmounted) return
  recalling = true
  try {
    await recallMessage(msg.id)
    if (unmounted) return
    ElMessage.success('已撤回')
    await loadMessages()
  } catch (e) {
    // 拦截器已统一提示
  } finally {
    recalling = false
  }
}

onMounted(async () => {
  await Promise.all([loadMyId(), loadConversations()])
  if (unmounted) return
  // 支持从会话管理页跳转定位：/im/message?conversationId=x
  // 会话 ID 为 18 位雪花 ID，必须以字符串比较，避免 Number() 舍入后错配或找不到
  const targetId = typeof route.query.conversationId === 'string'
    ? route.query.conversationId.trim()
    : ''
  if (targetId) {
    const conv = conversations.value.find((c) => String(c.id) === targetId)
    if (conv) await selectConversation(conv)
  }
  if (unmounted) return
  // 顶部总未读（失败静默，不影响主流程）
  unreadCount().catch(() => {})
})

onBeforeUnmount(() => {
  unmounted = true
  conversationSeq++
  messageSeq++
})
</script>

<style scoped>
.im-layout {
  display: flex;
  min-height: 520px;
}
.conv-list {
  width: 320px;
  flex-shrink: 0;
}
.conv-header {
  display: flex;
  justify-content: space-between;
  align-items: center;
  font-weight: 600;
  margin-bottom: 8px;
}
.conv-item {
  display: flex;
  justify-content: space-between;
  padding: 10px 12px;
  border-radius: 6px;
  cursor: pointer;
  transition: background 0.2s;
}
.conv-item:hover {
  background: var(--el-fill-color-light);
}
.conv-item.active {
  background: var(--el-color-primary-light-9);
}
.conv-item-title {
  display: flex;
  align-items: center;
  gap: 6px;
  margin-bottom: 4px;
}
.title-text {
  font-weight: 500;
}
.conv-item-preview {
  color: var(--el-text-color-secondary);
  font-size: 12px;
  max-width: 180px;
  overflow: hidden;
  text-overflow: ellipsis;
  white-space: nowrap;
}
.conv-item-side {
  display: flex;
  flex-direction: column;
  align-items: flex-end;
  gap: 6px;
  flex-shrink: 0;
}
.conv-item-time {
  color: var(--el-text-color-secondary);
  font-size: 11px;
}
.layout-divider {
  height: auto;
  margin: 0 16px;
}
.msg-panel {
  flex: 1;
  display: flex;
  flex-direction: column;
  min-width: 0;
}
.msg-header {
  display: flex;
  justify-content: space-between;
  align-items: center;
  font-weight: 600;
  margin-bottom: 8px;
}
.msg-list {
  padding: 8px 12px;
}
.msg-row {
  display: flex;
  margin-bottom: 14px;
}
.msg-row.mine {
  justify-content: flex-end;
}
.msg-bubble-wrap {
  max-width: 70%;
}
.msg-meta {
  display: flex;
  gap: 10px;
  color: var(--el-text-color-secondary);
  font-size: 11px;
  margin-bottom: 4px;
}
.msg-row.mine .msg-meta {
  justify-content: flex-end;
}
.msg-bubble {
  background: var(--el-fill-color);
  border-radius: 8px;
  padding: 8px 12px;
  line-height: 1.6;
  white-space: pre-wrap;
  word-break: break-word;
}
.msg-row.mine .msg-bubble {
  background: var(--el-color-primary-light-9);
  color: var(--el-color-primary);
}
.msg-recalled {
  color: var(--el-text-color-placeholder);
  font-style: italic;
  font-size: 12px;
}
.msg-recall {
  margin-top: 2px;
}
.msg-row.mine .msg-recall {
  display: flex;
  justify-content: flex-end;
}
.msg-input {
  display: flex;
  gap: 10px;
  align-items: flex-end;
  margin-top: 10px;
}
.msg-empty {
  margin: auto;
}
</style>
