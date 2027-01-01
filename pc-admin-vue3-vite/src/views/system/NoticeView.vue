<template>
  <div>
    <h2 class="page-title">{{ '消息中心' }}</h2>

    <el-tabs v-model="activeTab" class="notice-tabs">
      <el-tab-pane name="announcement">
        <template #label>
          <span class="tab-label">
            <el-icon><Bell /></el-icon>{{ '系统公告' }}<el-badge v-if="unreadAnnouncements > 0" :value="unreadAnnouncements" type="danger" class="tab-badge" />
          </span>
        </template>
        <AnnouncementView embedded />
      </el-tab-pane>

      <el-tab-pane name="message">
        <template #label>
          <span class="tab-label">
            <el-icon><ChatDotRound /></el-icon>{{ '站内信' }}<el-badge v-if="unread > 0" :value="unread" type="danger" class="tab-badge" />
          </span>
        </template>
        <StationMessageView embedded />
      </el-tab-pane>
    </el-tabs>
  </div>
</template>

<script setup>

import { ref, watch, onMounted, onUnmounted } from 'vue'
import { useRoute, useRouter } from 'vue-router'
import AnnouncementView from './AnnouncementView.vue'
import StationMessageView from './StationMessageView.vue'
import { getUnreadCount } from '@/api/message'
import { myUnreadAnnouncements } from '@/api/announcement'

const route = useRoute()
const router = useRouter()

// 支持 /system/notice?tab=message 直达站内信（顶部铃铛点击也走这里）
const activeTab = ref(route.query.tab === 'message' ? 'message' : 'announcement')

// 反向同步：组件复用（如顶栏铃铛 push ?tab=message）时 setup 不会重跑，
// 仅靠初始值无法切换页签，故监听 query 回填 activeTab。
// 与下方 activeTab → query 的 watch 不会形成循环：两侧值一致时不再 replace。
watch(
  () => route.query.tab,
  (tab) => {
    const next = tab === 'message' ? 'message' : 'announcement'
    if (activeTab.value !== next) activeTab.value = next
  }
)

watch(activeTab, (val) => {
  if (route.query.tab !== val) {
    router.replace({ path: '/system/notice', query: { ...route.query, tab: val === 'announcement' ? undefined : val } })
  }
})

const unread = ref(0)
const unreadAnnouncements = ref(0)
let timer = null
// 请求代次屏障：focus 事件与 60s 轮询可能交叠，旧响应不得覆盖新角标
let unreadSeq = 0
let announcementSeq = 0

async function loadUnread() {
  const seq = ++unreadSeq
  try {
    const res = await getUnreadCount()
    if (seq !== unreadSeq) return
    unread.value = res?.data?.unread ?? res?.unread ?? 0
  } catch (e) {
    // 顶栏轮询失败不打扰用户，仅保留上一次计数
  }
}

// 未读公告数（V40 回执中心）：我的未读 = 当前有效公告 − 我已读（反连接，服务端推导）
async function loadUnreadAnnouncements() {
  const seq = ++announcementSeq
  try {
    const res = await myUnreadAnnouncements({ page: 1, size: 1 })
    if (seq !== announcementSeq) return
    unreadAnnouncements.value = res?.total ?? res?.data?.total ?? 0
  } catch (e) {
    // 失败保留上一次计数（如权限差异导致 403 时角标保持 0）
  }
}

function onFocus() {
  loadUnread()
  loadUnreadAnnouncements()
}

onMounted(() => {
  loadUnread()
  loadUnreadAnnouncements()
  // 与顶栏铃铛共享同一份未读数：回到页面时刷新，并每 60 秒兜底轮询
  window.addEventListener('focus', onFocus)
  timer = setInterval(() => {
    loadUnread()
    loadUnreadAnnouncements()
  }, 60000)
})

onUnmounted(() => {
  unreadSeq++
  announcementSeq++
  window.removeEventListener('focus', onFocus)
  if (timer) clearInterval(timer)
})
</script>

<style scoped>
.notice-tabs :deep(.el-tabs__header) {
  margin-bottom: 12px;
}
.tab-label {
  display: inline-flex;
  align-items: center;
  gap: 4px;
}
.tab-badge {
  margin-left: 2px;
}
</style>
