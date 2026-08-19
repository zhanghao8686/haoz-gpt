<script setup lang="ts">
import { computed } from 'vue'
import { Handle, Position, type NodeProps } from '@vue-flow/core'
import {
  Bot,
  BookOpen,
  CircleStop,
  GitBranch,
  Globe,
  Play,
  Trash2,
} from '@lucide/vue'
import {
  useWorkflowStore,
  type WorkflowNodeData,
  type WorkflowNodeKind,
} from '../../../stores/workflow'

const props = defineProps<NodeProps<WorkflowNodeData>>()
const workflowStore = useWorkflowStore()

const nodeIcon = computed(() => {
  const icons: Record<WorkflowNodeKind, typeof Play> = {
    start: Play,
    knowledge: BookOpen,
    llm: Bot,
    condition: GitBranch,
    http: Globe,
    end: CircleStop,
  }
  return icons[props.data.kind]
})

const hasInput = computed(() => props.data.kind !== 'start')
const hasOutput = computed(() => props.data.kind !== 'end')
const canDelete = computed(() => !['start', 'end'].includes(props.data.kind))

/**
 * 删除当前普通节点及其关联连线。
 */
function deleteNode(): void {
  workflowStore.removeNode(props.id)
}
</script>

<template>
  <article
    class="workflow-node"
    :class="[`workflow-node--${data.kind}`, { 'workflow-node--selected': selected }]"
  >
    <Handle
      v-if="hasInput"
      type="target"
      :position="Position.Left"
      :connectable="connectable"
      class="workflow-node__handle"
    />

    <header class="workflow-node__header">
      <span class="workflow-node__icon">
        <component :is="nodeIcon" :size="15" :stroke-width="1.9" />
      </span>
      <span class="workflow-node__title">
        <strong>{{ data.title }}</strong>
        <small>{{ data.subtitle }}</small>
      </span>
      <button
        v-if="canDelete"
        class="workflow-node__delete nodrag nopan"
        type="button"
        data-testid="delete-workflow-node"
        :title="`删除 ${data.title}`"
        :aria-label="`删除 ${data.title}`"
        @click.stop="deleteNode"
      >
        <Trash2 :size="14" />
      </button>
    </header>

    <div class="workflow-node__body">
      <div v-for="row in data.rows" :key="row.label" class="workflow-node__row">
        <span>{{ row.label }}</span>
        <span class="workflow-node__value" :class="`workflow-node__value--${row.tone ?? 'default'}`">
          {{ row.value }}
        </span>
      </div>
    </div>

    <Handle
      v-if="hasOutput"
      type="source"
      :position="Position.Right"
      :connectable="connectable"
      class="workflow-node__handle"
    />
  </article>
</template>

<style scoped>
.workflow-node {
  width: 210px;
  color: #2e3a38;
  background: #ffffff;
  border: 1px solid #d6dfdd;
  border-radius: 6px;
  box-shadow: var(--shadow-panel);
  transition:
    border-color 140ms ease,
    box-shadow 140ms ease,
    transform 140ms ease;
}

.workflow-node:hover {
  border-color: #b9c9c5;
}

.workflow-node--selected {
  border-color: var(--color-accent);
  box-shadow:
    0 0 0 2px rgba(51, 112, 255, 0.13),
    0 8px 18px rgba(22, 66, 60, 0.1);
}

.workflow-node__header {
  display: flex;
  align-items: flex-start;
  gap: 9px;
  padding: 11px 12px 9px;
  border-bottom: 1px solid #e4e9e8;
}

.workflow-node__icon {
  width: 28px;
  height: 28px;
  flex: 0 0 auto;
  display: grid;
  place-items: center;
  color: var(--color-accent-strong);
  background: var(--color-accent-soft);
  border-radius: 5px;
}

.workflow-node--knowledge .workflow-node__icon {
  color: #346e9c;
  background: #e9f1f7;
}

.workflow-node--condition .workflow-node__icon,
.workflow-node--end .workflow-node__icon {
  color: #a66d1d;
  background: #fff2dc;
}

.workflow-node--http .workflow-node__icon {
  color: #7552a3;
  background: #f1ebf8;
}

.workflow-node__title {
  min-width: 0;
  flex: 1;
}

.workflow-node__title strong,
.workflow-node__title small {
  display: block;
  overflow: hidden;
  text-overflow: ellipsis;
  white-space: nowrap;
}

.workflow-node__title strong {
  color: #2a3735;
  font-size: 12px;
  line-height: 1.2;
}

.workflow-node__title small {
  margin-top: 4px;
  color: #899693;
  font-size: 9px;
}

.workflow-node__delete {
  width: 24px;
  height: 24px;
  flex: 0 0 auto;
  display: grid;
  place-items: center;
  padding: 0;
  color: #8b9795;
  background: transparent;
  border: 0;
  border-radius: 4px;
  cursor: pointer;
}

.workflow-node__delete:hover,
.workflow-node__delete:focus-visible {
  color: #b44242;
  background: #fff0f0;
  outline: none;
}

.workflow-node__body {
  padding: 10px 12px 11px;
}

.workflow-node__row {
  min-height: 27px;
  display: flex;
  align-items: center;
  justify-content: space-between;
  gap: 8px;
  color: #556360;
  border-bottom: 1px solid #eef1f0;
  font-size: 10px;
}

.workflow-node__row:last-child {
  border-bottom: 0;
}

.workflow-node__value {
  max-width: 112px;
  overflow: hidden;
  color: #556360;
  text-overflow: ellipsis;
  white-space: nowrap;
}

.workflow-node__value--type {
  padding: 3px 5px;
  color: #6e7a78;
  background: #f0f3f2;
  border: 1px solid #e0e5e4;
  border-radius: 4px;
  font-size: 8px;
}

.workflow-node__value--variable {
  padding: 3px 5px;
  color: var(--color-accent-strong);
  background: var(--color-accent-soft);
  border: 1px solid #ceeae4;
  border-radius: 4px;
  font-size: 8px;
}

.workflow-node__handle {
  width: 11px;
  height: 11px;
  background: #ffffff;
  border: 2px solid var(--color-accent);
}
</style>
