package me.rerere.rikkahub.data.datastore

import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.Transient
import me.rerere.ai.core.ReasoningLevel
import me.rerere.ai.provider.ProviderSetting
import me.rerere.asr.ASRProviderSetting
import me.rerere.mediagen.provider.MediaGenerationProviderSetting
import me.rerere.rikkahub.data.ai.mcp.McpServerConfig
import me.rerere.rikkahub.data.ai.prompts.DEFAULT_OCR_PROMPT
import me.rerere.rikkahub.data.ai.prompts.DEFAULT_SUGGESTION_PROMPT
import me.rerere.rikkahub.data.ai.prompts.DEFAULT_TITLE_PROMPT
import me.rerere.rikkahub.data.ai.prompts.DEFAULT_TRANSLATION_PROMPT
import me.rerere.rikkahub.data.model.Assistant
import me.rerere.rikkahub.data.model.Avatar
import me.rerere.rikkahub.data.model.Lorebook
import me.rerere.rikkahub.data.model.PromptInjection
import me.rerere.rikkahub.data.model.QuickMessage
import me.rerere.rikkahub.data.model.Tag
import me.rerere.rikkahub.data.sync.s3.S3Config
import me.rerere.rikkahub.ui.theme.CustomTheme
import me.rerere.rikkahub.ui.theme.PresetThemes
import me.rerere.search.SearchCommonOptions
import me.rerere.search.SearchServiceOptions
import me.rerere.tts.provider.TTSProviderSetting
import kotlin.uuid.Uuid

@Serializable
data class Settings(
    @Transient
    val init: Boolean = false,
    val dynamicColor: Boolean = true,
    val themeId: String = PresetThemes[0].id,
    val customThemes: List<CustomTheme> = emptyList(),
    val developerMode: Boolean = false,
    val displaySetting: DisplaySetting = DisplaySetting(),
    /** 工具调用权限模式（对应输入框 🛡） */
    // 定制版：默认完全访问。原版是 CONFIRM（每个写操作都要点头），
    // 那样 AI 连"看屏幕再点一下"这种循环都跑不顺。
    val permissionMode: PermissionMode = PermissionMode.FULL_ACCESS,

    /** 手机操控（Phone Use）的授权与模式 */
    val phoneControl: PhoneControlSetting = PhoneControlSetting(),
    val networkSetting: NetworkSetting = NetworkSetting(),
    val favoriteModels: List<Uuid> = emptyList(),
    /**
     * 视频搜索源（苹果CMS API 基址），形如 https://xxx/api.php/provide/vod/
     *
     * 默认留空：这类聚合源随时换域名，写死的地址很快会失效。
     * 用户在 设置 → 媒体 → 视频源 里填自己的地址后即可使用。
     */
    val videoSources: List<String> = emptyList(),
    val chatModelId: Uuid = AGNES_MODEL_ID,
    val fastModelId: Uuid = AGNES_MODEL_ID,
    val fastModelReasoningLevel: ReasoningLevel = ReasoningLevel.AUTO,
    // 记忆整理用的模型，没设置时用快速模型
    val memoryModelId: Uuid? = null,
    // 子代理用的模型；没设置时继承父代理的聊天模型
    val subagentModelId: Uuid? = null,
    // 子代理工具开关：关掉后请求里不再带 subagent_* 定义，模型决策更快
    val enableSubagent: Boolean = true,
    // 精简工具集：砍掉有 shell 就冗余的小工具，减少每次请求的工具定义体积
    val trimRedundantTools: Boolean = true,
    val memoryModelReasoningLevel: ReasoningLevel = ReasoningLevel.AUTO,
    val imageGenerationModelId: Uuid = Uuid.random(),
    val enableAutoTitle: Boolean = true,
    val titlePrompt: String = DEFAULT_TITLE_PROMPT,
    val translateModeId: Uuid = Uuid.random(),
    val translatePrompt: String = DEFAULT_TRANSLATION_PROMPT,
    val translateThinkingBudget: Int = 0,
    // 翻译页的目标语言，存 BCP 47 语言标签
    val translateTargetLanguage: String = "zh-CN",
    val enableSuggestion: Boolean = true,
    val suggestionPrompt: String = DEFAULT_SUGGESTION_PROMPT,
    // 回复结束后上下文占用达到聊天模型上下文窗口的 autoCompressThreshold 时自动压缩历史
    val enableAutoCompress: Boolean = true,
    val autoCompressThreshold: Float = 0.8f,
    val ocrModelId: Uuid = Uuid.random(),
    val ocrPrompt: String = DEFAULT_OCR_PROMPT,
    val assistantId: Uuid = DEFAULT_ASSISTANT_ID,
    val providers: List<ProviderSetting> = DEFAULT_PROVIDERS,
    val assistants: List<Assistant> = DEFAULT_ASSISTANTS,
    val assistantTags: List<Tag> = emptyList(),
    val searchServices: List<SearchServiceOptions> = listOf(SearchServiceOptions.DEFAULT),
    val searchCommonOptions: SearchCommonOptions = SearchCommonOptions(),
    val searchServiceSelected: Int = 0,
    val mcpServers: List<McpServerConfig> = emptyList(),
    val webDavConfig: WebDavConfig = WebDavConfig(),
    val s3Config: S3Config = S3Config(),
    // RemoteFileStore 上传临时素材用的桶，和备份的 s3Config 互不影响；items 字段在这里不使用
    val uploadS3Config: S3Config = S3Config(),
    val mediaGenerationProviders: List<MediaGenerationProviderSetting> = emptyList(),
    val ttsProviders: List<TTSProviderSetting> = DEFAULT_TTS_PROVIDERS,
    val selectedTTSProviderId: Uuid = DEFAULT_SYSTEM_TTS_ID,
    val defaultTTSPlaybackSpeed: Float = 1.0f,
    val asrProviders: List<ASRProviderSetting> = emptyList(),
    val selectedASRProviderId: Uuid? = null,
    val modeInjections: List<PromptInjection.ModeInjection> = DEFAULT_MODE_INJECTIONS,
    val lorebooks: List<Lorebook> = emptyList(),
    val quickMessages: List<QuickMessage> = emptyList(),
    val webServerEnabled: Boolean = false,
    val webServerPort: Int = 8080,
    val webServerJwtEnabled: Boolean = false,
    val webServerAccessPassword: String = "",
    val webServerLocalhostOnly: Boolean = false,
    val backupReminderConfig: BackupReminderConfig = BackupReminderConfig(),
    val sponsorAlertDismissedAt: Int = 0,
) {
    companion object {
        // 构造一个用于初始化的settings, 但它不能用于保存，防止使用初始值存储
        fun dummy() = Settings(init = true)
    }
}

@Serializable
data class NetworkSetting(
    val userAgent: String = "",
    val proxyUrl: String = "",
    val proxyUsername: String = "",
    val proxyPassword: String = "",
    val enableAutoRetry: Boolean = true,
)

@Serializable
enum class ChatFontFamily {
    @SerialName("default")
    DEFAULT,

    @SerialName("serif")
    SERIF,

    @SerialName("monospace")
    MONOSPACE,

    @SerialName("custom")
    CUSTOM,
}

@Serializable
enum class BackgroundEffectType {
    @SerialName("blur")
    BLUR,

    @SerialName("glass")
    GLASS,
}

@Serializable
enum class ConversationSortOrder {
    @SerialName("update_time")
    UPDATE_TIME,

    @SerialName("create_time")
    CREATE_TIME,
}

@Serializable
data class DisplaySetting(
    val userAvatar: Avatar = Avatar.Dummy,
    val userNickname: String = "",
    val showUserAvatar: Boolean = true,
    val showAssistantBubble: Boolean = false,
    val splitAssistantBubbleByParagraph: Boolean = false,
    val bubbleOpacity: Float = 1.0f,
    val showModelIcon: Boolean = true,
    val showModelName: Boolean = true,
    val showDateTimeInMessage: Boolean = false,
    val showTokenUsage: Boolean = true,
    val showThinkingContent: Boolean = true,
    val autoCloseThinking: Boolean = true,
    val updateCheckDisabledUntilEpochMillis: Long = 0L,
    val showMessageJumper: Boolean = true,
    val messageJumperOnLeft: Boolean = false,
    val fontSizeRatio: Float = 1.0f,
    val enableMessageGenerationHapticEffect: Boolean = false,
    val skipCropImage: Boolean = true,
    val enableNotificationOnMessageGeneration: Boolean = false,
    val enableLiveUpdateNotification: Boolean = false,
    // Phone Use 要求悬浮窗开着（用户才能看见 AI 在操作、随时停）。
    // 默认打开：用户在无障碍设置里勾选本服务，就已经表明要用这个功能，
    // 不该再让他去通知设置里找第二个开关。权限本身仍由系统弹窗授予。
    val enableFloatingChatWindow: Boolean = true,


    /** 视频搜索源（苹果CMS API 基址），形如 https://xxx/api.php/provide/vod/ */
    val codeBlockAutoWrap: Boolean = false,
    val codeBlockAutoCollapse: Boolean = false,
    val showLineNumbers: Boolean = false,
    val ttsOnlyReadQuoted: Boolean = false,
    val ttsOnlyReadOutsideBrackets: Boolean = false,
    val autoPlayTTSAfterGeneration: Boolean = false,
    val voiceModeListenWhileReplying: Boolean = true,
    val pasteLongTextAsFile: Boolean = false,
    val pasteLongTextThreshold: Int = 1000,
    val sendOnEnter: Boolean = false,
    val enableAutoScroll: Boolean = true,
    val enableLatexRendering: Boolean = true,
    val enableQuoteHighlight: Boolean = false,
    val enableBlurEffect: Boolean = false,
    val backgroundEffectType: BackgroundEffectType = BackgroundEffectType.BLUR,
    val chatFontFamily: ChatFontFamily = ChatFontFamily.DEFAULT,
    val chatCustomFontPath: String = "",
    val chatCustomFontName: String = "",
    val enableVolumeKeyScroll: Boolean = false,
    val volumeKeyScrollRatio: Float = 1.0f,
    val conversationSortOrder: ConversationSortOrder = ConversationSortOrder.UPDATE_TIME,
)

@Serializable
data class WebDavConfig(
    val url: String = "",
    val username: String = "",
    val password: String = "",
    val path: String = "rikkahub_backups",
    val items: List<BackupItem> = listOf(
        BackupItem.DATABASE,
        BackupItem.FILES
    ),
) {
    @Serializable
    enum class BackupItem {
        DATABASE,
        FILES,
    }
}

@Serializable
data class BackupReminderConfig(
    val enabled: Boolean = false,
    val intervalDays: Int = 7,
    val lastBackupTime: Long = 0L,
)


/** 操控模式 */
enum class PhoneControlMode {
    /** 通过无线调试（libadb）执行系统级命令，不需要 root */
    WIRELESS,

    /** 通过 su 提权，需要设备已 root */
    ROOT,
}

/**
 * 手机操控的授权状态与策略。
 *
 * 这些开关直接决定 PhoneUseTool 的行为：
 *   allowAi        总闸，关了 AI 完全不能碰手机
 *   confirmSensitive 敏感操作（打开新 App、输入文字）前要用户点头
 *   showPreview    操作时显示悬浮小窗，用户能看见 AI 在点什么
 */
@Serializable
data class PhoneControlSetting(
    /** 操控模式 */
    val mode: PhoneControlMode = PhoneControlMode.WIRELESS,

    /** 允许 AI 操作这台手机（总开关） */
    // 定制版：默认授权。总闸关着的时候模型连点一下都做不到，
    // 有权限模式（🛡）兜着，真正的边界交给那三档，而不是这个开关。
    val allowAi: Boolean = true,

    /** 敏感操作二次确认 */
    // 定制版：开 App、输入文字这类敏感动作默认要用户点头。
    // 高危权限（全盘、悬浮窗、装应用）另有 request_permission 工具单独把关。
    val confirmSensitive: Boolean = true,

    /** 显示操控预览小窗 */
    val showPreview: Boolean = true,
)


/**
 * 工具调用的权限模式，对应 Onvyra 输入框 🛡 那三档。
 *
 * 映射到工作区的 toolApprovals：
 *   CONFIRM    不写 override，沿用工具默认值（写文件/执行命令前询问）
 *   AUTONOMOUS 只有高风险工具（shell）询问，文件读写放行
 *   FULL_ACCESS 全部放行，不再逐次询问
 */
enum class PermissionMode {
    @SerialName("confirm")
    CONFIRM,

    @SerialName("autonomous")
    AUTONOMOUS,

    @SerialName("full_access")
    FULL_ACCESS,
;

    val label: String
        get() = when (this) {
            CONFIRM -> "变更前确认"
            AUTONOMOUS -> "自主模式"
            FULL_ACCESS -> "完全访问"
        }

    val description: String
        get() = when (this) {
            CONFIRM -> "修改文件、执行操作前询问"
            AUTONOMOUS -> "各类任务有风险时询问"
            FULL_ACCESS -> "各类任务不再逐次询问"
        }

    /** 转成工作区的审批覆盖表；null 表示不写（用默认值） */
    fun toApprovalOverrides(toolNames: Collection<String>): Map<String, Boolean>? = when (this) {
        CONFIRM -> null
        AUTONOMOUS -> toolNames.associateWith { name ->
            // 只有 shell 这类能执行任意命令的保持询问
            name != "workspace_shell"
        }
        FULL_ACCESS -> toolNames.associateWith { false }
    }
}
