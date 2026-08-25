<script setup lang="ts">
import ToolSkillView from '../agent/ToolSkillView.vue'
import ToolCallAuditPanel from './ToolCallAuditPanel.vue'
</script>

<template>
  <main class="tool-management">
    <nav aria-label="工具管理视图">
      <RouterLink to="/workbench/tools">工具定义</RouterLink>
      <RouterLink to="/workbench/tools/audit">调用审计</RouterLink>
    </nav>
    <ToolCallAuditPanel v-if="$route.name === 'workbench-tool-audit'" />
    <ToolSkillView v-else resource="tools" />
  </main>
</template>

<style scoped>
.tool-management {
  height: 100%;
  min-height: 0;
  overflow: auto;
  background: #f7f9fc;
}

.tool-management > nav {
  position: sticky;
  top: 0;
  z-index: 5;
  display: flex;
  gap: 5px;
  padding: 10px 18px;
  background: #ffffff;
  border-bottom: 1px solid var(--color-line);
}

.tool-management > nav a {
  min-height: 30px;
  display: inline-flex;
  align-items: center;
  padding: 0 10px;
  color: #667085;
  border-radius: 5px;
  font-size: 9px;
  font-weight: 700;
  text-decoration: none;
}

.tool-management > nav a.router-link-exact-active {
  color: #255fd6;
  background: #edf3ff;
}
</style>
