<template>
  <div>
    <h2 class="page-title">
      {{ '租户管理' }}
    </h2>
    <el-card class="page-card">
      <div class="toolbar">
        <div class="toolbar-filters">
          <div class="filter-group">
            <span class="filter-label">{{ '租户编码' }}</span>
            <el-input
              v-model="query.tenantCode"
              :placeholder="'搜索租户编码'"
              clearable
              :prefix-icon="Search"
              style="width: 220px"
              @keyup.enter="onSearch"
            />
          </div>
          <div class="filter-group">
            <span class="filter-label">{{ '状态' }}</span>
            <el-select
              v-model="query.status"
              :placeholder="'状态'"
              clearable
              style="width: 140px"
            >
              <el-option
                :label="'启用'"
                value="ENABLED"
              />
              <el-option
                :label="'禁用'"
                value="DISABLED"
              />
            </el-select>
          </div>
        </div>
        <div class="toolbar-actions">
          <div class="action-buttons">
            <el-button
              type="primary"
              :icon="Plus"
              @click="openCreate"
            >
              {{ '新增租户' }}
            </el-button>
            <el-button
              :icon="DataAnalysis"
              @click="openOverview"
            >
              {{ '运营总览' }}
            </el-button>
            <el-button
              :icon="Operation"
              @click="governanceVisible = true"
            >
              {{ '租户治理' }}
            </el-button>
          </div>
        </div>
      </div>

      <el-table
        v-loading="loading"
        :data="rows"
        border
        stripe
        @sort-change="onSortChange"
      >
        <el-table-column
          prop="tenantCode"
          :label="'租户编码'"
          width="180"
          sortable="custom"
        />
        <el-table-column
          prop="tenantName"
          :label="'租户名称'"
          min-width="160"
        />
        <el-table-column
          prop="contactName"
          :label="'联系人'"
          width="120"
        />
        <el-table-column
          prop="contactPhone"
          :label="'联系电话'"
          width="150"
        />
        <el-table-column
          prop="contactEmail"
          :label="'联系邮箱'"
          min-width="180"
          show-overflow-tooltip
        />
        <el-table-column
          :label="'状态'"
          width="90"
        >
          <template #default="{ row }">
            <el-tag
              :type="statusTag(row.status).type"
              size="small"
            >
              {{ statusTag(row.status).label }}
            </el-tag>
          </template>
        </el-table-column>
        <el-table-column
          :label="'过期时间'"
          width="160"
        >
          <template #default="{ row }">
            <span>{{ fmtDateTime(row.expireAt) }}</span>
          </template>
        </el-table-column>
        <el-table-column
          prop="remark"
          :label="'备注'"
          min-width="160"
          show-overflow-tooltip
        />
        <el-table-column
          prop="createdAt"
          :label="'创建时间'"
          width="170"
          sortable="custom"
        />
        <el-table-column
          :label="'操作'"
          width="270"
          fixed="right"
        >
          <template #default="{ row }">
            <el-button
              link
              type="primary"
              :icon="Edit"
              @click="openEdit(row)"
            >
              {{ '编辑' }}
            </el-button>
            <el-button
              link
              type="success"
              :icon="UserFilled"
              @click="openProvision(row)"
            >
              {{ '开通' }}
            </el-button>
            <el-button
              link
              :type="row.status === 'ENABLED' ? 'warning' : 'success'"
              @click="onToggle(row)"
            >
              {{ row.status === 'ENABLED' ? '禁用' : '启用' }}
            </el-button>
            <el-popconfirm
              :title="'确认删除该租户？'"
              width="220"
              @confirm="onDelete(row)"
            >
              <template #reference>
                <el-button
                  link
                  type="danger"
                  :icon="Delete"
                >
                  {{ '删除' }}
                </el-button>
              </template>
            </el-popconfirm>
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
    </el-card>

    <!-- 新增 / 编辑租户 -->
    <el-dialog
      v-model="dialogVisible"
      :title="isEdit ? '编辑租户' : '新增租户'"
      width="560px"
    >
      <el-form
        ref="formRef"
        :model="form"
        :rules="rules"
        label-width="92px"
      >
        <el-form-item
          :label="'租户编码'"
          prop="tenantCode"
        >
          <el-input
            v-model="form.tenantCode"
            :disabled="isEdit"
            :placeholder="'如 T-ACME（字母/数字/下划线/连字符，创建后不可变更）'"
          />
        </el-form-item>
        <el-form-item
          :label="'租户名称'"
          prop="tenantName"
        >
          <el-input
            v-model="form.tenantName"
            :placeholder="'如 某某科技有限公司'"
          />
        </el-form-item>
        <el-form-item :label="'联系人'">
          <el-input
            v-model="form.contactName"
            :placeholder="'选填'"
          />
        </el-form-item>
        <el-form-item :label="'联系电话'">
          <el-input
            v-model="form.contactPhone"
            :placeholder="'选填'"
          />
        </el-form-item>
        <el-form-item :label="'联系邮箱'">
          <el-input
            v-model="form.contactEmail"
            :placeholder="'选填'"
          />
        </el-form-item>
        <el-form-item :label="'状态'">
          <el-select
            v-model="form.status"
            style="width: 100%"
          >
            <el-option
              :label="'启用'"
              value="ENABLED"
            />
            <el-option
              :label="'禁用'"
              value="DISABLED"
            />
          </el-select>
        </el-form-item>
        <el-form-item :label="'过期时间'">
          <el-date-picker
            v-model="form.expireAt"
            type="datetime"
            value-format="YYYY-MM-DD HH:mm:ss"
            :placeholder="'选填，留空表示长期有效'"
            style="width: 100%"
          />
        </el-form-item>
        <el-form-item :label="'备注'">
          <el-input
            v-model="form.remark"
            type="textarea"
            :rows="2"
            :placeholder="'选填'"
          />
        </el-form-item>
      </el-form>
      <template #footer>
        <el-button @click="dialogVisible = false">
          {{ '取消' }}
        </el-button>
        <el-button
          type="primary"
          :loading="saving"
          @click="onSubmit"
        >
          {{ '保存' }}
        </el-button>
      </template>
    </el-dialog>

    <!-- 开通租户（初始化管理员 / 角色 / 部门） -->
    <el-dialog
      v-model="provisionVisible"
      :title="'开通租户'"
      width="560px"
    >
      <el-alert
        type="info"
        :closable="false"
        show-icon
        :title="'将为该租户初始化：默认部门 + 租户管理员角色（绑定全量菜单与接口）+ 首位管理员用户。'"
        style="margin-bottom: 16px"
      />
      <el-form
        ref="provisionRef"
        :model="provisionForm"
        :rules="provisionRules"
        label-width="96px"
      >
        <el-form-item :label="'目标租户'">
          <el-input
            :model-value="provisionTenantName"
            disabled
          />
        </el-form-item>
        <el-form-item
          :label="'管理员账号'"
          prop="adminUsername"
        >
          <el-input
            v-model="provisionForm.adminUsername"
            :placeholder="'选填，默认 admin'"
          />
        </el-form-item>
        <el-form-item
          :label="'登录密码'"
          prop="adminPassword"
        >
          <el-input
            v-model="provisionForm.adminPassword"
            type="password"
            show-password
            :placeholder="'8–64 位，含大小写字母、数字、特殊字符'"
          />
        </el-form-item>
        <el-form-item
          :label="'显示名'"
          prop="adminDisplayName"
        >
          <el-input
            v-model="provisionForm.adminDisplayName"
            :placeholder="'如 租户管理员'"
          />
        </el-form-item>
        <el-form-item :label="'手机号'">
          <el-input
            v-model="provisionForm.adminMobile"
            :placeholder="'选填'"
          />
        </el-form-item>
        <el-form-item :label="'邮箱'">
          <el-input
            v-model="provisionForm.adminEmail"
            :placeholder="'选填'"
          />
        </el-form-item>
      </el-form>
      <template #footer>
        <el-button @click="provisionVisible = false">
          {{ '取消' }}
        </el-button>
        <el-button
          type="primary"
          :loading="provisioning"
          @click="onProvision"
        >
          {{ '确认开通' }}
        </el-button>
      </template>
    </el-dialog>

    <!-- 跨租户运营总览 -->
    <el-dialog
      v-model="overviewVisible"
      :title="'跨租户运营总览'"
      width="900px"
    >
      <div v-loading="overviewLoading">
        <template v-if="overview">
          <!-- enforce 开关状态 -->
          <el-alert
            :type="overview.enforce ? 'success' : 'info'"
            :closable="false"
            show-icon
            :title="overview.enforce ? '多租户强制隔离已开启（enforce=true）' : '多租户强制隔离未开启（enforce=false，灰度关闭）'"
          />

          <!-- 聚合统计卡 -->
          <div class="overview-stats">
            <div class="stat">
              <div class="stat-num">
                {{ overview.tenantCount }}
              </div>
              <div class="stat-label">
                {{ '租户总数' }}
              </div>
            </div>
            <div class="stat">
              <div class="stat-num">
                {{ overview.enabledTenantCount }}
              </div>
              <div class="stat-label">
                {{ '启用租户' }}
              </div>
            </div>
            <div class="stat">
              <div class="stat-num">
                {{ overview.businessTableCount }}
              </div>
              <div class="stat-label">
                {{ '业务表数' }}
              </div>
            </div>
            <div class="stat">
              <div
                class="stat-num"
                :class="{ danger: overview.isolationAudit && overview.isolationAudit.violatedTables > 0 }"
              >
                {{ overview.isolationAudit ? overview.isolationAudit.violatedTables : '—' }}
              </div>
              <div class="stat-label">
                {{ '问题表数' }}
              </div>
            </div>
            <div class="stat">
              <div
                class="stat-num"
                :class="{ danger: overview.isolationAudit && overview.isolationAudit.totalViolatedRows > 0 }"
              >
                {{ overview.isolationAudit ? overview.isolationAudit.totalViolatedRows : '—' }}
              </div>
              <div class="stat-label">
                {{ '未归属行数' }}
              </div>
            </div>
            <div class="stat">
              <div class="stat-num">
                {{ overview.totalUserCount }}
              </div>
              <div class="stat-label">
                {{ '总用户数' }}
              </div>
            </div>
            <div class="stat">
              <div
                class="stat-num"
                :class="{ danger: overview.expiringSoonCount > 0 }"
              >
                {{ overview.expiringSoonCount }}
              </div>
              <div class="stat-label">
                {{ '即将过期' }}
              </div>
            </div>
            <div class="stat">
              <div
                class="stat-num"
                :class="{ danger: overview.disabledTenantCount > 0 }"
              >
                {{ overview.disabledTenantCount }}
              </div>
              <div class="stat-label">
                {{ '停用租户' }}
              </div>
            </div>
          </div>

          <!-- 存量隔离自检结论（M45） -->
          <el-alert
            v-if="overview.isolationAudit"
            class="mt-12"
            :type="overview.isolationAudit.safeToEnable ? 'success' : 'warning'"
            :closable="false"
            show-icon
            :title="overview.isolationAudit.safeToEnable ? '存量隔离自检通过：可安全开启 enforce' : '存量隔离自检存在风险：开启 enforce 前需处理未归属数据'"
            :description="overview.isolationAudit.message"
          />
          <el-alert
            v-else
            class="mt-12"
            type="info"
            :closable="false"
            show-icon
            :title="'隔离自检暂不可用（请检查数据库连通性）'"
          />

          <!-- 租户明细 -->
          <el-table
            :data="overview.tenants"
            class="mt-12"
            border
            stripe
            default-expand-all
            :empty-text="'暂无租户数据'"
          >
            <el-table-column type="expand">
              <template #default="{ row }">
                <el-table
                  :data="toPairs(row.tableCounts)"
                  border
                  size="small"
                  style="margin: 8px 0"
                >
                  <el-table-column
                    prop="name"
                    :label="'业务表'"
                    min-width="240"
                  />
                  <el-table-column
                    prop="count"
                    :label="'行数'"
                    width="140"
                    align="right"
                  />
                </el-table>
              </template>
            </el-table-column>
            <el-table-column
              prop="tenantName"
              :label="'租户名称'"
              min-width="200"
            />
            <el-table-column
              prop="tenantId"
              :label="'租户 ID'"
              width="120"
            />
            <el-table-column
              :label="'状态'"
              width="100"
            >
              <template #default="{ row }">
                <el-tag
                  :type="row.status === 'ENABLED' ? 'success' : 'info'"
                  size="small"
                >
                  {{ row.status === 'ENABLED' ? '启用' : '禁用' }}
                </el-tag>
              </template>
            </el-table-column>
            <el-table-column
              :label="'过期时间'"
              width="160"
            >
              <template #default="{ row }">
                {{ fmtDateTime(row.expireAt) }}
              </template>
            </el-table-column>
            <el-table-column
              prop="userCount"
              :label="'用户数'"
              width="110"
              align="right"
            />
            <el-table-column
              :label="'预警'"
              width="100"
            >
              <template #default="{ row }">
                <el-tag
                  v-if="row.expiringSoon"
                  type="warning"
                  size="small"
                >
                  {{ '即将过期' }}
                </el-tag>
                <span v-else>—</span>
              </template>
            </el-table-column>
            <el-table-column
              prop="totalRows"
              :label="'业务数据总量'"
              width="160"
              align="right"
            />
          </el-table>
        </template>
      </div>
      <template #footer>
        <el-button @click="overviewVisible = false">
          {{ '关闭' }}
        </el-button>
        <el-button
          type="primary"
          :loading="overviewLoading"
          @click="loadOverview"
        >
          {{ '刷新' }}
        </el-button>
      </template>
    </el-dialog>

    <!-- 租户治理（M19：跨租户数据总览 / 存量归位 / 跨租户迁移） -->
    <TenantGovernanceDialog v-model="governanceVisible" />
  </div>
</template>

<script setup>

import { ref, reactive, onMounted } from 'vue'
import { ElMessage } from 'element-plus'
import { Search, Plus, Edit, Delete, DataAnalysis, UserFilled, Operation } from '@element-plus/icons-vue'
import {
  tenantPage,
  createTenant,
  updateTenant,
  removeTenant,
  toggleTenant,
  provisionTenant
} from '@/api/tenant'
import { getTenantOverview } from '@/api/tenantOverview'
import TenantGovernanceDialog from './components/TenantGovernanceDialog.vue'
import { statusTag } from '@/utils/status'
import { validateOrWarn } from '@/utils/validate'

const loading = ref(false)
const saving = ref(false)
const rows = ref([])
const total = ref(0)
const query = reactive({ page: 1, size: 10, tenantCode: '', status: '', sortField: '', sortDirection: '' })
const governanceVisible = ref(false)

const dialogVisible = ref(false)
const isEdit = ref(false)
const formRef = ref()
const form = reactive({
  id: null,
  tenantCode: '',
  tenantName: '',
  contactName: '',
  contactPhone: '',
  contactEmail: '',
  status: 'ENABLED',
  expireAt: '',
  remark: ''
})
const rules = {
  tenantCode: [{ required: true, message: '请输入租户编码', trigger: 'blur' }],
  tenantName: [{ required: true, message: '请输入租户名称', trigger: 'blur' }]
}

// 开通租户
const provisionVisible = ref(false)
const provisioning = ref(false)
const provisionRef = ref()
const provisionTenantId = ref(null)
const provisionTenantName = ref('')
const provisionForm = reactive({
  adminUsername: '',
  adminPassword: '',
  adminDisplayName: '',
  adminMobile: '',
  adminEmail: ''
})
const provisionRules = {
  adminPassword: [{ required: true, message: '请输入初始密码', trigger: 'blur' }],
  adminDisplayName: [{ required: true, message: '请输入管理员显示名', trigger: 'blur' }]
}

// 跨租户运营总览
const overviewVisible = ref(false)
const overviewLoading = ref(false)
const overview = ref(null)

/** LocalDateTime 字符串（"2026-10-26T14:30:00"）→ "2026-10-26 14:30"；空值回落 '长期'。 */
function fmtDateTime(v) {
  if (!v) return '长期'
  const s = String(v).replace('T', ' ').slice(0, 16)
  return s || '长期'
}

async function load() {
  loading.value = true
  try {
    const data = await tenantPage({ ...query })
    rows.value = data.records
    total.value = data.total
  } finally {
    loading.value = false
  }
}

/** 筛选条件变化后回到第一页，与同仓其他列表页保持一致。 */
function onSearch() {
  query.page = 1
  load()
}

/** 每页条数变化后回到第一页；size 已由 v-model:page-size 更新。 */
function onSizeChange() {
  query.page = 1
  load()
}

function onSortChange({ prop, order }) {
  query.sortField = order ? prop : ''
  query.sortDirection = order ? (order === 'ascending' ? 'ASC' : 'DESC') : ''
  query.page = 1
  load()
}

function openCreate() {
  isEdit.value = false
  Object.assign(form, {
    id: null,
    tenantCode: '',
    tenantName: '',
    contactName: '',
    contactPhone: '',
    contactEmail: '',
    status: 'ENABLED',
    expireAt: '',
    remark: ''
  })
  dialogVisible.value = true
}

function openEdit(row) {
  isEdit.value = true
  Object.assign(form, {
    id: row.id,
    tenantCode: row.tenantCode,
    tenantName: row.tenantName,
    contactName: row.contactName || '',
    contactPhone: row.contactPhone || '',
    contactEmail: row.contactEmail || '',
    status: row.status || 'ENABLED',
    expireAt: row.expireAt ? String(row.expireAt).replace('T', ' ') : '',
    remark: row.remark || ''
  })
  dialogVisible.value = true
}

async function onSubmit() {
  if (!(await validateOrWarn(formRef.value))) return
  saving.value = true
  try {
    // 后端 LocalDateTime 以 ISO 接收：空格分隔转 T 分隔，空值传 null
    const expireAt = form.expireAt ? String(form.expireAt).replace(' ', 'T') : null
    const payload = {
      tenantName: form.tenantName,
      contactName: form.contactName || null,
      contactPhone: form.contactPhone || null,
      contactEmail: form.contactEmail || null,
      status: form.status,
      expireAt,
      remark: form.remark || null
    }
    if (isEdit.value) {
      await updateTenant(form.id, payload)
      ElMessage.success('更新成功')
    } else {
      await createTenant({ tenantCode: form.tenantCode, ...payload })
      ElMessage.success('创建成功')
    }
    dialogVisible.value = false
    load()
  } finally {
    saving.value = false
  }
}

function openProvision(row) {
  provisionTenantId.value = row.id
  provisionTenantName.value = row.tenantName || row.tenantCode
  Object.assign(provisionForm, {
    adminUsername: '',
    adminPassword: '',
    adminDisplayName: '',
    adminMobile: '',
    adminEmail: ''
  })
  provisionVisible.value = true
}

async function onProvision() {
  if (!(await validateOrWarn(provisionRef.value))) return
  provisioning.value = true
  try {
    const payload = {
      adminUsername: provisionForm.adminUsername || null,
      adminPassword: provisionForm.adminPassword,
      adminDisplayName: provisionForm.adminDisplayName,
      adminMobile: provisionForm.adminMobile || null,
      adminEmail: provisionForm.adminEmail || null
    }
    const view = await provisionTenant(provisionTenantId.value, payload)
    ElMessage.success(`开通成功：管理员 ${view.adminUsername}（角色 ${view.roleCode}）`)
    provisionVisible.value = false
    load()
  } catch (e) {
    /* 拦截器已统一提示（如已开通会返回冲突错误） */
  } finally {
    provisioning.value = false
  }
}

async function onToggle(row) {
  const enable = row.status === 'DISABLED'
  try {
    await toggleTenant(row.id, enable)
    ElMessage.success(enable ? '已启用' : '已禁用')
    load()
  } catch (e) {
    /* 拦截器已统一提示 */
  }
}

async function onDelete(row) {
  try {
    await removeTenant(row.id)
    ElMessage.success('已删除')
    load()
  } catch (e) {
    /* 拦截器已统一提示 */
  }
}

async function openOverview() {
  overviewVisible.value = true
  await loadOverview()
}

async function loadOverview() {
  overviewLoading.value = true
  try {
    overview.value = await getTenantOverview()
  } catch (e) {
    /* 拦截器已统一提示 */
  } finally {
    overviewLoading.value = false
  }
}

/** Map<String,Long> → [{ name, count }]，按行数降序，便于阅读。 */
function toPairs(map) {
  if (!map) return []
  return Object.entries(map)
    .map(([name, count]) => ({ name, count }))
    .sort((a, b) => b.count - a.count)
}

onMounted(load)
</script>

<style scoped>
.overview-stats {
  display: flex;
  flex-wrap: wrap;
  gap: 12px;
  margin-top: 12px;
}
.stat {
  flex: 1 1 120px;
  min-width: 120px;
  text-align: center;
  padding: 14px 8px;
  background: var(--el-fill-color-light, #f5f7fa);
  border-radius: 8px;
}
.stat-num {
  font-size: 22px;
  font-weight: 600;
  color: var(--el-text-color-primary, #303133);
  line-height: 1.2;
}
.stat-num.danger {
  color: var(--el-color-danger, #f56c6c);
}
.stat-label {
  margin-top: 4px;
  font-size: 12px;
  color: var(--el-text-color-secondary, #909399);
}
.mt-12 {
  margin-top: 12px;
}
</style>
