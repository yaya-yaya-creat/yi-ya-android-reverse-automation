<div align="center">

<img src="docs/icon.png" alt="yi-ya" width="120" />

# yi-ya

**让 AI 真正动手操作你的手机**

RikkaHub 非官方定制分支 · Android AI 智能体 · 自动化 · 逆向分析

[![Platform](https://img.shields.io/badge/Android-8.0%2B-3DDC84?logo=android&logoColor=white)](#-让-ai-真的动手操作手机)
[![Kotlin](https://img.shields.io/badge/Kotlin-Jetpack%20Compose-7F52FF?logo=kotlin&logoColor=white)](#-development)
[![License](https://img.shields.io/badge/License-AGPL--3.0-blue)](#-license)
[![Download](https://img.shields.io/badge/Download-Releases-2ea44f)](../../releases)

</div>

> **本项目是 [RikkaHub](https://github.com/rikkahub/rikkahub) 的非官方定制分支（yi-ya）。**
> 与上游作者无隶属关系，也未获其背书。许可证 AGPL-3.0。
>
> 开源版**不包含任何提示词内容**，个性化提示词以插件形式自行安装。

---

## 🚀 下载

本项目不发布到应用商店，也没有独立官网。APK 只在 GitHub Releases 提供：

🔗 **[Releases](../../releases)**

> [!WARNING]
> 本仓库是 RikkaHub 的非官方分支，与上游作者无隶属关系。
> 分支问题不要报到上游；上游的问题也不代表本分支。

---

## ✨ 能力一览

| 模块 | 能力 | 依赖 |
|---|---|---|
| 📱 手机操作 | 读屏 → 点按 / 滑动 / 输入 / 启动应用 | 无障碍 |
| 📱 手机操作 | 静默安装、卸载、授权、批量操作 | Shizuku（可选） |
| 📂 文件系统 | 读写 `/sdcard` 任意目录、应用私有目录 | 所有文件访问 |
| 🐧 Linux 工作区 | Ubuntu 24.04 + Node 24 + git，免 root 运行 | 内置 rootfs |
| 🔍 逆向分析 | APK 解包、反编译、脚本分析、抓包辅助 | Linux 工作区 |
| ⚙️ 自动化 | 多步任务编排、批量处理、定时重复执行 | 上述能力组合 |
| 🧩 插件宿主 | 加载插件、注入提示词、自定义面板 | rootfs |
| 🤖 子代理 | 独立上下文的并行任务，可指定模型、双向对话 | 聊天模型 |
| 📤 系统入口 | 分享图片/PDF、桌面小组件、通知栏图块、划词提问 | 无 |
| 📊 用量统计 | 按模型 / 来源统计 token，按内置单价估算花费 | 无 |

---

## 📱 让 AI 真的动手操作手机

不是「告诉你怎么点」，是真的替你点。

- **无障碍通道**：读屏获取界面结构，按元素描述点按、滑动、输入文字，不需要坐标
- **Shizuku 通道**：拿到 ADB 级权限后可做静默安装/卸载、授权、批量操作
- **全盘文件访问**：读写 `/sdcard` 任意目录，不只是 App 沙箱
- **截图与悬浮窗**：让模型看见屏幕，也能常驻一个小窗

授权后可以说「帮我把微信里那个群的公告改一下」「把这几个 App 批量卸载掉」之类的话。

---

## 🐧 内置 Linux 工作区

APK 里直接带着一套 Ubuntu 24.04（113 MB）。

- **PRoot 免 root 运行**，不需要刷机或解 BL
- 已预装 **Node.js 24 / npm / git**，插件宿主和脚本开箱可用
- `shell` / `fs-read` / `fs-write` / `network` 四项能力全开
- 在终端里 `apt install`、跑 Python、编译二进制都行
- 用官方的 30 MB base rootfs 也能替换（需要自己补 Node）

---

## 🔍 逆向分析

工作区是一个完整的 Ubuntu，逆向工具链不用另配机器，装完就能跑：

```bash
# APK 结构与资源
apt install -y apktool
apktool d target.apk -o out

# dex → Java 源码
pip install jadx
jadx -d out target.apk

# so / 二进制
apt install -y binutils radare2
r2 -A libfoo.so
objdump -d libfoo.so | head
```

实际能干的活：

- 拆包看 `AndroidManifest.xml`、权限、组件导出面
- 反编译 dex，定位校验逻辑、网络请求、加密实现
- 对比两个版本的差异，看谁改了什么
- 配合抓包（工作区里跑 mitmproxy / 手机走代理）还原接口协议
- 跑 Python 脚本做批量处理：签名校验、资源提取、字符串扫描

> 工具链自己 `apt install` / `pip install`，不进 APK、不占安装体积。

---

## ⚙️ 自动化

单个动作是「点一下」，串起来才是自动化：

| 场景 | 怎么跑 |
|---|---|
| 批量清理 | 「把这几个 App 卸载掉，保留数据目录」 |
| 重复打卡 | 「每天早上 8 点打开某 App 签到，失败重试三次」 |
| 数据搬运 | 「把这个目录的图片按日期归档，压缩后传网盘」 |
| 界面回归 | 「把这个页面每个按钮点一遍，记录报错」 |
| 跨 App 流程 | 「从聊天记录提取地址，填进外卖 App 下单页」 |

工作区里有 shell 和 cron，长时间任务不用一直开着对话。

---

## 🤖 子代理

主代理可以把一件活派出去，自己在旁边继续跟你聊。子代理有独立的上下文、完整的工具，共享同一个工作区。

**在会话标题栏看进度**：派出过子代理后，标题栏会出现一个胶囊，显示「N 代理运行中」，点开是列表——每个代理的轮次、当前工具、最近一行输出都在上面，点进去能看完整对话、也能直接给它发消息。

```
🤖 subagent          派活，可指定模型，或用 from 继承上个代理的配置
💬 subagent_message  给正在跑的代理补一句话
📊 subagent_status   看进度，或列出全部
⏳ subagent_wait     需要它的结论时才等
⚙️ subagent_config   看/改代理的模型、步数上限、工具白名单
```

**配置可以继承**：`subagent(description="...", prompt="...", from="agent-1")` 直接套用 agent-1 的模型、步数上限和工具白名单，换任务不用重报；显式传 model/maxSteps/tools 会覆盖继承值。

**模型可以中途换**：`subagent_config(id="agent-1", model="便宜模型名")`，运行中的代理下一轮就用新模型，历史不动。不传 id 会列出所有代理的当前模型和可选模型清单。

**双向对话**：子代理用 `ask_parent` 主代理要信息、汇报进展；主代理用 `subagent_message` 给它补充指令。消息不会打断正在生成的步骤，而是在下一次请求模型前插进去。

子代理跑在独立协程上，父会话关掉也会继续跑，跑完把结论送回父会话。

| 限制 | 值 | 原因 |
|---|---|---|
| 同时运行 | 3 个 | 手机上再多就是抢内存 |
| 嵌套深度 | 3 层 | 防递归爆炸 |
| 单代理步数 | 40 步 | 比主代理收敛 |
| 对话轮次 | 20 轮 | 防父子互相追问 |
| 总时长 | 30 分钟 | 超时自动失败并通知 |

**后台保活**：子代理跑的时候会占一个前台服务句柄，所以切后台、息屏、锁屏都不会被系统回收。App 被手动杀掉才会停。

**完成通知**：跑完发一条系统通知（「agent-1 完成：端口扫描 · 12.4k tokens」），点开直达对应会话。App 就在前台时不打扰。

**省钱的模型**：设置 → 模型 → 子代理模型，可以给它单独配一个小模型，父代理用大的、子代理用便宜的。不配就继承聊天模型。

**用量可见**：标题栏列表和详情页都显示每个代理吐了多少 token，多派几个心里有数。

---

## 🧩 系统入口

不用先打开 App 再找会话——从系统任何地方都能把内容送进来。

| 入口 | 怎么用 |
|---|---|
| **分享文本** | 任意 App 里长按文字 → 分享 → yi-ya |
| **分享图片** | 相册 / 微信 / 浏览器长按图片 → 分享 → yi-ya，直接进带图的对话 |
| **分享 PDF** | 文件管理器里分享 PDF → yi-ya，模型直接读 |
| **划词提问** | 选中文字 → 系统菜单里的 yi-ya，不离开当前 App |
| **桌面小组件** | 桌面长按 → 小组件 → yi-ya → 拖出「问 AI」，2x1 可缩放 |
| **通知栏图块** | 下拉通知栏 → 编辑 → 添加「New chat」，点一下开新对话 |
| **桌面快捷键** | 长按 App 图标 → 拍照提问 / 翻译 |

---

## 📊 用量与成本

聊天页左上角菜单 → 侧边抽屉 → **统计**。

- **热力图**：52 周活跃度，按每天请求数分档
- **趋势图**：按天 / 按月分桶的 token 变化
- **按模型排行**：谁最烧钱，前 8 名 + 其他
- **按来源分组**：聊天 / 压缩 / 标题 / 建议 / 翻译 / 记忆 / OCR
- **估算花费**：内置常见模型单价表，匹配到就显示金额，匹配不到就不显示——宁可空着也不瞎猜

数据来自 `usage_record` 表，每次请求（多步的每一步、每次重试）各记一行，删除会话不影响统计。

> 单价表在 `data/ai/ModelPricing.kt`，按模型名关键字匹配。你用的模型没匹配上就改那张表。

---

## ⚡ 请求体积

默认只发必要的工具定义和首句技能描述：

| 项 | 说明 |
|---|---|
| 技能描述 | 从 1 KB 截到 64–120 字符，51 个技能从 5 万字符压到 3 千 |
| 冗余工具 | 有 shell 就冗余的 8 个工具默认不发（计算器、正则、压缩、二维码、转换、图表、剪贴板、屏幕时间） |
| 子代理工具 | 设置里可整体关掉，关掉后请求里不带任何 subagent 工具定义 |

实测请求体 **261 KB → 74 KB**，首字节 1169 ms → 687 ms（缓存热）。

---

## 🧩 DSH 插件宿主

一个跑在 PRoot 里的 Node 24 进程，负责加载插件。

- 插件从工作区目录加载，改完重新加载即生效
- 可注入系统提示词、在输入框上方挂状态条、注册自定义面板
- 带一个插件市场索引，可按名称/作者/能力筛选

### 关于插件

插件是**可选**的。不装任何插件，APK 就是一个完整的对话客户端。

需要扩展时：

1. 进入「信息 → 插件」
2. 在输入框填入一个 `.tgz` 插件包地址
3. 点「安装插件」
4. 卸载后即时恢复默认，不需要重装 APK

**本仓库不提供任何插件包**，也不托管分发地址。需要时自行获取。

> [!IMPORTANT]
> **插件兼容性说明**
>
> 插件市场与插件面板按 DSH 的架构设计，而本项目的工作区、宿主与权限模型与 DSH 存在差异，
> 因此**部分插件功能无法正常使用**，插件面板同样如此。
>
> 本项目的取舍是：与其保证每个插件开箱即跑，不如把权限和能力给足——无障碍、全盘文件、
> 内置 Ubuntu、shell、网络全开，AI 可以在工作区里直接读插件源码、改适配层、重新加载，
> 把跑不起来的插件修到能用。
>
> - 插件**逻辑**通常可以被 AI 修好，实际功能有机会正常使用
> - **原生面板的渲染无法保证**：依赖 DSH 特定运行时与 UI 契约的部分，可能显示不全或直接空白

### 其余沿用上游

Material 3 Expressive 界面、多 Provider（OpenAI / Google / Anthropic 兼容）、Markdown 渲染（代码高亮 / LaTeX / 表格 / Mermaid）、联网搜索（Exa / Tavily / 智谱 / Brave 等）、MCP 与 Skills、图片与视频生成、Web 端访问、提示词变量、Provider 二维码导入导出、文件式记忆、AI 翻译、自定义请求头与请求体。

---

## 🏗️ 从零开始搭建

拿到 APK 之后，从空白到能用一般是这条路径：

### 第一步：配一个模型

```
设置 → 提供商 → 添加
  Base URL   https://api.example.com/v1
  API Key    sk-xxxx
  模型       gpt-4o / claude-sonnet / deepseek-chat …
```

也支持扫二维码导入别处导出的配置。

### 第二步：给权限

```
信息 → 手机能力自检
  无障碍（phone_use）  → 去开启
  全盘文件（device_file） → 去授权
  悬浮窗              → 去开启
  Shizuku（可选）      → 装了才亮
```

四项里前三个是手机操作的基础，不开就只能纯聊天。

### 第三步：初始化工作区

```
信息 → 扩展组件 → 已内置 rootfs，无需下载
信息 → 启动插件宿主
```

宿主起来后，工作区里会有一个可用的 Ubuntu 环境加 Node 运行时。

### 第四步：按需加能力

| 想要什么 | 怎么做 |
|---|---|
| 改语气、加人设 | 装一个提示词插件，或让 AI 帮你写 |
| 联网查资料 | 设置 → 搜索，填 Exa / Tavily 等任一家的 key |
| 装技能 | 工作区 `skills/` 目录放 `SKILL.md` |
| 接 MCP 服务 | 设置 → MCP，填服务地址 |
| 自己写插件 | 在工作区建目录，写 `index.js` 与 `package.json` |

### 第五步：开始用

工作区里能用 shell，手机能被点，模型能联网——接下来想让它干什么都行。

---

## ✨ Development

> [!IMPORTANT]
> This project does not accept pull requests (PRs).

This project is developed using [Android Studio](https://developer.android.com/studio).

Technology stack documentation:

- [Kotlin](https://kotlinlang.org/) (Development language)
- [Koin](https://insert-koin.io/) (Dependency Injection)
- [Jetpack Compose](https://developer.android.com/jetpack/compose) (UI framework)
- [DataStore](https://developer.android.com/topic/libraries/architecture/datastore) (Preference data
  storage)
- [Room](https://developer.android.com/training/data-storage/room) (Database)
- [Coil](https://coil-kt.github.io/coil/) (Image loading)
- [Material 3 Expressive](https://m3.material.io/) (UI design)
- [Navigation 3](https://developer.android.com/guide/navigation/navigation-3) (Navigation)
- [Okhttp](https://square.github.io/okhttp/) (HTTP client)
- [kotlinx.serialization](https://github.com/Kotlin/kotlinx.serialization) (JSON serialization)

> [!TIP]
> You need a `google-services.json` file at `app` folder to build the app.

---

## 📄 License

This project is licensed under the [GNU Affero General Public License v3.0](LICENSE) (AGPL-3.0).
