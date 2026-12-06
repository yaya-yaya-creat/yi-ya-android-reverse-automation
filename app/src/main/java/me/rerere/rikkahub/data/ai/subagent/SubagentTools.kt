package me.rerere.rikkahub.data.ai.subagent

import kotlinx.coroutines.delay
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import me.rerere.ai.agent.AgentHooks
import me.rerere.ai.agent.AgentRequest
import me.rerere.ai.core.InputSchema
import me.rerere.ai.core.Tool
import me.rerere.ai.provider.Model
import me.rerere.ai.provider.ProviderSetting
import me.rerere.ai.ui.UIMessage
import me.rerere.ai.ui.UIMessagePart
import me.rerere.rikkahub.data.ai.ChatTurnContext
import me.rerere.rikkahub.data.datastore.Settings
import me.rerere.rikkahub.data.model.Assistant
import me.rerere.workspace.WorkspaceFileEntry
import kotlin.uuid.Uuid

/** 同时跑的子代理上限，手机上再多就是抢内存 */
const val MAX_CONCURRENT_SUBAGENTS = 3

/** 子代理还能不能再派子代理的最大深度 */
const val MAX_SUBAGENT_DEPTH = 3

private const val SUBAGENT_SYSTEM_PROMPT = """你是一个子代理，由主代理派来独立完成一件任务。

规则：
- 你看不到主代理的对话历史，只有下面这份任务说明；工作区、工具和权限与主代理相同。
- 自己动手做完，不要反问「你希望我怎么做」。
- 需要主代理提供信息、或者方向需要确认时，用 ask_parent 提问，然后先推进其它不依赖它的部分。
- 中途如果判断任务已经没意义，直接说明原因收尾。
- 收尾时给出可直接使用的结论：做了什么、发现了什么、下一步建议。不要写「我完成了」这类空话。
- 主代理会把你的结论转述给用户，所以输出要结构化、不要含糊。"""

/**
 * 一次父代理运行中，子代理需要的全部上下文。
 *
 * [buildTools] 和 [buildAgent] 用闭包传入，是为了不让子代理管理器直接依赖
 * ChatToolFactory / ChatRequestFactory，避免 Koin 三角依赖。
 */
class SubagentParent(
    val settings: Settings,
    val assistant: Assistant,
    val model: Model,
    val providerSetting: ProviderSetting,
    val conversationId: Uuid,
    val workspaceCwd: String?,
    /** 当前深度：父代理是 0 */
    val depth: Int,
    /** 给某个深度的代理构建工具集；[inst] 非空表示这是子代理自己，可以追加 ask_parent */
    val buildTools: suspend (depth: Int, inst: SubagentInstance?) -> List<Tool>,
    /** 列工作区某个目录的文件；工作区不可用时返回空表 */
    val listWorkspaceFiles: suspend (path: String) -> List<WorkspaceFileEntry> = { emptyList() },

    /** 组装一次 runAgent 的请求与钩子 */
    val buildAgent: (
        turn: ChatTurnContext,
        messages: List<UIMessage>,
        takePendingParts: suspend () -> List<UIMessagePart>,
    ) -> Pair<AgentRequest, AgentHooks>,
)

/** 子代理实际使用的模型：代理自己的 override 优先，其次全局子代理模型，最后继承父代理 */
fun SubagentParent.resolveModel(overrideId: Uuid? = null): Pair<Model, ProviderSetting> {
    val id = overrideId ?: settings.subagentModelId
    if (id != null) {
        settings.providers.forEach { provider ->
            val found = provider.models.firstOrNull { it.id == id }
            if (found != null) return found to provider
        }
    }
    return model to providerSetting
}

/** 按显示名或 id 找一个模型，用来让模型自己指名换哪个 */
fun SubagentParent.findModel(key: String): Pair<Model, ProviderSetting>? {
    if (key.isBlank()) return null
    settings.providers.forEach { provider ->
        provider.models.forEach { candidate ->
            if (candidate.displayName.equals(key, ignoreCase = true) || candidate.id.toString() == key) {
                return candidate to provider
            }
        }
    }
    return null
}

/** 按 id 精确找模型，找不到返回 null，不回退父代理 */
fun SubagentParent.findModelById(id: Uuid): Pair<Model, ProviderSetting>? {
    settings.providers.forEach { provider ->
        val found = provider.models.firstOrNull { it.id == id }
        if (found != null) return found to provider
    }
    return null
}

/** 当前可用的模型清单，给模型自己挑 */
fun SubagentParent.availableModels(): List<String> =
    settings.providers.filter { it.enabled }
        .flatMap { provider -> provider.models.map { it.displayName + " (" + provider.name + ")" } }
        .distinct()

/**
 * 广度优先遍历工作区，给子代理算「这次动了哪些文件」用。
 *
 * 深度和文件数都设了上限：工作区可能是整个 rootfs，无上限会拖死。
 */
suspend fun listWorkspaceTree(
    list: suspend (path: String) -> List<WorkspaceFileEntry>,
    root: String,
    maxDepth: Int = 3,
    maxFiles: Int = 400,
): List<WorkspaceFileEntry> {
    val files = mutableListOf<WorkspaceFileEntry>()
    var queue = listOf(root to 0)
    while (queue.isNotEmpty() && files.size < maxFiles) {
        val next = mutableListOf<Pair<String, Int>>()
        for ((dir, depth) in queue) {
            val entries = runCatching { list(dir) }.getOrElse { emptyList() }
            for (entry in entries) {
                if (entry.isDirectory) {
                    if (depth + 1 < maxDepth) next.add(entry.path to (depth + 1))
                } else {
                    files.add(entry)
                    if (files.size >= maxFiles) break
                }
            }
            if (files.size >= maxFiles) break
        }
        queue = next
    }
    return files
}

/** 父代理侧的子代理工具集 */
fun buildSubagentTools(
    manager: SubagentManager,
    parent: SubagentParent,
): List<Tool> = listOf(
    subagentTool(manager, parent),
    subagentMessageTool(manager, parent),
    subagentStatusTool(manager, parent),
    subagentWaitTool(manager, parent),
    subagentConfigTool(manager, parent),
)

private fun subagentTool(manager: SubagentManager, parent: SubagentParent): Tool = Tool(
    name = "subagent",
    description = """把一件独立任务派给子代理，立刻返回 id，不阻塞。

只在任务明显超出一两步、而且能写成自包含说明时才用：大范围搜索、独立调研、需要反复试错的活、能并行推进的多条线。
普通问答、单次查询、需要结合当前对话判断的事，自己做完，不要派出去。
子代理看不到这段对话，prompt 里必须写全目标、约束、已知线索和期望产出。""",
    parameters = {
        InputSchema.Obj(
            properties = buildJsonObject {
                put(
                    "description",
                    buildJsonObject {
                        put("type", "string")
                        put("description", "3-5 个词的任务标题，会显示在会话标题栏上")
                    },
                )
                put(
                    "prompt",
                    buildJsonObject {
                        put("type", "string")
                        put(
                            "description",
                            "完整自包含的任务说明。子代理看不到当前对话，不知道的事要全写进来：目标、约束、已知线索、期望产出格式。",
                        )
                    },
                )
                put(
                    "model",
                    buildJsonObject {
                        put("type", "string")
                        put("description", "给这个子代理指定的模型名或 id，留空用默认子代理模型（省钱时填便宜的那个）")
                    },
                )
                put(
                    "from",
                    buildJsonObject {
                        put("type", "string")
                        put(
                            "description",
                            "继承某个已有子代理的模型、步数上限、工具白名单，只写它的 id。显式传的 model/maxSteps/tools 会覆盖继承值。换任务时用它最省事。",
                        )
                    },
                )
                put(
                    "maxSteps",
                    buildJsonObject {
                        put("type", "integer")
                        put("description", "单轮最多请求模型几次，1-200，默认 40")
                    },
                )
                put(
                    "tools",
                    buildJsonObject {
                        put("type", "array")
                        put("items", buildJsonObject { put("type", "string") })
                        put("description", "工具名白名单；空数组表示全部可用")
                    },
                )
            },
            required = listOf("description", "prompt"),
        )
    },
    execute = execute@{ args ->
        if (parent.depth >= MAX_SUBAGENT_DEPTH) {
            return@execute listOf(
                UIMessagePart.Text("子代理嵌套已经到第 ${parent.depth} 层，上限 $MAX_SUBAGENT_DEPTH。这件事你自己做完。"),
            )
        }
        val active = manager.activeCount(parent.conversationId)
        if (active >= MAX_CONCURRENT_SUBAGENTS) {
            return@execute listOf(
                UIMessagePart.Text("已经有 $active 个子代理在跑，达到上限 $MAX_CONCURRENT_SUBAGENTS。先 subagent_wait 收掉一个再派新的。"),
            )
        }
        val obj = args.jsonObject
        val description = obj["description"]?.jsonPrimitive?.contentOrNull?.trim().orEmpty()
        val prompt = obj["prompt"]?.jsonPrimitive?.contentOrNull?.trim().orEmpty()
        if (description.isEmpty() || prompt.isEmpty()) {
            return@execute listOf(UIMessagePart.Text("description 和 prompt 都必须非空。"))
        }

        // from：继承上一个代理的整套配置，换任务时不用重报
        val fromId = obj["from"]?.jsonPrimitive?.contentOrNull?.trim().orEmpty()
        val inherited = if (fromId.isEmpty()) null else manager.configOf(fromId)
        if (fromId.isNotEmpty() && inherited == null) {
            return@execute listOf(UIMessagePart.Text("没有这个子代理可继承：" + fromId))
        }

        val modelKey = obj["model"]?.jsonPrimitive?.contentOrNull?.trim().orEmpty()
        val chosen: Pair<Model, ProviderSetting>? = when {
            modelKey.isNotEmpty() -> parent.findModel(modelKey) ?: return@execute listOf(
                UIMessagePart.Text("找不到模型：" + modelKey + "\n可用：\n" + parent.availableModels().joinToString("\n") { "- " + it }),
            )
            inherited?.modelId != null -> parent.findModelById(inherited.modelId)
            else -> null
        }
        val maxSteps = obj["maxSteps"]?.jsonPrimitive?.intOrNull ?: inherited?.maxSteps ?: 40
        val toolsArg = obj["tools"]?.let { element ->
            element.jsonArray.mapNotNull { it.jsonPrimitive.contentOrNull }
        }
        val toolFilter = if (toolsArg != null) toolsArg.ifEmpty { null } else inherited?.toolFilter

        val snapshot = manager.start(
            conversationId = parent.conversationId,
            description = description,
            prompt = prompt,
            depth = parent.depth + 1,
            buildRun = { inst ->
                val rawTools = parent.buildTools(parent.depth + 1, inst)
                val filter = inst.toolFilter
                val subTools = if (filter.isNullOrEmpty()) rawTools else rawTools.filter { it.name in filter }
                val (subModel, subProvider) = parent.resolveModel(inst.modelId)
                val subTurn = ChatTurnContext(
                    settings = parent.settings,
                    assistant = parent.assistant.copy(
                        streamOutput = true,
                        allowConversationSystemPrompt = true,
                    ),
                    model = subModel,
                    providerSetting = subProvider,
                    conversationId = parent.conversationId,
                    conversationSystemPrompt = SUBAGENT_SYSTEM_PROMPT + "\n\n本次任务：" + description,
                    workspaceCwd = parent.workspaceCwd,
                    memories = emptyList(),
                    tools = subTools,
                )
                val (req, hooks) = parent.buildAgent(subTurn, inst.messages.toList()) {
                    buildList {
                        while (true) {
                            val msg = inst.inbox.tryReceive().getOrNull() ?: break
                            add(UIMessagePart.Notice(title = "主代理的消息", text = msg))
                        }
                    }
                }
                req.copy(maxSteps = inst.maxSteps) to hooks
            },
            onNotice = { id, desc, text ->
                manager.postToParent(parent.conversationId, "[" + id + "] " + desc, text)
            },
            modelId = chosen?.first?.id,
            modelLabel = chosen?.first?.displayName ?: "",
            maxSteps = maxSteps,
            toolFilter = toolFilter,
            snapshotProvider = {
                val root = parent.workspaceCwd
                if (root.isNullOrBlank()) {
                    emptyMap()
                } else {
                    listWorkspaceTree(parent.listWorkspaceFiles, root)
                        .associate { it.path to (it.sizeBytes * 31L + it.updatedAt) }
                }
            },
        )
        listOf(
            UIMessagePart.Text(
                "已派出子代理 " + snapshot.id + "（" + description + "）。它独立跑，完成后结论自动送到你这里；" +
                    "中途要补充信息用 subagent_message，要看进度用 subagent_status。",
            ),
        )
    },
)

private fun subagentMessageTool(manager: SubagentManager, parent: SubagentParent): Tool = Tool(
    name = "subagent_message",
    description = "给正在跑的子代理发一条消息。它会在下一次请求模型前收到，不影响它已经做完的部分。",
    parameters = {
        InputSchema.Obj(
            properties = buildJsonObject {
                put("id", buildJsonObject { put("type", "string"); put("description", "子代理 id，如 agent-1") })
                put("content", buildJsonObject { put("type", "string"); put("description", "要说的话") })
            },
            required = listOf("id", "content"),
        )
    },
    execute = execute@{ args ->
        val obj = args.jsonObject
        val id = obj["id"]?.jsonPrimitive?.contentOrNull?.trim().orEmpty()
        val content = obj["content"]?.jsonPrimitive?.contentOrNull?.trim().orEmpty()
        val inst = manager.snapshot(id)
            ?: return@execute listOf(UIMessagePart.Text("没有这个子代理：" + id))
        if (content.isEmpty()) {
            return@execute listOf(UIMessagePart.Text("content 不能为空。"))
        }
        if (inst.status == SubagentStatus.DONE || inst.status == SubagentStatus.CANCELLED) {
            return@execute listOf(UIMessagePart.Text(id + " 已经结束（" + inst.status + "），再发消息没有意义。"))
        }
        val ok = manager.send(id, content)
        listOf(UIMessagePart.Text(if (ok) "已送达 " + id + "。" else "发送失败：" + id + " 的收件箱已经关闭。"))
    },
)

private fun subagentStatusTool(manager: SubagentManager, parent: SubagentParent): Tool = Tool(
    name = "subagent_status",
    description = "查看子代理的当前状态和最近输出。不传 id 就列出本会话全部子代理。",
    parameters = {
        InputSchema.Obj(
            properties = buildJsonObject {
                put("id", buildJsonObject { put("type", "string"); put("description", "子代理 id，留空列全部") })
            },
        )
    },
    execute = execute@{ args ->
        val id = args.jsonObject["id"]?.jsonPrimitive?.contentOrNull?.trim().orEmpty()
        val list = if (id.isNotEmpty()) {
            listOfNotNull(manager.snapshot(id))
        } else {
            manager.list(parent.conversationId)
        }
        if (list.isEmpty()) {
            return@execute listOf(UIMessagePart.Text("本会话还没有子代理。"))
        }
        listOf(UIMessagePart.Text(list.joinToString("\n\n") { s ->
            buildString {
                append(s.id)
                append(" · ")
                append(s.description)
                append("\n状态：")
                append(s.status.cn())
                if (s.round > 0) {
                    append(" · 第 ")
                    append(s.round)
                    append(" 轮")
                }
                if (s.lastTool != null) {
                    append(" · 当前：")
                    append(s.lastTool)
                }
                append("\n最近：")
                append(s.preview.ifBlank { "(还没有输出)" })
                if (s.error != null) {
                    append("\n错误：")
                    append(s.error)
                }
            }
        }))
    },
)

private fun subagentWaitTool(manager: SubagentManager, parent: SubagentParent): Tool = Tool(
    name = "subagent_wait",
    description = "等子代理出结果。默认最多等 120 秒，超时就把当前进度还给你。只在确实需要它的结论才能继续时使用。",
    parameters = {
        InputSchema.Obj(
            properties = buildJsonObject {
                put("id", buildJsonObject { put("type", "string"); put("description", "子代理 id") })
                put(
                    "timeoutSec",
                    buildJsonObject {
                        put("type", "integer")
                        put("description", "最多等多少秒，默认 120，上限 300")
                    },
                )
            },
            required = listOf("id"),
        )
    },
    execute = execute@{ args ->
        val obj = args.jsonObject
        val id = obj["id"]?.jsonPrimitive?.contentOrNull?.trim().orEmpty()
        val timeoutSec = (obj["timeoutSec"]?.jsonPrimitive?.intOrNull ?: 120).coerceIn(5, 300)
        if (manager.snapshot(id) == null) {
            return@execute listOf(UIMessagePart.Text("没有这个子代理：" + id))
        }
        val deadline = System.currentTimeMillis() + timeoutSec * 1000L
        while (System.currentTimeMillis() < deadline) {
            val s = manager.snapshot(id)
                ?: return@execute listOf(UIMessagePart.Text(id + " 已被清理。"))
            when (s.status) {
                SubagentStatus.DONE -> return@execute listOf(UIMessagePart.Text(id + " 完成：\n" + s.preview))
                SubagentStatus.FAILED -> return@execute listOf(
                    UIMessagePart.Text(id + " 失败：" + (s.error ?: "未知错误") + "\n最近输出：" + s.preview),
                )
                SubagentStatus.CANCELLED -> return@execute listOf(UIMessagePart.Text(id + " 已取消。"))
                else -> Unit
            }
            delay(800)
        }
        val s = manager.snapshot(id)
        listOf(
            UIMessagePart.Text(
                "等了 " + timeoutSec + " 秒还没结束。" + id + " 当前：" +
                    (s?.status?.cn() ?: "未知") + "，第 " + (s?.round ?: 0) + " 轮，最近：" +
                    (s?.preview?.ifBlank { "(暂无输出)" } ?: ""),
            ),
        )
    },
)

private fun subagentConfigTool(manager: SubagentManager, parent: SubagentParent): Tool = Tool(
    name = "subagent_config",
    description = """查看或修改子代理的配置。
不传 id：列出本会话每个子代理用的模型、步数上限、状态，并附上当前可选模型清单。
传 id 不传其它：只看这一个。
传 model（模型名或 id，空字符串=恢复继承）、maxSteps（1-200）、tools（工具名数组，空数组=全部可用）：就地修改。
改运行中的代理会在下一轮生效，历史不动。""",
    parameters = {
        InputSchema.Obj(
            properties = buildJsonObject {
                put("id", buildJsonObject { put("type", "string"); put("description", "子代理 id，留空列全部") })
                put("model", buildJsonObject { put("type", "string"); put("description", "要换成的模型名或 id；空字符串表示恢复继承") })
                put("maxSteps", buildJsonObject { put("type", "integer"); put("description", "单轮最多请求模型几次，1-200") })
                put(
                    "tools",
                    buildJsonObject {
                        put("type", "array")
                        put("items", buildJsonObject { put("type", "string") })
                        put("description", "工具名白名单；空数组表示全部可用")
                    },
                )
            },
        )
    },
    execute = execute@{ args ->
        val obj = args.jsonObject
        val id = obj["id"]?.jsonPrimitive?.contentOrNull?.trim().orEmpty()
        if (id.isEmpty()) {
            val list = manager.list(parent.conversationId)
            val body = list.joinToString("\n") { s ->
                s.id + " · " + s.description + "\n  模型：" + (s.modelName.ifBlank { "继承" }) +
                    " · 步数上限：" + s.maxSteps + " · 状态：" + s.status.cn()
            }
            val models = parent.availableModels()
            return@execute listOf(
                UIMessagePart.Text(
                    (if (body.isBlank()) "本会话还没有子代理。\n\n" else body + "\n\n") +
                        "可选模型：\n" + models.joinToString("\n") { "- " + it },
                ),
            )
        }
        manager.snapshot(id) ?: return@execute listOf(UIMessagePart.Text("没有这个子代理：" + id))

        val changes = mutableListOf<String>()
        val modelKey = obj["model"]?.jsonPrimitive?.contentOrNull
        if (modelKey != null) {
            if (modelKey.isBlank()) {
                manager.setModel(id, null, "")
                changes.add("模型恢复继承")
            } else {
                val found = parent.findModel(modelKey.trim())
                    ?: return@execute listOf(
                        UIMessagePart.Text(
                            "找不到模型：" + modelKey + "\n可用：\n" + parent.availableModels().joinToString("\n") { "- " + it },
                        ),
                    )
                manager.setModel(id, found.first.id, found.first.displayName)
                changes.add("模型改为 " + found.first.displayName)
            }
        }
        obj["maxSteps"]?.jsonPrimitive?.intOrNull?.let { steps ->
            manager.setMaxSteps(id, steps)
            changes.add("步数上限改为 " + steps.coerceIn(1, 200))
        }
        obj["tools"]?.let { element ->
            val names = element.jsonArray.mapNotNull { it.jsonPrimitive.contentOrNull }
            manager.setToolFilter(id, names.ifEmpty { null })
            changes.add(if (names.isEmpty()) "工具恢复全部可用" else "工具限制为 " + names.joinToString(","))
        }

        val after = manager.snapshot(id)
            ?: return@execute listOf(UIMessagePart.Text("子代理刚被清理掉了。"))
        val head = if (changes.isEmpty()) "当前配置：" else "已修改：" + changes.joinToString("；") + "\n\n当前配置："
        listOf(
            UIMessagePart.Text(
                head + "\n" + after.id + " · " + after.description +
                    "\n  模型：" + (after.modelName.ifBlank { "继承" }) +
                    " · 步数上限：" + after.maxSteps + " · 状态：" + after.status.cn(),
            ),
        )
    },
)

/** 子代理侧：向主代理提问或汇报，不等回复 */
fun buildChildTools(manager: SubagentManager, inst: SubagentInstance): List<Tool> = listOf(
    Tool(
        name = "ask_parent",
        description = "给主代理发一条消息：问它要信息、确认方向、或者汇报阶段进展。发完继续干活，它回不回来不影响你。",
        parameters = {
            InputSchema.Obj(
                properties = buildJsonObject {
                    put("content", buildJsonObject { put("type", "string"); put("description", "要说的话，写清楚你需要什么") })
                },
                required = listOf("content"),
            )
        },
        execute = execute@{ args ->
            val content = args.jsonObject["content"]?.jsonPrimitive?.contentOrNull?.trim().orEmpty()
            if (content.isEmpty()) {
                return@execute listOf(UIMessagePart.Text("content 不能为空。"))
            }
            manager.postToParent(
                inst.conversationId,
                "[" + inst.id + "] " + inst.description,
                content,
            )
            listOf(UIMessagePart.Text("已发给主代理。继续你的任务，不要停下等回复。"))
        },
    ),
)

private fun SubagentStatus.cn(): String = when (this) {
    SubagentStatus.RUNNING -> "运行中"
    SubagentStatus.IDLE -> "等待指令"
    SubagentStatus.DONE -> "已完成"
    SubagentStatus.FAILED -> "失败"
    SubagentStatus.CANCELLED -> "已取消"
}
