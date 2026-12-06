package me.rerere.rikkahub.ui.components.ai

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import me.rerere.ai.core.MessageRole
import me.rerere.ai.ui.UIMessage
import me.rerere.ai.ui.UIMessagePart
import me.rerere.rikkahub.data.ai.subagent.SubagentManager
import me.rerere.rikkahub.data.ai.subagent.SubagentSnapshot
import me.rerere.rikkahub.data.ai.subagent.SubagentStatus
import kotlin.uuid.Uuid

private val RunningColor = Color(0xFF4CAF50)
private val DoneColor = Color(0xFF9E9E9E)
private val FailedColor = Color(0xFFE53935)

/** 会话标题栏上的子代理胶囊：有代理才显示，运行中带一个绿点 */
@Composable
fun SubagentCapsule(
    snapshots: List<SubagentSnapshot>,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    if (snapshots.isEmpty()) return
    val running = snapshots.count { it.status == SubagentStatus.RUNNING }
    val failed = snapshots.count { it.status == SubagentStatus.FAILED }
    Row(
        modifier = modifier
            .clip(CircleShape)
            .clickable(onClick = onClick)
            .padding(horizontal = 8.dp, vertical = 4.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Box(
            modifier = Modifier
                .size(6.dp)
                .clip(CircleShape)
                .background(
                    when {
                        failed > 0 -> FailedColor
                        running > 0 -> RunningColor
                        else -> DoneColor
                    },
                ),
        )
        Spacer(Modifier.width(4.dp))
        Text(
            text = when {
                running > 0 -> running.toString() + " 代理运行中"
                snapshots.size == 1 -> "1 代理"
                else -> snapshots.size.toString() + " 代理"
            },
            fontSize = 11.sp,
            maxLines = 1,
            softWrap = false,
        )
    }
}

/**
 * 点开胶囊后的子代理列表；点某一项进入详情，底部可以直接给子代理发消息。
 */
@Composable
fun SubagentSheet(
    manager: SubagentManager,
    conversationId: Uuid,
    snapshots: List<SubagentSnapshot>,
    onDismiss: () -> Unit,
) {
    val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
    var selectedId by remember { mutableStateOf<String?>(null) }

    ModalBottomSheet(onDismissRequest = onDismiss, sheetState = sheetState) {
        if (selectedId == null) {
            SubagentList(snapshots = snapshots, onOpen = { selectedId = it })
        } else {
            val snapshot = snapshots.firstOrNull { it.id == selectedId }
            SubagentDetail(
                manager = manager,
                snapshot = snapshot,
                onBack = { selectedId = null },
            )
        }
        Spacer(Modifier.size(16.dp))
    }
}

@Composable
private fun SubagentList(snapshots: List<SubagentSnapshot>, onOpen: (String) -> Unit) {
    Column(modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp)) {
        Text(
            text = "子代理",
            style = MaterialTheme.typography.titleMedium,
            modifier = Modifier.padding(bottom = 8.dp),
        )
        if (snapshots.isEmpty()) {
            Text(
                text = "这个会话还没有派出过子代理。",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.padding(vertical = 24.dp),
            )
        } else {
            LazyColumn(modifier = Modifier.heightIn(max = 420.dp)) {
                items(snapshots, key = { it.id }) { s ->
                    SubagentRow(snapshot = s, onClick = { onOpen(s.id) })
                }
            }
        }
    }
}

@Composable
private fun SubagentRow(snapshot: SubagentSnapshot, onClick: () -> Unit) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clip(MaterialTheme.shapes.medium)
            .clickable(onClick = onClick)
            .padding(vertical = 10.dp, horizontal = 4.dp),
        verticalAlignment = Alignment.Top,
        horizontalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        Box(
            modifier = Modifier
                .padding(top = 5.dp)
                .size(7.dp)
                .clip(CircleShape)
                .background(
                    when (snapshot.status) {
                        SubagentStatus.RUNNING -> RunningColor
                        SubagentStatus.FAILED, SubagentStatus.CANCELLED -> FailedColor
                        else -> DoneColor
                    },
                ),
        )
        Column(modifier = Modifier.weight(1f)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(
                    text = snapshot.id,
                    style = MaterialTheme.typography.labelMedium,
                    fontWeight = FontWeight.Medium,
                )
                Spacer(Modifier.width(6.dp))
                Text(
                    text = snapshot.description,
                    style = MaterialTheme.typography.bodyMedium,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
            Text(
                text = statusText(snapshot),
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
            )
        }
    }
}

@Composable
private fun SubagentDetail(
    manager: SubagentManager,
    snapshot: SubagentSnapshot?,
    onBack: () -> Unit,
) {
    if (snapshot == null) {
        Text("子代理已经不在了。", modifier = Modifier.padding(24.dp))
        return
    }
    // 父级随 snapshots 重组，这里按轮次和状态重新取一次历史
    val messages = remember(snapshot.id, snapshot.round, snapshot.status, snapshot.preview) {
        manager.messages(snapshot.id)
    }
    val listState = rememberLazyListState()
    var input by remember(snapshot.id) { mutableStateOf("") }

    LaunchedEffect(messages.size, snapshot.round) {
        if (messages.isNotEmpty()) listState.animateScrollToItem(messages.lastIndex)
    }

    Column(modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            TextButton(onClick = onBack) { Text("返回") }
            Spacer(Modifier.width(4.dp))
            Column(modifier = Modifier.weight(1f)) {
                Text(text = snapshot.id + " · " + snapshot.description, style = MaterialTheme.typography.titleSmall)
                Text(
                    text = statusText(snapshot),
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                )
            }
        }
        LazyColumn(
            state = listState,
            modifier = Modifier.fillMaxWidth().heightIn(max = 360.dp),
            verticalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            items(messages, key = { it.id.toString() }) { msg -> MessageLine(msg) }
        }
        Row(verticalAlignment = Alignment.CenterVertically) {
            OutlinedTextField(
                value = input,
                onValueChange = { input = it },
                modifier = Modifier.weight(1f),
                placeholder = { Text("给 " + snapshot.id + " 发消息") },
                maxLines = 4,
            )
            Spacer(Modifier.width(8.dp))
            IconButton(
                onClick = {
                    if (input.isNotBlank()) {
                        manager.send(snapshot.id, input.trim())
                        input = ""
                    }
                },
                enabled = input.isNotBlank() &&
                    (snapshot.status == SubagentStatus.RUNNING || snapshot.status == SubagentStatus.IDLE),
            ) {
                Text("发送", fontSize = 13.sp)
            }
        }
    }
}

@Composable
private fun MessageLine(message: UIMessage) {
    val text = message.toText()
    if (text.isBlank()) return
    val label = when (message.role) {
        MessageRole.USER -> "任务/指令"
        MessageRole.ASSISTANT -> "子代理"
        else -> message.role.name
    }
    Column(modifier = Modifier.fillMaxWidth()) {
        Text(
            text = label,
            style = MaterialTheme.typography.labelSmall,
            color = MaterialTheme.colorScheme.primary,
        )
        Text(
            text = text,
            style = MaterialTheme.typography.bodySmall,
            maxLines = 12,
            overflow = TextOverflow.Ellipsis,
        )
    }
}

fun statusText(snapshot: SubagentSnapshot): String {
    val base = when (snapshot.status) {
        SubagentStatus.RUNNING -> "运行中"
        SubagentStatus.IDLE -> "等待指令"
        SubagentStatus.DONE -> "已完成"
        SubagentStatus.FAILED -> "失败"
        SubagentStatus.CANCELLED -> "已取消"
    }
    val parts = mutableListOf(base)
    if (snapshot.round > 0) parts.add("第 " + snapshot.round + " 轮")
    if (!snapshot.lastTool.isNullOrBlank()) parts.add(snapshot.lastTool!!)
    if (snapshot.modelName.isNotBlank()) parts.add(snapshot.modelName)
    if (snapshot.totalTokens > 0) parts.add(snapshot.totalTokens.toString() + " tokens")
    val head = parts.joinToString(" · ")
    val tail = snapshot.error ?: snapshot.preview
    return if (tail.isBlank()) head else head + "\n" + tail
}
