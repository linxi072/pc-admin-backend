<template>
  <div>
    <h2 class="page-title">{{ 'IM 会话管理' }}</h2>

    <el-card class="page-card" shadow="never">
      <div class="toolbar">
        <div class="filters">
          <el-input
            v-model="keyword"
            :placeholder="'按会话标题/最近消息搜索'"
            clearable
            style="width: 220px"
            @keyup.enter="onSearch"
          >
            <template #prefix><el-icon><Search /></el-icon></template>
          </el-input>
          <el-select v-model="filterType" :placeholder="'会话类型'" clearable style="width: 140px">
            <el-option :label="'单聊'" value="P2P" />
            <el-option :label="'群聊'" value="GROUP" />
          </el-select>
          <el-button type="primary" :icon="Search" @click="onSearch">{{ '搜索' }}</el-button>
        </div>
        <div class="actions">
          <el-button type="primary" :icon="Plus" @click="openCreate">{{ '创建会话' }}</el-button>
          <el-button :icon="Refresh" @click="load">{{ '刷新' }}</el-button>
        </div>
      </div>

      <el-table :data="rows" v-loading="loading" border stripe>
        <el-table-column prop="id" label="ID" width="90" />
        <el-table-column :label="'类型'" width="100" align="center">
          <template #default="{ row }">
            <el-tag :type="row.conversationType === 'GROUP' ? 'warning' : 'primary'">
              {{ row.conversationType === 'GROUP' ? '群聊' : '单聊' }}
            </el-tag>
          </template>
        </el-table-column>
        <el-table-column prop="title" :label="'会话标题'" min-width="160" show-overflow-tooltip>
          <template #default="{ row }">{{ row.title || '（未命名会话）' }}</template>
        </el-table-column>
        <el-table-column prop="memberCount" :label="'成员数'" width="90" align="center" />
        <el-table-column prop="unreadCount" :label="'未读'" width="90" align="center">
          <template #default="{ row }">
            <el-badge :value="row.unreadCount" :hidden="!row.unreadCount" type="danger">
              <span>{{ row.unreadCount ?? 0 }}</span>
            </el-badge>
          </template>
        </el-table-column>
        <el-table-column prop="lastMessagePreview" :label="'最近消息'" min-width="200" show-overflow-tooltip />
        <el-table-column prop="lastMessageAt" :label="'最近消息时间'" width="170">
          <template #default="{ row }">{{ formatTime(row.lastMessageAt) }}</template>
        </el-table-column>
        <el-table-column :label="'操作'" width="270" align="center" fixed="right">
          <template #default="{ row }">
            <el-button link type="primary" :icon="ChatDotRound" @click="goMessage(row)">{{ '发消息' }}</el-button>
            <el-button link type="primary" :icon="Plus" @click="openAddMember(row)">{{ '加成员' }}</el-button>
            <el-button link type="warning" @click="onQuit(row)">{{ '退出' }}</el-button>
            <el-button link type="danger" :icon="Delete" @click="onDelete(row)">{{ '删除' }}</el-button>
          </template>
        </el-table-column>
      </el-table>
    </el-card>

    <!-- 创建会话弹窗 -->
    <el-dialog v-model="createVisible" :title="'创建会话'" width="520px" destroy-on-close>
      <el-form :model="createForm" :rules="createRules" ref="createFormRef" label-width="90px">
        <el-form-item :label="'类型'" prop="conversationType">
          <el-radio-group v-model="createForm.conversationType">
            <el-radio value="P2P">{{ '单聊' }}</el-radio>
            <el-radio value="GROUP">{{ '群聊' }}</el-radio>
          </el-radio-group>
        </el-form-item>
        <el-form-item :label="'会话标题'" prop="title">
          <el-input v-model="createForm.title" :placeholder="'请输入会话标题'" maxlength="255" />
        </el-form-item>
        <el-form-item :label="'对方成员'" prop="memberIds">
          <el-input
            v-model="memberIdsText"
            type="textarea"
            :rows="2"
            :placeholder="'输入用户 ID，逗号分隔（单聊仅 1 人，群聊至少 1 人）'"
          />
        </el-form-item>
      </el-form>
      <template #footer>
        <el-button @click="createVisible = false">{{ '取消' }}</el-button>
        <el-button type="primary" :loading="submitting" @click="onCreateSubmit">{{ '确认' }}</el-button>
      </template>
    </el-dialog>

    <!-- 添加成员弹窗 -->
    <el-dialog v-model="addMemberVisible" :title="'加成员'" width="420px" destroy-on-close>
      <el-form :model="addMemberForm" :rules="addMemberRules" ref="addMemberFormRef" label-width="90px">
        <el-form-item :label="'成员 ID'" prop="userId">
          <el-input v-model="addMemberForm.userId" :placeholder="'请输入十进制成员用户 ID'" />
        </el-form-item>
      </el-form>
      <template #footer>
        <el-button @click="addMemberVisible = false">{{ '取消' }}</el-button>
        <el-button type="primary" :loading="submitting" @click="onAddMemberSubmit">{{ '确认' }}</el-button>
      </template>
    </el-dialog>
  </div>
</template>

<script setup>

import { ref, reactive, computed, onMounted, onBeforeUnmount } from 'vue'
import { useRouter } from 'vue-router'
import { ElMessage, ElMessageBox } from 'element-plus'
import { Search, Plus, Refresh, Delete, ChatDotRound } from '@element-plus/icons-vue'
import {
  listMyConversations,
  createConversation,
  addMember,
  quitConversation,
  deleteConversation
} from '@/api/im'
import { validateOrWarn } from '@/utils/validate'
import { logError } from '@/utils/logger'

const router = useRouter()
const loading = ref(false)
const submitting = ref(false)
const keyword = ref('')
const filterType = ref('')
const allRows = ref([])
const createVisible = ref(false)
const addMemberVisible = ref(false)
const createFormRef = ref()
const addMemberFormRef = ref()

const createForm = reactive({
  conversationType: 'P2P',
  title: '',
  memberIds: []
})
const memberIdsText = ref('')

// 成员 ID 以十进制字符串透传，避免 18 位雪花 ID 经 Number 舍入失真
const addMemberForm = reactive({ conversationId: null, userId: '' })

const createRules = {
  conversationType: [{ required: true, message: '请选择会话类型', trigger: 'change' }],
  title: [{ required: true, message: '请输入会话标题', trigger: 'blur' }]
}
const addMemberRules = {
  userId: [
    { required: true, message: '请输入成员用户 ID', trigger: 'blur' },
    { pattern: /^[1-9]\d*$/, message: '请输入合法的十进制用户 ID', trigger: 'blur' }
  ]
}

// 关键字 + 类型过滤（前端过滤，/my 返回全量会话）
const rows = computed(() =>
  allRows.value.filter((row) => {
    if (filterType.value && row.conversationType !== filterType.value) return false
    const kw = keyword.value.trim().toLowerCase()
    if (!kw) return true
    return (
      (row.title || '').toLowerCase().includes(kw) ||
      (row.lastMessagePreview || '').toLowerCase().includes(kw)
    )
  })
)

function formatTime(value) {
  if (!value) return '-'
  return String(value).replace('T', ' ').slice(0, 19)
}

let loadSeq = 0
let acting = ''
let unmounted = false

async function load() {
  if (unmounted) return
  const seq = ++loadSeq
  const stale = () => seq !== loadSeq || unmounted
  loading.value = true
  try {
    const data = await listMyConversations()
    if (stale()) return
    allRows.value = Array.isArray(data) ? data : []
  } catch (e) {
    if (!stale()) logError('[ConversationView] load failed', e)
  } finally {
    if (!stale()) loading.value = false
  }
}

function onSearch() {
  // rows 为 computed 前端过滤，输入变化即自动重算，无需重新请求
}

function openCreate() {
  createForm.conversationType = 'P2P'
  createForm.title = ''
  createForm.memberIds = []
  memberIdsText.value = ''
  createVisible.value = true
}

/** 成员 ID 以十进制字符串透传，避免 18 位雪花 ID 经 Number() 舍入失真。 */
function parseMemberIds(text) {
  const ids = String(text || '')
    .split(/[,，\s]+/)
    .map((s) => s.trim())
    .filter((s) => /^[1-9]\d*$/.test(s))
  return Array.from(new Set(ids))
}

async function onCreateSubmit() {
  if (submitting.value || acting || unmounted) return
  if (!(await validateOrWarn(createFormRef.value))) return
  if (submitting.value || acting || unmounted) return
  const memberIds = parseMemberIds(memberIdsText.value)
  if (memberIds.length === 0) {
    ElMessage.warning('请至少输入一个成员 ID')
    return
  }
  if (createForm.conversationType === 'P2P' && memberIds.length !== 1) {
    ElMessage.warning('单聊仅允许 1 名对方成员')
    return
  }
  const payload = {
    conversationType: createForm.conversationType,
    title: createForm.title,
    memberIds
  }
  submitting.value = true
  try {
    await createConversation(payload)
    if (unmounted) return
    ElMessage.success('创建成功')
    createVisible.value = false
    await load()
  } catch {
    /* 拦截器已统一提示，保持弹窗便于修正 */
  } finally {
    submitting.value = false
  }
}

function goMessage(row) {
  router.push({ path: '/im/message', query: { conversationId: row.id } })
}

function openAddMember(row) {
  addMemberForm.conversationId = row.id
  addMemberForm.userId = ''
  addMemberVisible.value = true
}

async function onAddMemberSubmit() {
  if (submitting.value || acting || unmounted) return
  if (!(await validateOrWarn(addMemberFormRef.value))) return
  if (submitting.value || acting || unmounted) return
  const conversationId = addMemberForm.conversationId
  const userId = String(addMemberForm.userId).trim()
  submitting.value = true
  try {
    await addMember(conversationId, userId)
    if (unmounted) return
    ElMessage.success('成员已添加')
    addMemberVisible.value = false
    await load()
  } catch {
    /* 拦截器已统一提示，保持弹窗便于修正 */
  } finally {
    submitting.value = false
  }
}

async function onQuit(row) {
  if (acting || submitting.value || unmounted) return
  const id = row.id
  const key = 'quit:' + id
  acting = key
  try {
    const confirmed = await ElMessageBox.confirm('确认退出该会话吗？退出后将不再接收该会话消息。', '警告', {
      type: 'warning',
      confirmButtonText: '确认',
      cancelButtonText: '取消'
    }).catch(() => false)
    if (!confirmed || unmounted || acting !== key || submitting.value) return
    await quitConversation(id)
    if (unmounted) return
    ElMessage.success('已退出会话')
    await load()
  } catch {
    /* 拦截器已统一提示 */
  } finally {
    if (acting === key) acting = ''
  }
}

async function onDelete(row) {
  if (acting || submitting.value || unmounted) return
  const id = row.id
  const key = 'delete:' + id
  acting = key
  try {
    const confirmed = await ElMessageBox.confirm('确认删除该会话吗？仅群主可删除，删除后成员不可见。', '警告', {
      type: 'warning',
      confirmButtonText: '确认',
      cancelButtonText: '取消'
    }).catch(() => false)
    if (!confirmed || unmounted || acting !== key || submitting.value) return
    await deleteConversation(id)
    if (unmounted) return
    ElMessage.success('删除成功')
    await load()
  } catch {
    /* 拦截器已统一提示（如非群主无权删除） */
  } finally {
    if (acting === key) acting = ''
  }
}

onMounted(load)
onBeforeUnmount(() => {
  unmounted = true
  loadSeq++
})
</script>

<style scoped>
.toolbar {
  display: flex;
  justify-content: space-between;
  align-items: center;
  margin-bottom: 14px;
}
.filters {
  display: flex;
  align-items: center;
  gap: 10px;
}
</style>
