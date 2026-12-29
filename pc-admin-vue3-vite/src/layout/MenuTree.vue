<template>
  <!-- 有子节点：渲染为可折叠的分组（分类），index 用完整路径保证唯一，不导航 -->
  <el-sub-menu v-if="safeChildren.length" :index="subMenuIndex">
    <template #title>
      <el-icon v-if="safeIcon"><component :is="safeIcon" /></el-icon>
      <span>{{ item.menuName }}</span>
    </template>
    <!-- 递归渲染子节点：传递祖先路径与深度防环、防重复 index -->
    <MenuTree
      v-for="child in safeChildren"
      :key="childKey(child)"
      :item="child"
      :ancestors="selfAncestors"
      :depth="depth + 1"
    />
  </el-sub-menu>

  <!-- 叶子节点：index 用 routePath 配合 el-menu 的 router 模式完成导航 -->
  <el-menu-item v-else :index="item.routePath || item.menuCode || childKey(item)">
    <el-icon v-if="safeIcon"><component :is="safeIcon" /></el-icon>
    <template #title>{{ item.menuName }}</template>
  </el-menu-item>
</template>

<script setup>
// 递归菜单组件：自身文件名即组件名（MenuTree），可在模板中自引用，支持任意深度菜单树。
import { computed } from 'vue'
import * as ElementPlusIconsVue from '@element-plus/icons-vue'

const MAX_DEPTH = 16

const props = defineProps({
  item: { type: Object, required: true },
  ancestors: { type: Array, default: () => [] },
  depth: { type: Number, default: 0 }
})

function childKey(node) {
  return String(node?.id ?? node?.menuCode ?? node?.routePath ?? '')
}

const selfAncestors = computed(() => [...props.ancestors, childKey(props.item)])
const subMenuIndex = computed(() => `sub:${selfAncestors.value.join('/')}`)

/** 过滤祖先环、重复节点与超深层级，避免 Element Plus index 冲突与递归爆栈。 */
const safeChildren = computed(() => {
  if (props.depth >= MAX_DEPTH || !Array.isArray(props.item.children)) return []
  const seen = new Set(props.ancestors)
  const out = []
  for (const child of props.item.children) {
    const key = childKey(child)
    if (!key || seen.has(key)) continue
    seen.add(key)
    out.push(child)
  }
  return out
})

/**
 * 图标名合法性校验：仅当 icon 是 Element Plus 图标库真实导出的组件名时才渲染。
 *
 * <p>数据库中的 icon 为自由文本（历史上存在手输错名、迁移遗留空值等情况），
 * 直接 {@code <component :is>} 未注册名会触发 Vue 运行时告警且该图标静默丢失。
 * 此处做一次白名单收敛：非法/缺失一律不渲染图标（仅显示文字），保证侧边栏稳定。
 */
const safeIcon = computed(() => {
  const name = props.item.icon
  return name && Object.prototype.hasOwnProperty.call(ElementPlusIconsVue, name) ? name : null
})
</script>
