package me.rerere.rikkahub.data.ai.tools

import android.content.Context
import android.util.Log
import kotlinx.serialization.json.jsonObject
import me.rerere.ai.core.Tool
import me.rerere.ai.provider.BuiltInTools
import me.rerere.ai.provider.Model
import me.rerere.ai.provider.ProviderSetting
import me.rerere.ai.ui.UIMessagePart
import me.rerere.rikkahub.data.ai.ChatRequestFactory
import me.rerere.rikkahub.data.ai.mcp.McpManager
import me.rerere.rikkahub.data.ai.subagent.SubagentManager
import me.rerere.rikkahub.data.ai.subagent.SubagentParent
import me.rerere.rikkahub.data.ai.subagent.buildChildTools
import me.rerere.rikkahub.data.ai.subagent.buildSubagentTools
import me.rerere.workspace.WorkspaceStorageArea
import me.rerere.rikkahub.data.ai.tools.local.LocalTools
import me.rerere.rikkahub.data.datastore.Settings
import me.rerere.rikkahub.data.files.FileFolders
import me.rerere.rikkahub.data.model.Assistant
import me.rerere.rikkahub.data.repository.ConversationRepository
import me.rerere.rikkahub.data.repository.MemoryRepository
import me.rerere.rikkahub.data.repository.WorkspaceRepository
import me.rerere.rikkahub.data.repository.memoryId
import me.rerere.rikkahub.data.skills.SkillManager
import me.rerere.rikkahub.service.BackgroundShellManager
import me.rerere.workspace.WorkspaceShellStatus
import java.io.File
import kotlin.uuid.Uuid

private const val TAG = "ChatToolFactory"
private const val MAX_TOOL_OUTPUT_CHARS = 32 * 1024
private const val TOOL_OUTPUT_PREVIEW_CHARS = 4 * 1024

// 工作区有 shell 之后，这些工具完全冗余：同样的活一条命令就能干，
// 但它们每次请求都要带完整 schema。默认不发给模型，设置里可以关掉这个裁剪。
private val REDUNDANT_WITH_SHELL = setOf(
    "calculator", "regex_tool", "zip_tool", "qr_tool",
    "file_convert", "chart_display", "clipboard_tool", "get_screen_time",
)

// 搜索结果的体积由用户设置的结果数决定，且结果列表 UI 与引用跳转都依赖完整的 JSON 结构，不参与截断
private val TOOLS_WITHOUT_OUTPUT_TRUNCATION = setOf("search_web")

internal fun shouldUseExternalWebSearch(assistant: Assistant, model: Model): Boolean {
    return assistant.enableWebSearch && BuiltInTools.Search !in model.tools
}

/** provider 只认一小撮 JSON Schema 关键字，插件里常见的 $ref / oneOf / examples 会让整单 400 */
private val ALLOWED_SCHEMA_KEYS = setOf(
    "type", "description", "enum", "items", "properties", "required",
    "format", "minimum", "maximum", "minItems", "maxItems", "minLength", "maxLength",
)

private fun sanitizeInputSchema(schema: me.rerere.ai.core.InputSchema): me.rerere.ai.core.InputSchema {
    if (schema !is me.rerere.ai.core.InputSchema.Obj) return schema
    val props = schema.properties.mapValues { (_, value) -> sanitizeSchemaValue(value) }
    val required = schema.required?.filter { it in props.keys } ?: emptyList()
    return me.rerere.ai.core.InputSchema.Obj(
        properties = kotlinx.serialization.json.JsonObject(props),
        required = required.ifEmpty { null },
    )
}

private fun sanitizeSchemaValue(value: kotlinx.serialization.json.JsonElement): kotlinx.serialization.json.JsonElement {
    if (value !is kotlinx.serialization.json.JsonObject) return value
    val out = LinkedHashMap<String, kotlinx.serialization.json.JsonElement>()
    value.forEach { (k, v) ->
        if (k !in ALLOWED_SCHEMA_KEYS) return@forEach
        out[k] = when (k) {
            "properties" -> if (v is kotlinx.serialization.json.JsonObject) {
                kotlinx.serialization.json.JsonObject(v.mapValues { (_, inner) -> sanitizeSchemaValue(inner) })
            } else v
            "items" -> sanitizeSchemaValue(v)
            "description" -> kotlinx.serialization.json.JsonPrimitive(
                (v as? kotlinx.serialization.json.JsonPrimitive)?.content?.take(1024) ?: "",
            )
            else -> v
        }
    }
    if (out["type"] == null) out["type"] = kotlinx.serialization.json.JsonPrimitive("string")
    return kotlinx.serialization.json.JsonObject(out)
}

/** 把任意工具名收敛成 provider 接受的形状：[A-Za-z0-9_-]{1,64}，并保证不重名 */
private fun sanitizeToolName(raw: String, used: MutableSet<String>): String {
    var base = raw.replace(Regex("[^A-Za-z0-9_-]"), "_").take(64)
    if (base.isEmpty()) base = "tool"
    if (base.first().isDigit()) base = "t_" + base
    var name = base
    var i = 2
    while (!used.add(name)) {
        val suffix = "_" + i
        name = base.take(64 - suffix.length) + suffix
        i++
    }
    return name
}

class InvalidMcpServerNamesException(val names: List<String>) :
    IllegalStateException("Invalid MCP server names: ${names.joinToString(", ")}")

/** Creates the complete tool set for one generation run, including approval resumption. */
class ChatToolFactory(
    private val context: Context,
    private val memoryRepository: MemoryRepository,
    private val conversationRepository: ConversationRepository,
    private val localTools: LocalTools,
    private val mcpManager: McpManager,
    private val skillManager: SkillManager,
    private val workspaceRepository: WorkspaceRepository,
    private val backgroundShellManager: BackgroundShellManager,
    private val dshPluginHost: me.rerere.rikkahub.data.dsh.DshPluginHost,
    private val subagentManager: SubagentManager,
    /** 延迟解析，打破 ChatRequestFactory ↔ ChatToolFactory 的构造循环 */
    private val requestFactoryLazy: Lazy<ChatRequestFactory>,
) {
    suspend fun createTools(
        settings: Settings,
        assistant: Assistant,
        model: Model,
        conversationId: Uuid,
        workspaceCwd: String? = null,
        /** 子代理深度：父代理 0，每派一层 +1 */
        depth: Int = 0,
        /** 本轮解析出的 provider 配置，子代理要复用它发请求 */
        providerSetting: ProviderSetting? = null,
    ): List<Tool> {
        val workspaceTools =
            createWorkspaceToolsIfReady(
                assistant.workspaceId?.toString(),
                workspaceCwd,
                conversationId,
                permissionMode = settings.permissionMode,
            )
        val tools = buildList {
            if (assistant.enableMemory) {
                addAll(buildMemoryTools(memoryRepository, assistant.memoryId))
            }
            if (shouldUseExternalWebSearch(assistant, model)) {
                addAll(createSearchTools(settings))
            }
            val localToolList = localTools.getTools(assistant.localTools)
            addAll(
                if (settings.trimRedundantTools) {
                    localToolList.filterNot { it.name in REDUNDANT_WITH_SHELL }
                } else {
                    localToolList
                },
            )
            if (assistant.enableRecentChatsReference) {
                addAll(createConversationTools(conversationRepository, assistant.id))
            }
            addAll(workspaceTools)
            // 子代理：深度到顶或还没解析出 provider 时不给，免得模型看得见却用不了
            if (providerSetting != null && settings.enableSubagent) {
                runCatching {
                    addAll(
                        buildSubagentTools(
                            manager = subagentManager,
                            parent = SubagentParent(
                                settings = settings,
                                assistant = assistant,
                                model = model,
                                providerSetting = providerSetting,
                                conversationId = conversationId,
                                workspaceCwd = workspaceCwd,
                                depth = depth,
                                listWorkspaceFiles = { dir ->
                                    val wid = assistant.workspaceId?.toString()
                                    if (wid == null) {
                                        emptyList()
                                    } else {
                                        runCatching {
                                            workspaceRepository.listFiles(wid, WorkspaceStorageArea.LINUX, dir)
                                        }.getOrElse { emptyList() }
                                    }
                                },
                                buildTools = { childDepth, inst ->
                                    createTools(
                                        settings = settings,
                                        assistant = assistant,
                                        model = model,
                                        conversationId = conversationId,
                                        workspaceCwd = workspaceCwd,
                                        depth = childDepth,
                                        providerSetting = providerSetting,
                                    ) + if (inst != null) buildChildTools(subagentManager, inst) else emptyList()
                                },
                                buildAgent = { turn, messages, take ->
                                    requestFactoryLazy.value.createAgent(
                                        turn = turn,
                                        messages = messages,
                                        processingStatus = kotlinx.coroutines.flow.MutableStateFlow<String?>(null),
                                        takePendingParts = take,
                                    )
                                },
                            ),
                        ),
                    )
                }.onFailure { Log.w(TAG, "subagent tools failed: " + it.message) }
            }
            // DSH 插件注册的工具
            runCatching { addAll(dshPluginHost.buildPluginTools()) }
                .onFailure { Log.w(TAG, "plugin tools failed: " + it.message) }
            // 助手没挑技能时默认全给：内置技能（内置技能市场那份）本来是好的，
            // 但 enabledSkills 为空就等于模型看不到 use_skill，属于「有功能、模型不知道」。
            val allSkills = skillManager.listSkills()
            val skillNames = assistant.enabledSkills.ifEmpty { allSkills.map { it.name }.toSet() }
            if (skillNames.isNotEmpty()) {
                addAll(
                    createSkillTools(
                        enabledSkills = skillNames,
                        allSkills = allSkills,
                    )
                )
            }

            val mcpTools = mcpManager.getAllAvailableTools(assistant)
            val invalidNames = mcpTools
                .map { it.second }
                .distinct()
                .filter { name -> name.isEmpty() || !name.all { it in 'a'..'z' || it in 'A'..'Z' || it in '0'..'9' } }
            if (invalidNames.isNotEmpty()) {
                throw InvalidMcpServerNamesException(invalidNames)
            }
            mcpTools.forEach { (serverId, serverName, tool) ->
                add(
                    Tool(
                        name = "mcp__${serverName}__${tool.name}",
                        description = tool.description ?: "",
                        parameters = { tool.inputSchema },
                        needsApproval = { tool.needsApproval },
                        execute = { mcpManager.callTool(serverId, tool.name, it.jsonObject) },
                    )
                )
            }
        }
        // 过长的输出存成文件让模型用 shell 按需读取；没有 shell 时模型读不到文件，只能原样返回。
        // 文件放在本机, 只有本地 Rootfs 挂载了 /tool_outputs, 远程工作区同样读不到
        val canReadToolOutputs = workspaceTools.isNotEmpty() &&
            assistant.workspaceId?.let { workspaceRepository.getById(it.toString()) }?.capabilities()?.rootfs == true
        // 插件 / MCP 的工具名可能带 `:` `.` `/` 甚至空格，上游会直接 400：
        //   tools[38].function.name invalid_request_error
        // 统一清洗成 ^[A-Za-z0-9_-]{1,64}$ 并去重，再交给模型。
        val used = mutableSetOf<String>()
        val safeTools = tools.map { tool ->
            val safe = sanitizeToolName(tool.name, used)
            val renamed = if (safe == tool.name) tool else tool.copy(name = safe)
            renamed.copy(parameters = { renamed.parameters()?.let(::sanitizeInputSchema) })
        }
        return if (canReadToolOutputs) safeTools.map(::withOutputTruncation) else safeTools
    }

    private fun withOutputTruncation(tool: Tool): Tool {
        if (tool.name in TOOLS_WITHOUT_OUTPUT_TRUNCATION) return tool
        val execute = tool.execute
        return tool.copy(execute = { truncateOutput(execute(it)) })
    }

    private fun truncateOutput(output: List<UIMessagePart>): List<UIMessagePart> {
        val textParts = output.filterIsInstance<UIMessagePart.Text>()
        val totalChars = textParts.sumOf { it.text.length }
        if (totalChars <= MAX_TOOL_OUTPUT_CHARS) return output

        val fileName = "${Uuid.random()}.txt"
        Log.i(TAG, "truncateOutput: saving $totalChars chars to $fileName")
        val fullText = textParts.joinToString("\n") { it.text }
        val outputDir = File(context.filesDir, FileFolders.TOOL_OUTPUTS).apply { mkdirs() }
        File(outputDir, fileName).writeText(fullText)

        return listOf(
            UIMessagePart.Text(
                buildString {
                    appendLine("[Tool output truncated: $totalChars characters total]")
                    appendLine("Full output saved to: /tool_outputs/$fileName")
                    appendLine("Use shell to read: `cat /tool_outputs/$fileName`")
                    appendLine("Use shell to search: `grep \"pattern\" /tool_outputs/$fileName`")
                    appendLine()
                    append(fullText.take(TOOL_OUTPUT_PREVIEW_CHARS))
                }
            )
        ) + output.filter { it !is UIMessagePart.Text }
    }

    private suspend fun createWorkspaceToolsIfReady(
        workspaceId: String?,
        workspaceCwd: String?,
        conversationId: Uuid,
        permissionMode: me.rerere.rikkahub.data.datastore.PermissionMode? = null,
    ): List<Tool> {
        if (workspaceId.isNullOrBlank()) return emptyList()
        val workspace = workspaceRepository.getById(workspaceId) ?: return emptyList()
        if (workspace.shellStatus != WorkspaceShellStatus.READY.name) {
            Log.d(
                TAG,
                "createWorkspaceToolsIfReady: skip workspace tools, workspace=$workspaceId, status=${workspace.shellStatus}"
            )
            return emptyList()
        }
        return createWorkspaceTools(
            workspaceId = workspaceId,
            workspaceRepository = workspaceRepository,
            cwd = workspaceCwd,
            conversationId = conversationId,
            backgroundShellManager = backgroundShellManager,
            // 权限模式由输入框 🛡 控制，这里透传下去覆盖工作区默认值
            permissionMode = permissionMode,
        )
    }
}
