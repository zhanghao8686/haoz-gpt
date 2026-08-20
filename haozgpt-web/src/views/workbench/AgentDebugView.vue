<script setup lang="ts">
import { computed, inject, nextTick, onBeforeUnmount, ref } from 'vue'
import { Bot, PanelRightOpen, Workflow } from '@lucide/vue'
import { useRouter } from 'vue-router'
import ChatComposer from '../../components/chat/ChatComposer.vue'
import ChatMessageList from '../../components/chat/ChatMessageList.vue'
import CitationSourceDrawer from '../../components/chat/CitationSourceDrawer.vue'
import RunTransparencyPanel from '../../components/chat/RunTransparencyPanel.vue'
import {
  citationElementId,
  citationKey,
  createAssistantMessage,
  useAgentRun,
  type ChatCitation,
  type ChatMessage,
} from '../../composables/useAgentRun'
import { agentContextKey } from './agentContext'

const agentContext = inject(agentContextKey)
const router = useRouter()
const messages = ref<ChatMessage[]>([])
const draftMessage = ref('')
const runPanelOpen = ref(false)
const sourceCitations = ref<ChatCitation[]>([])
const runner = useAgentRun()
const sessionId = createSessionId()
let messageSequence = 0
const canReturnToWorkflow = computed(() =>
  runner.run.errorType === 'workflow-invalid' || Boolean(runner.run.failedNodeId),
)

/**
 * 创建当前调试页面使用的连续会话标识。
 *
 * @return 调试会话标识
 */
function createSessionId(): string {
  return typeof crypto.randomUUID === 'function'
    ? crypto.randomUUID()
    : `debug-${Date.now()}-${Math.random().toString(16).slice(2)}`
}

/**
 * 使用当前 Agent 草稿发送一条调试消息。
 *
 * @param content 用户消息
 */
async function sendMessage(content: string): Promise<void> {
  const agent = agentContext?.agent.value
  if (!agent || runner.isRunning.value) {
    return
  }
  messageSequence += 1
  const userMessage: ChatMessage = {
    id: `debug-user-${messageSequence}`,
    role: 'user',
    content,
    status: 'completed',
    citations: [],
  }
  messageSequence += 1
  const assistantMessage = createAssistantMessage(`debug-assistant-${messageSequence}`)
  messages.value.push(userMessage, assistantMessage)
  const reactiveAssistantMessage = messages.value[messages.value.length - 1]
  await runner.start({
    endpoint: `/api/admin/v1/agents/${agent.id}/debug-runs`,
    body: {
      message: content,
      sessionId,
    },
    assistantMessage: reactiveAssistantMessage,
  })
}

/**
 * 使用失败回答对应的原问题重新调试。
 *
 * @param messageId 失败助手消息标识
 */
async function retryMessage(messageId: string): Promise<void> {
  const failedIndex = messages.value.findIndex(message => message.id === messageId)
  const userMessage = failedIndex > 0 ? messages.value[failedIndex - 1] : undefined
  if (userMessage?.role === 'user') {
    await sendMessage(userMessage.content)
  }
}

/**
 * 返回当前 Agent 工作流，并携带可定位的失败信息。
 */
async function returnToWorkflow(): Promise<void> {
  const agent = agentContext?.agent.value
  if (!agent) {
    return
  }
  const query: Record<string, string> = {}
  if (runner.run.failedNodeId) {
    query.focusNode = runner.run.failedNodeId
  }
  if (runner.run.errorType === 'workflow-invalid') {
    query.workflowIssue = 'workflow-invalid'
  }
  await router.push({
    path: `/workbench/agents/${agent.id}/workflow`,
    query,
  })
}

/**
 * 打开回答引用的文件分片弹窗。
 *
 * @param citation 回答引用
 * @param messageId 引用所属消息标识
 * @param citations 同一文件的全部引用分片
 */
function openCitationSource(
  citation: ChatCitation,
  _messageId: string,
  citations: ChatCitation[],
): void {
  sourceCitations.value = citations.length ? citations : [citation]
  runPanelOpen.value = false
}

/**
 * 打开回答对应的运行摘要。
 *
 * @param _messageId 消息标识
 * @param _runId 运行主键
 */
function openMessageRunDetail(_messageId: string, _runId?: number): void {
  runPanelOpen.value = true
}

/**
 * 从运行详情引用返回最近一条包含该来源的回答。
 *
 * @param citation 运行引用
 * @param citations 同一文件的全部引用分片
 */
async function selectMessageCitation(
  citation: ChatCitation,
  citations: ChatCitation[],
): Promise<void> {
  const key = citationKey(citation)
  const matchingMessages = [...messages.value].reverse().filter(item =>
    item.citations.some(existing => citationKey(existing) === key))
  const message = matchingMessages.find(item => item.runId === runner.run.runId)
    ?? matchingMessages[0]
  if (!message) {
    return
  }
  sourceCitations.value = citations.length ? citations : [citation]
  runPanelOpen.value = false
  await nextTick()
  const target = document.getElementById(
    citationElementId(`message-${message.id}`, citation),
  )
  target?.scrollIntoView({ block: 'nearest' })
}

onBeforeUnmount(runner.stop)
</script>

<template>
  <section class="agent-debug">
    <header>
      <span><Bot :size="17" /></span>
      <div>
        <strong>调试 {{ agentContext?.agent.value?.name }}</strong>
        <small>运行当前草稿，正式门户仍使用已发布版本</small>
      </div>
      <button
        type="button"
        title="打开运行详情"
        aria-label="打开运行详情"
        @click="runPanelOpen = true"
      >
        <PanelRightOpen :size="18" />
      </button>
    </header>

    <div class="agent-debug__workspace">
      <div class="agent-debug__conversation">
        <ChatMessageList
          :messages="messages"
          empty-title="测试当前 Agent 草稿"
          empty-description="发送问题，检查回答、工作流节点和知识库引用。"
          @retry="retryMessage"
          @open-run-detail="openMessageRunDetail"
          @select-citation="openCitationSource"
        />
        <button
          v-if="canReturnToWorkflow"
          class="agent-debug__workflow-return"
          type="button"
          data-testid="return-to-workflow"
          @click="returnToWorkflow"
        >
          <Workflow :size="15" />
          返回工作流定位问题
        </button>
        <ChatComposer
          v-model="draftMessage"
          :running="runner.isRunning.value"
          :disabled="!agentContext?.agent.value"
          placeholder="输入一条消息调试当前草稿"
          @send="sendMessage"
          @stop="runner.stop"
        />
      </div>
      <RunTransparencyPanel
        :run="runner.run"
        :open="runPanelOpen"
        @close="runPanelOpen = false"
        @select-citation="selectMessageCitation"
      />
      <CitationSourceDrawer
        :citations="sourceCitations"
        :open="sourceCitations.length > 0"
        @close="sourceCitations = []"
      />
    </div>
  </section>
</template>

<style scoped>
.agent-debug {
  width: 100%;
  height: 100%;
  min-width: 0;
  min-height: 0;
  display: grid;
  grid-template-rows: 58px minmax(0, 1fr);
  overflow: hidden;
  background: #f7f9fc;
}

.agent-debug > header {
  min-width: 0;
  display: grid;
  grid-template-columns: 34px minmax(0, 1fr) 34px;
  align-items: center;
  gap: 9px;
  padding: 0 15px;
  background: #ffffff;
  border-bottom: 1px solid var(--color-line);
}

.agent-debug > header > span {
  width: 34px;
  height: 34px;
  display: grid;
  place-items: center;
  color: #17685f;
  background: #e3f4f0;
  border-radius: 7px;
}

.agent-debug header strong,
.agent-debug header small {
  display: block;
}

.agent-debug header strong {
  font-size: 12px;
}

.agent-debug header small {
  margin-top: 3px;
  color: var(--color-subtle);
  font-size: 9px;
}

.agent-debug header button {
  width: 34px;
  height: 34px;
  display: none;
  place-items: center;
  color: #596679;
  background: #ffffff;
  border: 1px solid var(--color-line);
  border-radius: 6px;
}

.agent-debug__workspace {
  position: relative;
  min-width: 0;
  min-height: 0;
  display: grid;
  grid-template-columns: minmax(0, 1fr) 300px;
  overflow: hidden;
}

.agent-debug__conversation {
  min-width: 0;
  min-height: 0;
  display: grid;
  grid-template-rows: minmax(0, 1fr) auto;
}

.agent-debug__workflow-return {
  min-height: 38px;
  display: inline-flex;
  align-items: center;
  justify-content: center;
  gap: 7px;
  padding: 0 14px;
  color: #963b35;
  background: #fff4f2;
  border: 0;
  border-top: 1px solid #efcfcb;
  font-size: 10px;
  font-weight: 700;
}

@media (max-width: 1100px) {
  .agent-debug__workspace {
    display: block;
  }

  .agent-debug__conversation {
    height: 100%;
  }

  .agent-debug header button {
    display: grid;
  }
}
</style>
