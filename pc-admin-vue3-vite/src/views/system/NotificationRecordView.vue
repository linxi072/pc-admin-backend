<template>
  <div>
    <h2 class="page-title">
      {{ '通知记录' }}
    </h2>

    <el-card
      class="page-card"
      shadow="never"
    >
      <!-- 筛选工具栏 -->
      <div class="toolbar">
        <div class="toolbar-filters">
          <div class="filter-group">
            <span class="filter-label">{{ '渠道' }}</span>
            <el-select
              v-model="query.channel"
              :placeholder="'全部'"
              clearable
              style="width: 140px"
            >
              <el-option
                :label="'站内信'"
                value="IN_APP"
              />
              <el-option
                label="Webhook"
                value="WEBHOOK"
              />
              <el-option
                label="WebSocket"
                value="WEBSOCKET"
              />
              <el-option
                :label="'邮件'"
                value="EMAIL"
              />
              <el-option
                :label="'短信'"
                value="SMS"
              />
              <el-option
                :label="'企业微信机器人'"
                value="WECOM"
              />
              <el-option
                :label="'钉钉机器人'"
                value="DINGTALK"
              />
            </el-select>
          </div>
          <div class="filter-group">
            <span class="filter-label">{{ '结果' }}</span>
            <el-select
              v-model="query.status"
              :placeholder="'全部'"
              clearable
              style="width: 120px"
            >
              <el-option
                :label="'成功'"
                value="SUCCESS"
              />
              <el-option
                :label="'失败'"
                value="FAILED"
              />
              <el-option
                :label="'已跳过'"
                value="SKIPPED"
              />
              <el-option
                :label="'聚合中'"
                value="DIGEST_PENDING"
              />
            </el-select>
          </div>
          <div class="filter-group">
            <span class="filter-label">{{ '时间范围' }}</span>
            <el-date-picker
              v-model="dateRange"
              type="datetimerange"
              :range-separator="'至'"
              :start-placeholder="'开始时间'"
              :end-placeholder="'结束时间'"
              value-format="YYYY-MM-DDTHH:mm:ss"
              :default-time="[new Date(2000, 0, 1, 0, 0, 0), new Date(2000, 0, 1, 23, 59, 59)]"
              style="width: 360px"
            />
          </div>
          <div class="filter-group">
            <span class="filter-label">{{ '关键字' }}</span>
            <el-input
              v-model="query.keyword"
              :placeholder="'渠道/模板/摘要/失败原因/traceId/操作人'"
              clearable
              style="width: 260px"
              @keyup.enter="onSearch"
            />
          </div>
        </div>
        <div class="toolbar-actions">
          <div class="action-buttons">
            <el-button
              type="primary"
              :icon="Search"
              @click="onSearch"
            >
              {{ '查询' }}
            </el-button>
            <el-button
              :icon="RefreshLeft"
              @click="resetQuery"
            >
              {{ '重置' }}
            </el-button>
            <el-button
              :icon="Download"
              @click="onExportCsv"
            >
              {{ '导出当前页 CSV' }}
            </el-button>
          </div>
        </div>
      </div>

      <!-- 统计摘要（随筛选联动） -->
      <el-row
        :gutter="16"
        class="summary-row"
      >
        <el-col :span="4">
          <div class="stat-card">
            <div class="stat-num">
              {{ summary.total ?? '--' }}
            </div>
            <div class="stat-label">
              {{ '总记录' }}
            </div>
          </div>
        </el-col>
        <el-col :span="4">
          <div class="stat-card">
            <div class="stat-num stat-ok">
              {{ summary.success ?? '--' }}
            </div>
            <div class="stat-label">
              {{ '成功' }}
            </div>
          </div>
        </el-col>
        <el-col :span="4">
          <div class="stat-card">
            <div class="stat-num stat-danger">
              {{ summary.failure ?? '--' }}
            </div>
            <div class="stat-label">
              {{ '失败' }}
            </div>
          </div>
        </el-col>
        <el-col :span="4">
          <div class="stat-card">
            <div class="stat-num stat-warning">
              {{ summary.skipped ?? '--' }}
            </div>
            <div class="stat-label">
              {{ '已跳过' }}
            </div>
          </div>
        </el-col>
        <el-col :span="4">
          <div class="stat-card">
            <div class="stat-num stat-info">
              {{ summary.digestPending ?? '--' }}
            </div>
            <div class="stat-label">
              {{ '聚合中' }}
            </div>
          </div>
        </el-col>
        <el-col :span="4">
          <div class="stat-card">
            <div class="stat-num">
              {{ fmtPct(summary.failureRate) }}
            </div>
            <div class="stat-label">
              {{ '失败率' }}
            </div>
          </div>
        </el-col>
        <el-col :span="8">
          <div class="stat-card">
            <div class="stat-num stat-time">
              {{ fmtTime(summary.lastSentAt) }}
            </div>
            <div class="stat-label">
              {{ '最近发送' }}
            </div>
          </div>
        </el-col>
      </el-row>

      <!-- 明细表格 -->
      <el-table
        v-loading="loading"
        :data="rows"
        border
        stripe
        @sort-change="onSortChange"
      >
        <el-table-column
          prop="sentAt"
          :label="'时间'"
          width="180"
          sortable="custom"
        />
        <el-table-column
          :label="'渠道'"
          width="110"
        >
          <template #default="{ row }">
            <el-tag
              :type="channelTagType(row.channel)"
              size="small"
              effect="light"
            >
              {{ channelLabel(row.channel) }}
            </el-tag>
          </template>
        </el-table-column>
        <el-table-column
          prop="templateCode"
          :label="'来源模板'"
          width="150"
          sortable="custom"
          show-overflow-tooltip
        >
          <template #default="{ row }">
            <span v-if="row.templateCode">{{ row.templateCode }}</span>
            <span
              v-else
              class="muted"
            >{{ '直发' }}</span>
          </template>
        </el-table-column>
        <el-table-column
          prop="titleSummary"
          :label="'标题摘要'"
          min-width="160"
          show-overflow-tooltip
        />
        <el-table-column
          prop="contentSummary"
          :label="'内容摘要'"
          min-width="220"
          show-overflow-tooltip
        />
        <el-table-column
          prop="receiverSummary"
          :label="'接收方（掩码）'"
          min-width="200"
          show-overflow-tooltip
        />
        <el-table-column
          prop="receiverCount"
          :label="'目标数'"
          width="90"
          sortable="custom"
        />
        <el-table-column
          prop="delivered"
          :label="'投递数'"
          width="90"
        />
        <el-table-column
          :label="'结果'"
          width="100"
        >
          <template #default="{ row }">
            <el-tag
              :type="statusTagType(row.status)"
              size="small"
            >
              {{ statusLabel(row.status) }}
            </el-tag>
          </template>
        </el-table-column>
        <el-table-column
          prop="errorMessage"
          :label="'失败/跳过原因'"
          min-width="160"
          show-overflow-tooltip
        >
          <template #default="{ row }">
            <span
              v-if="row.errorMessage"
              :class="row.status === 'SKIPPED' ? 'skip-text' : 'error-text'"
            >{{ row.errorMessage }}</span>
            <span
              v-else
              class="muted"
            >--</span>
          </template>
        </el-table-column>
        <el-table-column
          prop="operatorName"
          :label="'操作人'"
          width="120"
          sortable="custom"
        >
          <template #default="{ row }">
            <span v-if="row.operatorName">{{ row.operatorName }}</span>
            <span
              v-else
              class="muted"
            >{{ '系统' }}</span>
          </template>
        </el-table-column>
        <el-table-column
          label="TraceId"
          width="150"
        >
          <template #default="{ row }">
            <el-link
              v-if="row.traceId"
              type="primary"
              :underline="false"
              @click="openTrace(row.traceId)"
            >
              {{ row.traceId }}
            </el-link>
            <span
              v-else
              class="muted"
            >--</span>
          </template>
        </el-table-column>
      </el-table>

      <div class="pager">
        <el-pagination
          v-model:current-page="query.page"
          v-model:page-size="query.size"
          :total="total"
          :page-sizes="[10, 20, 50]"
          layout="total, sizes, prev, pager, next, jumper"
          @current-change="load"
          @size-change="onSizeChange"
        />
      </div>
      <div class="hint">
        {{ '默认查询最近 7 天记录；覆盖 IN_APP/WEBHOOK/WEBSOCKET/EMAIL/SMS 全渠道的每次投递尝试（含被拒、失败与跳过），标题/正文为摘要、接收方已掩码；短信网关对账请到「短信记录」页；「来源模板」为 M11 按模板发送回填，直发为空；「已跳过」为 M13 通知偏好生效——定向接收者全部退订该类型，非故障、不计入失败率；「聚合中」为 M17 聚合摘要生效——命中类型的定向消息已合并进摘要队列等待阈值/限时合并投递，属独立生命周期态、不计入失败率，且原消息不单独投递。' }}
      </div>
    </el-card>

    <!-- TraceId 操作链路抽屉：与操作日志页同口径，展示同一请求的操作序列 -->
    <el-drawer
      v-model="traceVisible"
      :title="`操作链路 · ${activeTraceId}`"
      size="480px"
    >
      <el-table
        v-loading="traceLoading"
        :data="traceRows"
        border
        stripe
        size="small"
      >
        <el-table-column
          prop="occurredAt"
          :label="'时间'"
          width="170"
        />
        <el-table-column
          prop="moduleCode"
          :label="'模块'"
          width="90"
        />
        <el-table-column
          prop="operationName"
          :label="'操作'"
          min-width="140"
          show-overflow-tooltip
        />
        <el-table-column
          prop="resultCode"
          :label="'错误码'"
          width="110"
        >
          <template #default="{ row }">
            <el-tag
              v-if="row.resultCode"
              type="danger"
              size="small"
            >
              {{ row.resultCode }}
            </el-tag>
            <span
              v-else
              class="muted"
            >--</span>
          </template>
        </el-table-column>
      </el-table>
      <div
        v-if="!traceLoading && traceRows.length === 0"
        class="muted trace-empty"
      >
        {{ '该链路暂无审计操作记录' }}
      </div>
    </el-drawer>
  </div>
</template>

<script setup>

import { ref, reactive, onMounted } from 'vue'
import { ElMessage } from 'element-plus'
import { Search, RefreshLeft, Download } from '@element-plus/icons-vue'
import { pageNotificationRecords, notificationRecordSummary } from '@/api/notificationRecord'
import { auditLogTrace } from '@/api/audit'
import { toCsv, downloadCsv } from '@/utils/csv'

const loading = ref(false)
const rows = ref([])
const total = ref(0)
const summary = ref({})
// TraceId 操作链路抽屉
const traceVisible = ref(false)
const traceLoading = ref(false)
const traceRows = ref([])
const activeTraceId = ref('')
const dateRange = ref([])
const query = reactive({
  page: 1,
  size: 10, // 默认每页条数统一为 10
  channel: '',
  status: '',
  keyword: '',
  startTime: '',
  endTime: '',
  sortField: '',
  sortDirection: ''
})

/** 渠道展示名与标签色调（与后端 Channel 枚举一一对应）。 */
const CHANNEL_META = {
  IN_APP: { label: '站内信', type: 'primary' },
  WEBHOOK: { label: 'Webhook', type: 'warning' },
  WEBSOCKET: { label: 'WebSocket', type: 'success' },
  EMAIL: { label: '邮件', type: 'info' },
  SMS: { label: '短信', type: 'danger' },
  WECOM: { label: '企业微信机器人', type: 'success' },
  DINGTALK: { label: '钉钉机器人', type: 'primary' }
}
const channelLabel = (c) => (CHANNEL_META[c] ? CHANNEL_META[c].label : c || '--')
const channelTagType = (c) => (CHANNEL_META[c] ? CHANNEL_META[c].type : 'info')

/** 结果四态（M13 起支持 SKIPPED：定向接收者全部退订，非故障不计入失败；
 *  M17 起支持 DIGEST_PENDING：消息进入聚合摘要队列等待合并投递，属独立生命周期态、不计失败）。 */
const STATUS_META = {
  SUCCESS: { label: '成功', type: 'success' },
  FAILED: { label: '失败', type: 'danger' },
  SKIPPED: { label: '已跳过', type: 'warning' },
  DIGEST_PENDING: { label: '聚合中', type: 'info' }
}
const statusLabel = (s) => (STATUS_META[s] ? STATUS_META[s].label : s || '--')
const statusTagType = (s) => (STATUS_META[s] ? STATUS_META[s].type : 'info')

/** 统一把时间范围与筛选条件映射为查询参数（空值一律 undefined，不传空串）。 */
function buildParams() {
  const params = {
    page: query.page,
    size: query.size,
    channel: query.channel || undefined,
    status: query.status || undefined,
    keyword: query.keyword || undefined,
    sortField: query.sortField || undefined,
    sortDirection: query.sortDirection || undefined
  }
  if (dateRange.value && dateRange.value.length === 2) {
    params.startTime = dateRange.value[0]
    params.endTime = dateRange.value[1]
  }
  return params
}

async function load() {
  loading.value = true
  try {
    const [page, sum] = await Promise.all([
      pageNotificationRecords(buildParams()),
      notificationRecordSummary(buildParams())
    ])
    rows.value = page.records || []
    total.value = page.total || 0
    summary.value = sum || {}
  } finally {
    loading.value = false
  }
}

function onSearch() {
  query.page = 1
  load()
}

/** 每页条数变化后回到第一页。 */
function onSizeChange(size) {
  query.size = size
  query.page = 1
  load()
}

function resetQuery() {
  query.channel = ''
  query.status = ''
  query.keyword = ''
  query.sortField = ''
  query.sortDirection = ''
  query.page = 1
  dateRange.value = []
  load()
}

/** 表头排序：走服务端白名单（sentAt/channel/templateCode/receiverCount/status/operatorName），不拼 SQL。 */
function onSortChange({ prop, order }) {
  query.sortField = order ? prop : ''
  query.sortDirection = order ? (order === 'ascending' ? 'ASC' : 'DESC') : ''
  query.page = 1
  load()
}

const fmtPct = (v) => {
  if (v === null || v === undefined) return '--'
  return `${(Number(v) * 100).toFixed(2)}%`
}
const fmtTime = (v) => (v ? String(v).replace('T', ' ').slice(0, 19) : '--')

/** 导出当前页为 CSV：仅导出已加载的明细，不触发后端请求；渠道/结果用可读标签。 */
const exportColumns = [
  { label: '时间', get: (r) => r.sentAt },
  { label: '渠道', get: (r) => channelLabel(r.channel) },
  { label: '来源模板', get: (r) => r.templateCode },
  { label: '标题摘要', get: (r) => r.titleSummary },
  { label: '内容摘要', get: (r) => r.contentSummary },
  { label: '接收方（掩码）', get: (r) => r.receiverSummary },
  { label: '目标数', get: (r) => r.receiverCount },
  { label: '投递数', get: (r) => r.delivered },
  { label: '结果', get: (r) => statusLabel(r.status) },
  { label: '失败/跳过原因', get: (r) => r.errorMessage },
  { label: '操作人', get: (r) => r.operatorName },
  { label: 'TraceId', get: (r) => r.traceId }
]
function onExportCsv() {
  if (!rows.value.length) {
    ElMessage.warning('当前页无数据可导出')
    return
  }
  const headers = exportColumns.map((c) => c.label)
  const data = rows.value.map((r) => exportColumns.map((c) => c.get(r)))
  downloadCsv(`notification-record-${new Date().toISOString().slice(0, 10)}.csv`, toCsv(headers, data))
  ElMessage.success(`已导出 ${data.length} 行`)
}

/** 点击 TraceId 查看同一请求的操作链路（与操作日志页同口径）。 */
async function openTrace(traceId) {
  if (!traceId) return
  activeTraceId.value = traceId
  traceVisible.value = true
  traceLoading.value = true
  traceRows.value = []
  try {
    traceRows.value = (await auditLogTrace(traceId)) || []
  } catch {
    // 错误提示由 http 响应拦截器统一处理
  } finally {
    traceLoading.value = false
  }
}

onMounted(load)
</script>

<style scoped>
.summary-row {
  margin-bottom: 12px;
}
.stat-card {
  border: 1px solid #ebeef5;
  border-radius: 6px;
  padding: 12px;
  text-align: center;
}
.stat-num {
  font-size: 20px;
  font-weight: 600;
  color: var(--text);
}
.stat-ok { color: #67c23a; }
.stat-danger { color: #f56c6c; }
.stat-warning { color: #e6a23c; }
.stat-info { color: #909399; }
.stat-time { font-size: 15px; line-height: 26px; }
.stat-label {
  font-size: 12px;
  color: #909399;
  margin-top: 4px;
}
.muted { color: #c0c4cc; }
.error-text { color: #f56c6c; }
.skip-text { color: #e6a23c; }
.trace-empty { font-size: 12px; text-align: center; padding: 16px 0; }
.hint {
  font-size: 12px;
  color: #a8abb2;
  margin-top: 8px;
}
</style>
