<template>
  <div>
    <h2 class="page-title">{{ '模板中心' }}</h2>

    <el-tabs v-model="activeTab" class="tpl-tabs">
      <!-- ============ 导出模板 ============ -->
      <el-tab-pane name="export" :label="'导出模板'">
        <el-card class="page-card" shadow="never">
          <template #header>
            <span class="card-title">{{ '导出模板' }}</span>
          </template>

          <!-- 文件管理列表导出：附筛选条件 -->
          <div v-if="filesTemplate" class="filter-bar">
            <span class="filter-label">{{ '来源功能模块' }}</span>
            <el-select v-model="query.sourceModule" :placeholder="'全部'" clearable filterable style="width: 180px">
              <el-option
                v-for="opt in sourceModuleOptions"
                :key="opt.value"
                :label="opt.label"
                :value="opt.value"
              />
            </el-select>
            <span class="filter-label">{{ '上传人' }}</span>
            <el-input
              v-model="query.uploaderName"
              :placeholder="'上传人（模糊）'"
              clearable
              style="width: 160px"
              @keyup.enter="onExport(filesTemplate)"
            />
            <span class="filter-label">{{ '文件名' }}</span>
            <el-input
              v-model="query.originalName"
              :placeholder="'文件名（模糊）'"
              clearable
              style="width: 180px"
              @keyup.enter="onExport(filesTemplate)"
            />
          </div>

          <!-- 报表管理导出：附报表类型 / 统计窗口 / 关键字（与报表管理页同一数据与口径） -->
          <div v-else-if="reportTemplate" class="filter-bar">
            <span class="filter-label">{{ '报表类型' }}</span>
            <el-select v-model="query.reportType" style="width: 180px" @keyup.enter="onExport(reportTemplate)">
              <el-option
                v-for="opt in reportTypeOptions"
                :key="opt.value"
                :label="opt.label"
                :value="opt.value"
              />
            </el-select>
            <span class="filter-label">{{ '统计窗口' }}</span>
            <el-select v-model="query.reportRange" style="width: 140px" @keyup.enter="onExport(reportTemplate)">
              <el-option :label="'近 7 天'" value="LAST_7D" />
              <el-option :label="'近 30 天'" value="LAST_30D" />
            </el-select>
            <span class="filter-label">{{ '关键字' }}</span>
            <el-input
              v-model="query.reportKeyword"
              :placeholder="reportKeywordPlaceholder"
              clearable
              style="width: 180px"
              @keyup.enter="onExport(reportTemplate)"
            />
          </div>

          <el-table :data="exportRows" v-loading="exportLoading" border stripe>
            <el-table-column prop="displayName" :label="'模板名称'" min-width="200" />
            <el-table-column prop="fileName" :label="'文件名'" width="200" />
            <el-table-column prop="code" :label="'编码'" width="160">
              <template #default="{ row }">
                <el-tag size="small" type="info">{{ row.code }}</el-tag>
              </template>
            </el-table-column>
            <el-table-column :label="'操作'" width="260" fixed="right">
              <template #default="{ row }">
                <el-button
                  type="primary"
                  :icon="Download"
                  :loading="exporting === row.code + ':CSV'"
                  @click="onExport(row, 'CSV')"
                >{{ '导出 CSV' }}</el-button>
                <!-- 按模板声明渲染双格式按钮（formats 由后端 /templates 返回，单表与多段模板均可声明 XLSX） -->
                <el-button
                  v-if="supportsXlsx(row)"
                  type="success"
                  :icon="Download"
                  :loading="exporting === row.code + ':XLSX'"
                  @click="onExport(row, 'XLSX')"
                >{{ '导出 XLSX' }}</el-button>
              </template>
            </el-table-column>
          </el-table>
        </el-card>
      </el-tab-pane>

      <!-- ============ 导入模板 ============ -->
      <el-tab-pane name="import" :label="'导入模板'">
        <el-card class="page-card" shadow="never">
          <template #header>
            <span class="card-title">{{ '导入模板' }}</span>
          </template>

          <el-table :data="importRows" v-loading="importLoading" border stripe>
            <el-table-column prop="displayName" :label="'模板名称'" min-width="140" />
            <el-table-column prop="code" :label="'编码'" width="140">
              <template #default="{ row }">
                <el-tag size="small" type="info">{{ row.code }}</el-tag>
              </template>
            </el-table-column>
            <el-table-column :label="'表头列'" min-width="280">
              <template #default="{ row }">
                <template v-if="row.multiSegment">
                  <div v-for="seg in row.segments" :key="seg.name" class="segment-block">
                    <el-tag size="small" type="warning" class="segment-name">{{ seg.name }}</el-tag>
                    <el-tag v-for="h in seg.headers" :key="h" size="small" class="header-tag">{{ h }}</el-tag>
                  </div>
                </template>
                <template v-else>
                  <el-tag v-for="h in row.headers" :key="h" size="small" class="header-tag">{{ h }}</el-tag>
                </template>
              </template>
            </el-table-column>
            <el-table-column :label="'操作'" width="360" fixed="right">
              <template #default="{ row }">
                <el-button
                  type="primary"
                  :icon="Download"
                  :loading="downloading === row.code + ':XLSX'"
                  @click="onDownloadTemplate(row, 'XLSX')"
                >{{ '下载模板 XLSX' }}</el-button>
                <el-tooltip v-if="row.multiSegment" :content="'多段模板仅支持 XLSX（含多工作表）'" placement="top">
                  <el-button :icon="Download" disabled>CSV</el-button>
                </el-tooltip>
                <el-button
                  v-else
                  :icon="Download"
                  :loading="downloading === row.code + ':CSV'"
                  @click="onDownloadTemplate(row, 'CSV')"
                >CSV</el-button>
                <el-button type="success" :icon="Upload" @click="openImport(row)">{{ '导入' }}</el-button>
              </template>
            </el-table-column>
          </el-table>
        </el-card>
      </el-tab-pane>
    </el-tabs>

    <!-- 导入对话框（跨 Tab 复用，仅导入面板触发） -->
    <el-dialog
      v-model="dialogVisible"
      :title="dialogTitle"
      width="780px"
      :close-on-press-escape="!submitting"
      :show-close="!submitting"
      @closed="resetDialog"
    >
      <el-alert type="info" :closable="false" show-icon class="dialog-tip">
        <template #title>
          请先下载模板，严格按模板表头填写后上传（支持 CSV / XLSX）。建议先「预检」确认数据无误，再「确认导入」。
          <template v-if="current && current.multiSegment">
            <br />{{ '本模板为' }}<b>{{ '多段结构' }}</b>，仅支持 XLSX：每个工作表对应一段数据，工作表名须与模板完全一致。
          </template>
        </template>
      </el-alert>

      <!-- auto-upload=false：文件由本页在用户点击「预检/确认导入」时统一提交，便于二次确认 -->
      <el-upload
        drag
        :auto-upload="false"
        :limit="1"
        :file-list="fileList"
        accept=".csv,.xlsx"
        :on-change="onFileChange"
        :on-remove="onFileRemove"
        :on-exceed="onExceed"
        :disabled="!!submitting"
      >
        <el-icon class="el-icon--upload"><UploadFilled /></el-icon>
        <div class="el-upload__text">{{ '将文件拖到此处，或' }}<em>{{ '点击选择' }}</em></div>
        <template #tip>
          <div class="el-upload__tip">{{ '仅支持 .csv / .xlsx 单文件；表头须与模板完全一致' }}</div>
        </template>
      </el-upload>

      <el-alert
        v-if="result"
        class="result-tip"
        :closable="false"
        show-icon
        :type="result.failureCount > 0 ? 'warning' : 'success'"
      >
        <template #title>
          {{ result.dryRun ? '预检完成' : '导入完成' }}：
          <span v-if="result.totalRows != null">共 {{ result.totalRows }} 行，</span>
          <span v-if="result.successCount != null">成功 {{ result.successCount }} 行，</span>
          失败 {{ result.failureCount }} 行
          <span v-if="result.reportDownloaded">{{ '（明细如下，完整报告已下载为 CSV）' }}</span>
          <span v-else-if="result.errors.length < result.failureCount">
            （下方仅展示前 {{ result.errors.length }} 条失败明细）
          </span>
          <template v-if="result.segments && result.segments.length > 1">
            <div v-for="seg in result.segments" :key="seg.name" class="seg-summary">
              · {{ seg.name }}：{{ seg.totalRows }} 行 / 成功 {{ seg.successCount }} / 失败 {{ seg.failureCount }}
            </div>
          </template>
        </template>
      </el-alert>

      <el-table
        v-if="result && result.errors.length"
        :data="result.errors"
        border
        stripe
        size="small"
        max-height="260"
        class="error-table"
      >
        <el-table-column v-if="resultHasSegment" prop="segment" :label="'数据段'" width="120" />
        <el-table-column prop="rowNo" :label="'数据行号'" width="110" />
        <el-table-column prop="message" :label="'失败原因'" />
      </el-table>

      <div class="submit-row">
        <el-checkbox v-model="withReport">{{ '失败时下载错误报告（CSV，含失败行原始值）' }}</el-checkbox>
      </div>

      <template #footer>
        <el-button :disabled="!!submitting" @click="dialogVisible = false">{{ '关闭' }}</el-button>
        <el-button
          :icon="View"
          :loading="submitting === 'dry'"
          :disabled="!!submitting"
          @click="onSubmit(true)"
        >{{ '预检' }}</el-button>
        <el-button
          type="primary"
          :icon="Upload"
          :loading="submitting === 'real'"
          :disabled="!!submitting"
          @click="onSubmit(false)"
        >{{ '确认导入' }}</el-button>
      </template>
    </el-dialog>
  </div>
</template>

<script setup>

import { ref, reactive, computed, onMounted, onBeforeUnmount } from 'vue'
import { useRoute } from 'vue-router'
import { Download, Upload, UploadFilled, View } from '@element-plus/icons-vue'
import { ElMessage } from 'element-plus'
import { listExportTemplates, downloadExport } from '@/api/export'
import {
  listImportTemplates,
  downloadImportTemplate,
  uploadImportFile,
  uploadImportFileRaw
} from '@/api/import'
// Blob 下载统一到 utils/download
import { saveBlobFromResponse, saveBlob, parseFileName } from '@/utils/download'

const route = useRoute()
// 由路由 meta.defaultTab 决定默认激活的 Tab（system/export → export，system/import → import）
const activeTab = ref(route.meta.defaultTab === 'import' ? 'import' : 'export')

// ===================== 导出模板 =====================
const exportLoading = ref(false)
const exportRows = ref([])
const exporting = ref(null)

const query = reactive({
  sourceModule: '',
  uploaderName: '',
  originalName: '',
  reportType: 'USAGE',
  reportRange: 'LAST_7D',
  reportKeyword: ''
})

// 与后端 app.file.* 一致的来源模块候选（业务模块也可在上传时自由输入）
const sourceModuleOptions = [
  { value: 'file-management', label: '文件管理' },
  { value: 'workflow', label: '工作流' },
  { value: 'report', label: '报表管理' },
  { value: 'user', label: '用户管理' },
  { value: 'role', label: '角色管理' },
  { value: 'system', label: '系统配置' }
]

// 报表类型候选（与后端 ReportType 枚举 label 对齐）
const reportTypeOptions = [
  { value: 'USAGE', label: '使用统计' },
  { value: 'CATEGORY', label: '类别统计' },
  { value: 'STATUS', label: '状态统计' },
  { value: 'JOB_EXEC', label: '定时任务执行统计' },
  { value: 'LOGIN', label: '登录统计' },
  { value: 'API_CALL', label: '接口调用统计' }
]

// 关键字占位提示（与后端按类型作用字段一致：任务名 / 用户名 / 请求路径；使用视角忽略）
const reportKeywordPlaceholder = computed(() => {
  if (query.reportType === 'JOB_EXEC') return '任务名称关键字'
  if (query.reportType === 'LOGIN') return '用户名关键字'
  if (query.reportType === 'API_CALL') return '请求路径关键字'
  return '关键字（该类型不筛选）'
})

const filesTemplate = computed(() => exportRows.value.find((r) => r.code === 'files'))
const reportTemplate = computed(() => exportRows.value.find((r) => r.code === 'report'))

let exportSeq = 0
let importSeq = 0
let unmounted = false

async function loadExport() {
  const seq = ++exportSeq
  const stale = () => seq !== exportSeq || unmounted
  exportLoading.value = true
  try {
    const data = await listExportTemplates()
    if (stale()) return
    exportRows.value = data
  } catch (e) {
    // 响应拦截器已弹错误提示
  } finally {
    if (!stale()) exportLoading.value = false
  }
}

function buildParams(row, format) {
  if (row.code === 'files') {
    return {
      code: 'files',
      format,
      sourceModule: query.sourceModule || undefined,
      uploaderName: query.uploaderName || undefined,
      originalName: query.originalName || undefined
    }
  }
  if (row.code === 'report') {
    return {
      code: 'report',
      format,
      type: query.reportType || undefined,
      rangeType: query.reportRange || undefined,
      keyword: query.reportKeyword || undefined
    }
  }
  return { code: row.code, format }
}

/** 模板是否支持 XLSX（由后端 formats 声明：单表结构默认支持，多段结构提供 xlsxSheets 后支持）。 */
function supportsXlsx(row) {
  return Array.isArray(row.formats) ? row.formats.includes('XLSX') : false
}

/** 导出：Blob 处理统一走 utils/download（业务错误 JSON 已在其中提示）。 */
async function onExport(row, format = 'CSV') {
  if (exporting.value || unmounted) return
  exporting.value = `${row.code}:${format}`
  try {
    const resp = await downloadExport(buildParams(row, format))
    const ok = await saveBlobFromResponse(
      resp,
      row.fileName || 'export',
      format === 'XLSX' ? 'xlsx' : 'csv',
      '导出失败'
    )
    if (ok && !unmounted) ElMessage.success('导出成功')
  } catch (e) {
    // 响应拦截器已弹错误提示
  } finally {
    exporting.value = null
  }
}

// ===================== 导入模板 =====================
const importLoading = ref(false)
const importRows = ref([])
const downloading = ref(null)

const dialogVisible = ref(false)
const current = ref(null)
const fileList = ref([])
const selectedFile = ref(null)
const submitting = ref(null)
const result = ref(null)
const withReport = ref(true)
let dialogSeq = 0

const dialogTitle = computed(() =>
  current.value ? `导入数据 - ${current.value.displayName}` : '导入数据'
)

// 失败明细是否含「数据段」列（多段导入的报告才有）
const resultHasSegment = computed(() =>
  !!(result.value && result.value.errors && result.value.errors.some((e) => e.segment))
)

async function loadImport() {
  const seq = ++importSeq
  const stale = () => seq !== importSeq || unmounted
  importLoading.value = true
  try {
    const data = await listImportTemplates()
    if (stale()) return
    importRows.value = data
  } catch (e) {
    // 响应拦截器已弹错误提示
  } finally {
    if (!stale()) importLoading.value = false
  }
}

/** 下载模板：Blob 处理统一走 utils/download（业务错误 JSON 已在其中提示）。 */
async function onDownloadTemplate(row, format) {
  if (downloading.value || unmounted) return
  downloading.value = `${row.code}:${format}`
  try {
    const resp = await downloadImportTemplate(row.code, format)
    const ok = await saveBlobFromResponse(
      resp,
      `导入模板-${row.displayName}`,
      format === 'XLSX' ? 'xlsx' : 'csv',
      '模板下载失败'
    )
    if (ok && !unmounted) ElMessage.success('模板下载成功')
  } catch (e) {
    // 响应拦截器已弹错误提示
  } finally {
    downloading.value = null
  }
}

function openImport(row) {
  dialogSeq++
  current.value = row
  dialogVisible.value = true
}

function resetDialog() {
  dialogSeq++
  current.value = null
  fileList.value = []
  selectedFile.value = null
  result.value = null
  submitting.value = null
}

function onFileChange(uploadFile) {
  if (submitting.value || unmounted) return
  // limit=1 下仅保留最新选择的文件
  fileList.value = [uploadFile]
  selectedFile.value = uploadFile.raw
  result.value = null
}

function onFileRemove() {
  if (submitting.value || unmounted) return
  fileList.value = []
  selectedFile.value = null
  result.value = null
}

function onExceed(files) {
  if (submitting.value || unmounted) return
  // 超出 limit 时用新文件替换旧文件
  const file = files[0]
  fileList.value = [{ name: file.name, raw: file }]
  selectedFile.value = file
  result.value = null
}

async function onSubmit(dryRun) {
  if (submitting.value || unmounted) return
  if (!selectedFile.value || !current.value) {
    ElMessage.warning('请先选择要导入的文件')
    return
  }
  // 固定目标与文件快照：弹窗在途关闭/切换模板时不得让旧响应读取 null 或写错模板
  const snapshot = {
    code: current.value.code,
    displayName: current.value.displayName,
    file: selectedFile.value,
    seq: dialogSeq,
    withReport: withReport.value
  }
  const stale = () => unmounted || snapshot.seq !== dialogSeq
  const mode = dryRun ? 'dry' : 'real'
  submitting.value = mode
  try {
    if (snapshot.withReport) {
      const handled = await submitWithReport(snapshot, dryRun)
      if (handled || stale()) return
    }
    const res = await uploadImportFile(snapshot.code, snapshot.file, dryRun)
    if (stale()) return
    handleResult(res, dryRun, stale)
  } catch (e) {
    // 响应拦截器已弹错误提示（如表头不匹配、格式不支持）
  } finally {
    if (submitting.value === mode) submitting.value = null
  }
}

/** 展示导入/预检结果（统计 + 内联错误明细表）。 */
function handleResult(res, dryRun, stale = () => unmounted) {
  if (stale()) return
  result.value = res
  if (res.failureCount > 0) {
    ElMessage.warning(`${dryRun ? '预检' : '导入'}完成：成功 ${res.successCount} 行，失败 ${res.failureCount} 行`)
  } else {
    ElMessage.success(dryRun ? `预检通过：${res.successCount} 行均可导入` : `导入成功：${res.successCount} 行`)
  }
}

/**
 * 勾选「失败时下载错误报告」时走 raw 通道：
 * 存在失败行 → 后端返回 CSV 附件（含失败行原始值），直接下载；
 * 无失败行 → 后端仍返回 JSON 统计（Blob 内为 Result 包装，需自行拆 data）。
 * 返回 true 表示本通道已处理完毕（含下载或错误提示），调用方无需再走常规通道。
 */
async function submitWithReport(snapshot, dryRun) {
  const stale = () => unmounted || snapshot.seq !== dialogSeq
  const resp = await uploadImportFileRaw(snapshot.code, snapshot.file, dryRun, true)
  if (stale()) return true
  const data = resp?.data
  const blob = data instanceof Blob ? data : new Blob([data])
  if (blob.type && blob.type.includes('application/json')) {
    const text = await blob.text()
    if (stale()) return true
    let payload = null
    let errMsg = ''
    try {
      const obj = JSON.parse(text)
      payload = obj?.data
      errMsg = obj?.message || ''
    } catch (_) { /* ignore */ }
    if (payload) {
      handleResult(payload, dryRun, stale)
      return true
    }
    if (errMsg) {
      if (!stale()) ElMessage.error(errMsg)
      return true
    }
    // 无法识别的响应体：交由外层提示
    if (!stale()) ElMessage.error('导入响应格式异常')
    return true
  }
  // CSV 失败报告附件：先校验内容确为预期报告，再触发下载并解析明细回填结果区——
  // 避免空响应体/HTML 错误页被误当成「0 条失败明细」的成功报告下载
  const text = await blob.text()
  if (stale()) return true
  const { errors, validHeader } = parseImportErrorReport(text)
  if (!blob.size || !validHeader) {
    if (!stale()) ElMessage.error('导入失败报告格式异常，请重试或稍后再试')
    return true
  }
  const fileName = parseFileName(resp, `导入失败报告-${snapshot.displayName}`, 'csv')
  saveBlob(blob, fileName)
  result.value = {
    dryRun,
    totalRows: null,
    successCount: null,
    failureCount: errors.length,
    errors,
    reportDownloaded: true
  }
  if (!stale()) {
    ElMessage.warning(`存在失败行（明细 ${errors.length} 条），错误报告已下载；请按报告修复后重新导入`)
  }
  return true
}

/**
 * 解析导入失败报告 CSV。最小 RFC4180 解析：支持引号内逗号/换行/双引号转义；跳过 UTF-8 BOM；
 * 失败原因去掉后端防公式注入的 ' 前缀。
 * 报告表头按列名定位（兼容单段「数据行号/失败原因/...」与多段「数据段/数据行号/失败原因/...」两种布局）。
 */
function parseImportErrorReport(text) {
  const src = text.charCodeAt(0) === 0xfeff ? text.slice(1) : text
  const rows = []
  let row = []
  let field = ''
  let inQuotes = false
  for (let i = 0; i < src.length; i++) {
    const c = src[i]
    if (inQuotes) {
      if (c === '"') {
        if (src[i + 1] === '"') {
          field += '"'
          i++
        } else {
          inQuotes = false
        }
      } else {
        field += c
      }
    } else if (c === '"') {
      inQuotes = true
    } else if (c === ',') {
      row.push(field)
      field = ''
    } else if (c === '\n' || c === '\r') {
      if (c === '\r' && src[i + 1] === '\n') i++
      row.push(field)
      field = ''
      if (row.some((x) => x !== '')) rows.push(row)
      row = []
    } else {
      field += c
    }
  }
  if (field !== '' || row.length) {
    row.push(field)
    if (row.some((x) => x !== '')) rows.push(row)
  }
  if (rows.length < 1) return { errors: [], validHeader: false }
  const header = rows[0].map((h) => (h || '').trim())
  const segIdx = header.indexOf('数据段')
  const noIdx = header.indexOf('数据行号')
  const msgIdx = header.indexOf('失败原因')
  const validHeader = noIdx >= 0 && msgIdx >= 0
  if (!validHeader) return { errors: [], validHeader: false }
  const data = rows.slice(1).filter((r) => r.some((x) => x !== ''))
  const errors = data.map((r) => ({
    segment: segIdx >= 0 ? (r[segIdx] || '') : '',
    rowNo: Number(r[noIdx]),
    message: (r[msgIdx] || '').replace(/^'/, '')
  })).filter((e) => !Number.isNaN(e.rowNo))
  return { errors, validHeader }
}

onMounted(() => {
  loadExport()
  loadImport()
})

onBeforeUnmount(() => {
  unmounted = true
  exportSeq++
  importSeq++
})
</script>

<style scoped>
/* .card-title 已统一到全局 styles/base.css */
.tpl-tabs { margin-top: 4px; }
.filter-bar { display: flex; flex-wrap: wrap; align-items: center; gap: 10px; margin-bottom: 14px; }
.filter-label { font-size: 13px; color: #606266; white-space: nowrap; }
.header-tag { margin: 2px 6px 2px 0; }
.dialog-tip { margin-bottom: 14px; }
.result-tip { margin-top: 14px; }
.error-table { margin-top: 10px; }
.submit-row { margin-top: 12px; }
</style>
