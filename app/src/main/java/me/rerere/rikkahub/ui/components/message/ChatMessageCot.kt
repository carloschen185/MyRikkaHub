package me.rerere.rikkahub.ui.components.message

import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.SizeTransform
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutVertically
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Row
import androidx.compose.material3.LocalTextStyle
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.produceState
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.util.fastForEachIndexed
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import me.rerere.ai.ui.ToolApprovalState
import me.rerere.ai.ui.UIMessagePart
import me.rerere.rikkahub.R
import me.rerere.rikkahub.data.ai.tools.MEDIA_IMAGE_GENERATION_TOOL_NAME
import me.rerere.rikkahub.ui.components.message.tools.ToolUIContext
import me.rerere.rikkahub.ui.components.message.tools.ToolUIRegistry
import me.rerere.rikkahub.ui.modifier.shimmer
import me.rerere.rikkahub.utils.extractThinkingTitle
import kotlinx.coroutines.delay
import kotlin.time.Clock
import kotlin.time.Duration
import kotlin.time.DurationUnit
import me.rerere.rikkahub.utils.JsonInstant

internal const val CHART_DISPLAY_TOOL_NAME = "chart_display"

/**
 * 思考步骤类型，用于分组 Reasoning、客户端 Tool、ServerTool 和 Notice
 */
sealed interface ThinkingStep {
    data class ReasoningStep(
        val reasoning: UIMessagePart.Reasoning,
    ) : ThinkingStep

    data class ToolStep(
        val tool: UIMessagePart.Tool,
    ) : ThinkingStep

    data class ServerToolStep(
        val tool: UIMessagePart.ServerTool,
    ) : ThinkingStep

    data class NoticeStep(
        val notice: UIMessagePart.Notice,
    ) : ThinkingStep
}

/**
 * 文本样式下思考链折叠后的一行摘要。
 *
 * 生成中显示正在进行的步骤，带加载动画：思考时显示思考标题和实时计时（没有标题时为"思考了 N 秒"），
 * 运行工具时显示工具标题；
 * 否则汇总思考时长和工具调用次数，例如"思考了 5.2 秒 · 调用了 3 个工具"。
 */
@Composable
fun ThinkingStepsSummary(
    steps: List<ThinkingStep>,
    loading: Boolean,
    modifier: Modifier = Modifier,
) {
    val activeStep = steps.lastOrNull()?.takeIf { loading && it.isRunning() }
    // 只在阶段变化时（换了思考标题、换了工具、进入汇总）播放切换动画；
    // 同一阶段内的更新（计时、流式参数）直接刷新，不触发动画
    AnimatedContent(
        targetState = activeStep,
        contentKey = { step ->
            when (step) {
                is ThinkingStep.ReasoningStep ->
                    "reasoning:${step.reasoning.createdAt}:${step.reasoning.reasoning.extractThinkingTitle()}"

                is ThinkingStep.ToolStep -> "tool:${step.tool.toolCallId}"
                is ThinkingStep.ServerToolStep -> "server_tool:${step.tool.toolCallId}"
                else -> "finished"
            }
        },
        transitionSpec = {
            (slideInVertically { height -> height } + fadeIn())
                .togetherWith(slideOutVertically { height -> -height } + fadeOut())
                .using(SizeTransform(clip = true))
        },
        modifier = modifier,
    ) { step ->
        when (step) {
            is ThinkingStep.ReasoningStep -> ActiveReasoningSummary(reasoning = step.reasoning)

            is ThinkingStep.ToolStep -> {
                val tool = step.tool
                SummaryText(
                    text = ToolUIRegistry.resolve(tool.toolName).title(
                        ToolUIContext(tool = tool, arguments = tool.inputAsJson(), content = null, loading = true)
                    ),
                    loading = true,
                )
            }

            is ThinkingStep.ServerToolStep -> SummaryText(
                text = stringResource(R.string.chat_message_tool_call_generic, step.tool.toolName),
                loading = true,
            )

            else -> SummaryText(text = finishedSummary(steps), loading = false)
        }
    }
}

@Composable
private fun SummaryText(text: String, loading: Boolean) {
    Text(
        text = text,
        style = summaryTextStyle(),
        color = MaterialTheme.colorScheme.onSurfaceVariant,
        maxLines = 1,
        overflow = TextOverflow.Ellipsis,
        modifier = Modifier.shimmer(isLoading = loading),
    )
}

/** 正在思考：有思考标题时显示"标题 3.2s"，否则显示"思考了 3.2 秒"，计时实时刷新 */
@Composable
private fun ActiveReasoningSummary(
    reasoning: UIMessagePart.Reasoning,
    modifier: Modifier = Modifier,
) {
    val duration by produceState(Clock.System.now() - reasoning.createdAt, reasoning.createdAt) {
        while (true) {
            value = Clock.System.now() - reasoning.createdAt
            delay(100)
        }
    }
    val title = reasoning.reasoning.extractThinkingTitle()
    val textStyle = summaryTextStyle()
    val color = MaterialTheme.colorScheme.onSurfaceVariant
    Row(
        modifier = modifier.shimmer(isLoading = true),
        horizontalArrangement = Arrangement.spacedBy(6.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(
            text = title ?: stringResource(
                R.string.deep_thinking_seconds,
                duration.toDouble(DurationUnit.SECONDS).toFloat()
            ),
            style = textStyle,
            color = color,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.weight(1f, fill = false),
        )
        // 标题可能很长，计时单独放一个 Text，不会被省略号截掉
        if (title != null) {
            Text(
                text = duration.toString(DurationUnit.SECONDS, 1),
                style = textStyle,
                color = color,
                maxLines = 1,
            )
        }
    }
}

@Composable
private fun summaryTextStyle(): TextStyle =
    MaterialTheme.typography.bodyMedium.copy(fontFamily = LocalTextStyle.current.fontFamily)

@Composable
private fun finishedSummary(steps: List<ThinkingStep>): String {
    val thinkingDuration = steps.fold(Duration.ZERO) { acc, step ->
        val reasoning = (step as? ThinkingStep.ReasoningStep)?.reasoning ?: return@fold acc
        val finishedAt = reasoning.finishedAt ?: return@fold acc
        acc + (finishedAt - reasoning.createdAt)
    }
    val hasReasoning = steps.any { it is ThinkingStep.ReasoningStep }
    val toolCount = steps.count { it is ThinkingStep.ToolStep || it is ThinkingStep.ServerToolStep }

    val parts = buildList {
        if (hasReasoning) {
            add(
                stringResource(
                    R.string.deep_thinking_seconds,
                    thinkingDuration.toDouble(DurationUnit.SECONDS).toFloat()
                )
            )
        }
        // 文案写成"Tools used: N"这种与单复数无关的形式，不用 plurals
        if (toolCount > 0) {
            add(stringResource(R.string.chain_of_thought_summary_tools, toolCount))
        }
    }
    return parts.joinToString(" · ").ifEmpty {
        stringResource(R.string.chain_of_thought_summary_steps, steps.size)
    }
}

/** 步骤是否还在进行中；等待审批的工具不算，它会单独显示出来 */
private fun ThinkingStep.isRunning(): Boolean = when (this) {
    is ThinkingStep.ReasoningStep -> reasoning.finishedAt == null
    is ThinkingStep.ToolStep -> !tool.isExecuted && !tool.isPending
    is ThinkingStep.ServerToolStep -> !tool.isFinished
    is ThinkingStep.NoticeStep -> false
}

/**
 * 消息部分块类型，用于保持渲染顺序
 */
sealed interface MessagePartBlock {
    data class ThinkingBlock(val steps: List<ThinkingStep>) : MessagePartBlock
    data class ContentBlock(val part: UIMessagePart, val index: Int) : MessagePartBlock

    /** 成功执行的 chart_display 工具调用, 在正文中以图表卡片展示 */
    data class ChartBlock(val tool: UIMessagePart.Tool, val index: Int) : MessagePartBlock

    /** 媒体创作生图工具调用（生成中或已产出图片），原位呈现在正文流中，支持与文本任意组合显示 */
    data class MediaGenBlock(val tools: List<UIMessagePart.Tool>, val index: Int) : MessagePartBlock

    /** 连续的顶层图片部件（支持原生多模态图片输出与用户多图附件，按原位与文本穿插展示） */
    data class ImageGroupBlock(val images: List<UIMessagePart.Image>, val index: Int) : MessagePartBlock
}

/**
 * 将 parts 分组成 ThinkingBlock、ContentBlock、ChartBlock、MediaGenBlock 和 ImageGroupBlock。
 *
 * - 连续的 Reasoning、普通客户端 Tool、ServerTool 和 Notice 分组到 ThinkingBlock 中；
 * - 成功执行的 chart_display 原地替换为 ChartBlock；
 * - 生成中或已产出图片的 generate_image 原地替换为 MediaGenBlock，连续的并行生图调用合并为同一画廊，
 *   有文本或思考穿插时保持精确的图文顺序；失败或被拒绝的调用仍作为普通 ToolStep 展示；
 * - 连续的顶层 Image 部件合并为 ImageGroupBlock，同样严格保持与文本的相对顺序。
 */
fun List<UIMessagePart>.groupMessageParts(): List<MessagePartBlock> {
    val result = mutableListOf<MessagePartBlock>()
    var currentThinkingSteps = mutableListOf<ThinkingStep>()
    var currentMediaTools = mutableListOf<UIMessagePart.Tool>()
    var mediaBlockStartIndex = -1
    var currentImages = mutableListOf<UIMessagePart.Image>()
    var imageGroupStartIndex = -1

    fun flushThinkingSteps() {
        if (currentThinkingSteps.isNotEmpty()) {
            result.add(MessagePartBlock.ThinkingBlock(currentThinkingSteps.toList()))
            currentThinkingSteps = mutableListOf()
        }
    }

    fun flushMediaTools() {
        if (currentMediaTools.isNotEmpty()) {
            result.add(MessagePartBlock.MediaGenBlock(currentMediaTools.toList(), mediaBlockStartIndex))
            currentMediaTools = mutableListOf()
            mediaBlockStartIndex = -1
        }
    }

    fun flushImages() {
        if (currentImages.isNotEmpty()) {
            result.add(MessagePartBlock.ImageGroupBlock(currentImages.toList(), imageGroupStartIndex))
            currentImages = mutableListOf()
            imageGroupStartIndex = -1
        }
    }

    fun flushAll() {
        flushThinkingSteps()
        flushMediaTools()
        flushImages()
    }

    this.fastForEachIndexed { index, part ->
        when (part) {
            is UIMessagePart.Reasoning -> {
                flushMediaTools()
                flushImages()
                currentThinkingSteps.add(ThinkingStep.ReasoningStep(part))
            }

            is UIMessagePart.Tool -> {
                when {
                    part.isSuccessfulChartDisplay() -> {
                        flushAll()
                        result.add(MessagePartBlock.ChartBlock(part, index))
                    }

                    part.isInlineMediaImageGen() -> {
                        flushThinkingSteps()
                        flushImages()
                        if (mediaBlockStartIndex == -1) mediaBlockStartIndex = index
                        currentMediaTools.add(part)
                    }

                    else -> {
                        flushMediaTools()
                        flushImages()
                        currentThinkingSteps.add(ThinkingStep.ToolStep(part))
                    }
                }
            }

            is UIMessagePart.ServerTool -> {
                flushMediaTools()
                flushImages()
                currentThinkingSteps.add(ThinkingStep.ServerToolStep(part))
            }

            is UIMessagePart.Notice -> {
                flushMediaTools()
                flushImages()
                currentThinkingSteps.add(ThinkingStep.NoticeStep(part))
            }

            is UIMessagePart.Image -> {
                flushThinkingSteps()
                flushMediaTools()
                if (imageGroupStartIndex == -1) imageGroupStartIndex = index
                currentImages.add(part)
            }

            // 只承载 thoughtSignature 等元数据的空文本/纯空白文本不显示，也不打断相邻块
            is UIMessagePart.Text if part.text.isBlank() -> Unit

            else -> {
                flushAll()
                result.add(MessagePartBlock.ContentBlock(part, index))
            }
        }
    }
    flushAll()
    return result
}

private fun UIMessagePart.Tool.isSuccessfulChartDisplay(): Boolean {
    if (toolName != CHART_DISPLAY_TOOL_NAME || !isExecuted) return false
    val outputText = output.filterIsInstance<UIMessagePart.Text>().joinToString("\n") { it.text }
    val result = runCatching { JsonInstant.parseToJsonElement(outputText) }.getOrNull() as? JsonObject
    return (result?.get("success") as? JsonPrimitive)?.booleanOrNull == true
}

internal fun UIMessagePart.Tool.isInlineMediaImageGen(): Boolean {
    if (toolName != MEDIA_IMAGE_GENERATION_TOOL_NAME) return false
    if (isPending || approvalState is ToolApprovalState.Denied) return false
    return !isExecuted || output.any { it is UIMessagePart.Image }
}
