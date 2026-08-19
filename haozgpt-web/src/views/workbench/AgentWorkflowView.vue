<script setup lang="ts">
import { computed, inject } from 'vue'
import { storeToRefs } from 'pinia'
import { onBeforeRouteLeave, useRoute } from 'vue-router'
import { useWorkflowStore } from '../../stores/workflow'
import WorkflowWorkbench from '../agent/WorkflowWorkbench.vue'
import { agentContextKey } from './agentContext'

const agentContext = inject(agentContextKey)
const route = useRoute()
const { isDirty } = storeToRefs(useWorkflowStore())
const focusNodeId = computed(() => {
  const value = route.query.focusNode
  return Array.isArray(value) ? value[0] ?? '' : value ?? ''
})
const workflowIssue = computed(() => {
  const value = route.query.workflowIssue
  return Array.isArray(value) ? value[0] ?? '' : value ?? ''
})

onBeforeRouteLeave(() =>
  !isDirty.value
  || confirm('工作流还有未保存修改，确定离开当前页面吗？'),
)
</script>

<template>
  <WorkflowWorkbench
    v-if="agentContext?.agent.value"
    :agent="agentContext.agent.value"
    :focus-node-id="focusNodeId"
    :workflow-issue="workflowIssue"
  />
</template>
