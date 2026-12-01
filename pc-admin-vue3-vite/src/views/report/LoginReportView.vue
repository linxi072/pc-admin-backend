<template>
  <ReportPanel
    type="LOGIN"
    :title="'登录统计'"
  />
</template>

<script setup>
// 登录统计（原「报表管理」LOGIN 页签，V24 起独立为菜单页）：登录次数 / 活跃用户趋势 / 异常登录记录

import ReportPanel from '@/components/ReportPanel.vue'
</script>
