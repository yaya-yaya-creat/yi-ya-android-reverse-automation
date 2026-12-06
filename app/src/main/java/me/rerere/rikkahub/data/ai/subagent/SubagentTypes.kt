package me.rerere.rikkahub.data.ai.subagent

import kotlinx.coroutines.Job
import kotlinx.coroutines.channels.Channel
import kotlinx.serialization.Serializable
import me.rerere.ai.agent.AgentHooks
import me.rerere.ai.agent.AgentRequest
import me.rerere.ai.ui.UIMessage
import kotlin.uuid.Uuid

/** 子代理的生命周期状态，标题栏胶囊和详情页都读这个 */
enum class SubagentStatus {
    /** 正在请求模型或执行工具 */
    RUNNING,

    /** 一轮跑完了，等父代理或用户给新指令 */
    IDLE,

    /** 正常结束，结论已经回传父代理 */
    DONE,

    /** 抛异常结束 */
    FAILED,

    /** 被父代理或用户取消 */
    CANCELLED,
}

/** 对外暴露的快照，UI 只读这个，不碰内部可变状态 */
@Serializable
data class SubagentSnapshot(
    val id: String,
    val description: String,
    val status: SubagentStatus,
    val round: Int,
    val step: Int,
    val lastTool: String?,
    val preview: String,
    val conversationId: String,
    val startedAt: Long,
    val finishedAt: Long? = null,
    val error: String? = null,
    /** 当前使用的模型名，空表示继承父代理 */
    val modelName: String = "",
    /** 单轮最多请求模型几次 */
    val maxSteps: Int = 40,
    val promptTokens: Int = 0,
    val completionTokens: Int = 0,
    val totalTokens: Int = 0,
)

/** 可复制的配置：派新代理时用 from 继承上一个的全部设置 */
data class SubagentConfig(
    val modelId: Uuid?,
    val modelLabel: String,
    val maxSteps: Int,
    val toolFilter: List<String>?,
)

/** 内部实例：一条独立的消息历史 + 一个收件箱 + 一个 Job */
class SubagentInstance internal constructor(
    val id: String,
    val description: String,
    val prompt: String,
    val conversationId: Uuid,
    val depth: Int,
    /** 前台服务句柄：跑的时候占一个，结束释放，进程才不会被系统回收 */
    val fgsId: Uuid = Uuid.random(),
    /** 父代理发来的消息，等待在下一步请求模型前插入 */
    val inbox: Channel<String> = Channel(Channel.UNLIMITED),
    /** 子代理自己的对话历史，父代理的消息也追加在这里 */
    val messages: MutableList<UIMessage> = mutableListOf(),
) {
    var status: SubagentStatus = SubagentStatus.RUNNING
    var round: Int = 0
    var step: Int = 0
    var lastTool: String? = null
    var preview: String = ""
    var startedAt: Long = System.currentTimeMillis()
    var finishedAt: Long? = null
    var error: String? = null
    var job: Job? = null

    /** 运行时可改的模型；null 表示继承父代理或全局子代理模型 */
    var modelId: Uuid? = null

    /** 当前模型的显示名，只用于展示 */
    var modelLabel: String = ""

    /** 单轮最多请求模型几次，防止一个代理跑飞 */
    var maxSteps: Int = 40

    /** 允许使用的工具名白名单；null 表示全部可用 */
    var toolFilter: List<String>? = null

    /** 开跑前的工作区快照：路径 → size+updatedAt 指纹，结束时用来算改动 */
    var initialSnapshot: Map<String, Long>? = null

    /** 拍快照的回调，start 时写入 */
    var snapshotProvider: (suspend () -> Map<String, Long>)? = null

    /** 复活（已完成后再收到消息）时重建请求用；start 时写入 */
    var buildRun: (suspend (SubagentInstance) -> Pair<AgentRequest, AgentHooks>)? = null

    /** 收尾时回传父会话的回调；start 时写入 */
    var onNotice: ((id: String, description: String, text: String) -> Unit)? = null

    fun snapshot(): SubagentSnapshot = SubagentSnapshot(
        id = id,
        description = description,
        status = status,
        round = round,
        step = step,
        lastTool = lastTool,
        preview = preview,
        conversationId = conversationId.toString(),
        startedAt = startedAt,
        finishedAt = finishedAt,
        error = error,
        modelName = modelLabel,
        maxSteps = maxSteps,
        // 把所有轮次的用量加起来；同一条消息被多次更新时只取它最新的 usage
        promptTokens = messages.sumOf { it.usage?.promptTokens ?: 0 },
        completionTokens = messages.sumOf { it.usage?.completionTokens ?: 0 },
        totalTokens = messages.sumOf { it.usage?.totalTokens ?: 0 },
    )
}
