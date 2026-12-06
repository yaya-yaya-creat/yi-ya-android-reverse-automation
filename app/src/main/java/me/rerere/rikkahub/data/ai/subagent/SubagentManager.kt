package me.rerere.rikkahub.data.ai.subagent

import android.app.PendingIntent
import android.content.Context
import android.util.Log
import androidx.core.app.NotificationCompat
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.ProcessLifecycleOwner
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.TimeoutCancellationException
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeout
import me.rerere.ai.agent.AgentEvent
import me.rerere.ai.agent.AgentFinishReason
import me.rerere.ai.agent.AgentHooks
import me.rerere.ai.agent.AgentRequest
import me.rerere.ai.agent.runAgent
import me.rerere.ai.core.MessageRole
import me.rerere.ai.ui.UIMessage
import me.rerere.ai.ui.UIMessagePart
import me.rerere.rikkahub.CHAT_COMPLETED_NOTIFICATION_CHANNEL_ID
import me.rerere.rikkahub.conversationIntent
import me.rerere.rikkahub.service.ChatGenerationForegroundService
import me.rerere.rikkahub.service.SessionActivity
import me.rerere.rikkahub.utils.sendNotification
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicInteger
import kotlin.math.abs
import kotlin.uuid.Uuid

private const val TAG = "SubagentManager"

/** 单个子代理最多跑几轮「模型 + 工具」，防止父子互相追问死循环 */
private const val MAX_ROUNDS = 20

/** 单个子代理总时长上限 */
private const val TOTAL_TIMEOUT_MS = 30L * 60 * 1000

/**
 * 子代理注册表 + 调度器。
 *
 * 只负责生命周期和状态广播，不依赖 ChatRequestFactory / ChatToolFactory：
 * 请求怎么组装、工具给哪些，由调用方通过 [start] 的 [buildRun] 闭包传进来，
 * 这样 Koin 里不会出现三角依赖。
 *
 * 跑的时候占一个前台服务句柄，所以切后台、息屏都不会被系统回收；
 * 跑完发系统通知，通知点开直达对应的会话。
 */
class SubagentManager(
    private val context: Context,
) {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val agents = ConcurrentHashMap<String, SubagentInstance>()
    private val counter = AtomicInteger(0)

    private val _snapshots = MutableStateFlow<Map<String, SubagentSnapshot>>(emptyMap())
    val snapshots: StateFlow<Map<String, SubagentSnapshot>> = _snapshots.asStateFlow()

    /** 已运行的子代理数量，用来给并发上限做闸门 */
    fun activeCount(conversationId: Uuid? = null): Int = agents.values.count { inst ->
        (conversationId == null || inst.conversationId == conversationId) &&
            (inst.status == SubagentStatus.RUNNING || inst.status == SubagentStatus.IDLE)
    }

    fun list(conversationId: Uuid? = null): List<SubagentSnapshot> = agents.values
        .filter { conversationId == null || it.conversationId == conversationId }
        .sortedBy { it.startedAt }
        .map { it.snapshot() }

    fun snapshot(id: String): SubagentSnapshot? = agents[id]?.snapshot()

    /**
     * 子代理把消息送回父会话的通道。
     *
     * 由 ChatService 在启动时绑定到对应会话的 ConversationInbox.post：
     * 父代理正在跑时这条通知会插进下一步请求，空闲时单独开一轮。
     */
    var parentNotifier: ((conversationId: Uuid, title: String, text: String) -> Unit)? = null

    fun postToParent(conversationId: Uuid, title: String, text: String) {
        parentNotifier?.invoke(conversationId, title, text)
    }

    fun messages(id: String): List<UIMessage> = agents[id]?.messages?.toList() ?: emptyList()

    /**
     * 启动一个子代理，立即返回快照，不等它跑完。
     *
     * [buildRun] 在子代理自己的协程里调用，负责把 [SubagentInstance] 变成一次 runAgent 需要的请求和钩子；
     * 收件箱的消费由调用方在 hooks.pendingParts() 里完成。
     */
    fun start(
        conversationId: Uuid,
        description: String,
        prompt: String,
        depth: Int,
        buildRun: suspend (SubagentInstance) -> Pair<AgentRequest, AgentHooks>,
        onNotice: (id: String, description: String, text: String) -> Unit,
        modelId: Uuid? = null,
        modelLabel: String = "",
        maxSteps: Int = 40,
        toolFilter: List<String>? = null,
        snapshotProvider: (suspend () -> Map<String, Long>)? = null,
    ): SubagentSnapshot {
        val id = "agent-" + (counter.incrementAndGet())
        val inst = SubagentInstance(
            id = id,
            description = description,
            prompt = prompt,
            conversationId = conversationId,
            depth = depth,
        )
        inst.modelId = modelId
        inst.modelLabel = modelLabel
        inst.maxSteps = maxSteps.coerceIn(1, 200)
        inst.toolFilter = toolFilter
        inst.snapshotProvider = snapshotProvider
        agents[id] = inst
        emit()
        Log.i(TAG, "start subagent id=" + id + " depth=" + depth + " desc=" + description)

        inst.buildRun = buildRun
        inst.onNotice = onNotice
        launchRun(inst)
        return inst.snapshot()
    }

    /** 起一个运行协程；复活时复用同一份 buildRun 与 onNotice */
    private fun launchRun(inst: SubagentInstance) {
        val buildRun = inst.buildRun ?: return
        val onNotice = inst.onNotice
        acquireForeground(inst)
        inst.job = scope.launch {
            // 开跑前拍一次快照，收尾时对比出这个代理到底动了哪些文件
            runCatching { inst.initialSnapshot = inst.snapshotProvider?.invoke() }
            try {
                withTimeout(TOTAL_TIMEOUT_MS) { runToCompletion(inst, buildRun) }
            } catch (e: TimeoutCancellationException) {
                inst.status = SubagentStatus.FAILED
                inst.error = "超时（" + (TOTAL_TIMEOUT_MS / 60000) + " 分钟）"
                Log.w(TAG, "subagent " + inst.id + " timed out")
            } catch (e: CancellationException) {
                inst.status = SubagentStatus.CANCELLED
                Log.i(TAG, "subagent " + inst.id + " cancelled")
            } catch (e: Exception) {
                inst.status = SubagentStatus.FAILED
                inst.error = e.message ?: e::class.simpleName
                Log.e(TAG, "subagent " + inst.id + " failed", e)
            } finally {
                inst.finishedAt = System.currentTimeMillis()
                val tail = when (inst.status) {
                    SubagentStatus.DONE -> "完成"
                    SubagentStatus.FAILED -> "失败：" + (inst.error ?: "未知错误")
                    SubagentStatus.CANCELLED -> "已取消"
                    else -> "结束"
                }
                emit()
                releaseForeground(inst)
                val changes = workspaceChanges(inst)
                if ((inst.status == SubagentStatus.DONE || inst.status == SubagentStatus.FAILED) && onNotice != null) {
                    onNotice.invoke(inst.id, inst.description, tail + "\n" + inst.preview + changes)
                }
                if (inst.status == SubagentStatus.DONE || inst.status == SubagentStatus.FAILED) {
                    notifyFinished(inst, tail, changes)
                }
            }
        }
    }

    /** 读一个代理的完整配置，用来复制给新代理 */
    fun configOf(id: String): SubagentConfig? = agents[id]?.let { inst ->
        SubagentConfig(
            modelId = inst.modelId,
            modelLabel = inst.modelLabel,
            maxSteps = inst.maxSteps,
            toolFilter = inst.toolFilter,
        )
    }

    /** 换模型：运行中的子代理下一轮就用新的，历史不动 */
    fun setModel(id: String, modelId: Uuid?, label: String): Boolean {
        val inst = agents[id] ?: return false
        inst.modelId = modelId
        inst.modelLabel = label
        emit()
        Log.i(TAG, "subagent " + id + " model -> " + (label.ifBlank { "inherit" }))
        return true
    }

    /** 改单轮步数上限 */
    fun setMaxSteps(id: String, steps: Int): Boolean {
        val inst = agents[id] ?: return false
        inst.maxSteps = steps.coerceIn(1, 200)
        emit()
        return true
    }

    /** 改工具白名单；传 null 恢复全部可用 */
    fun setToolFilter(id: String, tools: List<String>?): Boolean {
        val inst = agents[id] ?: return false
        inst.toolFilter = tools
        emit()
        return true
    }

    /** 父代理或用户发消息给子代理；子代理正在跑时会在下一步请求模型前收到 */
    fun send(id: String, content: String): Boolean {
        val inst = agents[id] ?: return false
        if (inst.status == SubagentStatus.DONE || inst.status == SubagentStatus.CANCELLED) return false
        return inst.inbox.trySend(content).isSuccess
    }

    fun cancel(id: String): Boolean {
        val inst = agents[id] ?: return false
        inst.job?.cancel()
        return true
    }

    fun cancelAll(conversationId: Uuid? = null) {
        agents.values
            .filter { conversationId == null || it.conversationId == conversationId }
            .forEach { it.job?.cancel() }
    }

    /** 会话删除时把记录一起清掉，避免快照越积越多 */
    fun forget(conversationId: Uuid) {
        agents.values
            .filter { it.conversationId == conversationId && it.status != SubagentStatus.RUNNING }
            .forEach { agents.remove(it.id) }
        emit()
    }

    /** 占一个前台服务句柄；失败不影响子代理本身继续跑 */
    private fun acquireForeground(inst: SubagentInstance) {
        runCatching {
            ChatGenerationForegroundService.acquire(
                context = context,
                generationId = inst.fgsId,
                conversationId = inst.conversationId,
                activity = SessionActivity.Generating,
            )
        }.onFailure { Log.w(TAG, "acquire foreground failed: " + it.message) }
    }

    private fun releaseForeground(inst: SubagentInstance) {
        runCatching {
            ChatGenerationForegroundService.release(context, inst.fgsId)
        }.onFailure { Log.w(TAG, "release foreground failed: " + it.message) }
    }

    /**
     * 对比开跑前后的工作区快照，给出这个代理动了哪些文件。
     * 父代理拿到这段就知道该不该让下一个代理碰同样的路径。
     */
    private suspend fun workspaceChanges(inst: SubagentInstance): String {
        val before = inst.initialSnapshot ?: return ""
        val provider = inst.snapshotProvider ?: return ""
        val after = runCatching { provider() }.getOrNull() ?: return ""
        val added = mutableListOf<String>()
        val modified = mutableListOf<String>()
        var deleted = 0
        after.forEach { (path, sig) ->
            val old = before[path]
            when {
                old == null -> added.add(path)
                old != sig -> modified.add(path)
            }
        }
        before.keys.filterNot { it in after }.forEach { deleted++ }
        if (added.isEmpty() && modified.isEmpty() && deleted == 0) return ""
        return buildString {
            append("\n工作区改动：")
            if (added.isNotEmpty()) append("新增 ").append(added.size).append(" 个  ")
            if (modified.isNotEmpty()) append("修改 ").append(modified.size).append(" 个  ")
            if (deleted > 0) append("删除 ").append(deleted).append(" 个")
            append("\n")
            (added.take(8) + modified.take(8)).forEach { append("  ").append(it).append("\n") }
        }
    }

    /** 跑完发系统通知；App 就在前台时不打扰 */
    private fun notifyFinished(inst: SubagentInstance, tail: String, changes: String) {
        runCatching {
            val state = ProcessLifecycleOwner.get().lifecycle.currentState
            if (state.isAtLeast(Lifecycle.State.STARTED)) return
            val snap = inst.snapshot()
            val usage = if (snap.totalTokens > 0) {
                " · " + snap.totalTokens + " tokens"
            } else {
                ""
            }
            context.sendNotification(
                channelId = CHAT_COMPLETED_NOTIFICATION_CHANNEL_ID,
                notificationId = 3100 + abs(inst.id.hashCode() % 500),
            ) {
                title = inst.id + " " + tail + "：" + inst.description
                content = snap.preview.ifBlank { "没有输出" } + usage + (if (changes.isNotBlank()) "（有工作区改动）" else "")
                autoCancel = true
                useDefaults = true
                category = NotificationCompat.CATEGORY_MESSAGE
                contentIntent = PendingIntent.getActivity(
                    context,
                    inst.conversationId.hashCode(),
                    conversationIntent(context, inst.conversationId.toString()),
                    PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
                )
            }
        }.onFailure { Log.w(TAG, "notify finished failed: " + it.message) }
    }

    private suspend fun runToCompletion(
        inst: SubagentInstance,
        buildRun: suspend (SubagentInstance) -> Pair<AgentRequest, AgentHooks>,
    ) {
        inst.messages += UIMessage(
            role = MessageRole.USER,
            parts = listOf(UIMessagePart.Text(inst.prompt)),
        )
        while (inst.round < MAX_ROUNDS) {
            inst.round++
            inst.status = SubagentStatus.RUNNING
            emit()

            val (request, hooks) = buildRun(inst)
            var lastText = ""
            runAgent(request, hooks).flowOn(Dispatchers.IO).collect { event ->
                when (event) {
                    is AgentEvent.MessageUpdated -> {
                        val msg = event.message
                        // 同一轮的助手消息 id 固定，每次更新整条替换
                        val idx = inst.messages.indexOfFirst { it.id == msg.id }
                        if (idx >= 0) {
                            inst.messages[idx] = msg
                        } else {
                            inst.messages.add(msg)
                        }
                        lastText = msg.toText()
                        inst.step = msg.stepCount ?: inst.step
                        inst.preview = lastText.replace('\n', ' ').take(120)
                        emit()
                    }

                    is AgentEvent.Retrying -> {
                        inst.lastTool = "retrying(" + event.attempt.retry + "/" + event.attempt.maxRetries + ")"
                        emit()
                    }

                    is AgentEvent.Finished -> {
                        Log.i(TAG, "subagent " + inst.id + " round=" + inst.round + " finish=" + event.reason)
                        if (event.reason is AgentFinishReason.AwaitingApproval) {
                            throw IllegalStateException("子代理遇到需要审批的工具调用，已中止")
                        }
                    }
                }
            }

            inst.status = SubagentStatus.IDLE
            emit()

            // 一轮结束：收件箱还有指令就接着跑，没有就收工
            val next = inst.inbox.tryReceive().getOrNull() ?: break
            inst.messages += UIMessage(
                role = MessageRole.USER,
                parts = listOf(UIMessagePart.Text(next)),
            )
        }
        inst.status = SubagentStatus.DONE
        emit()
    }

    private fun emit() {
        _snapshots.value = agents.values.associate { it.id to it.snapshot() }
    }
}
