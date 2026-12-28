package com.requiemsystems.tgwsproxy.ui.components

import androidx.compose.foundation.background
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.ColorScheme
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.LinkAnnotation
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.TextLinkStyles
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextDecoration
import androidx.compose.ui.text.withLink
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

internal sealed interface MarkdownBlock {
    data class Heading(val level: Int, val text: String) : MarkdownBlock
    data class Bullet(val text: String, val indentLevel: Int = 0) : MarkdownBlock
    data class Numbered(val number: String, val text: String) : MarkdownBlock
    data class Quote(val text: String) : MarkdownBlock
    data class CodeBlock(val code: String) : MarkdownBlock
    data object Divider : MarkdownBlock
    data class Paragraph(val text: String) : MarkdownBlock
}

internal sealed interface InlineToken {
    data class Plain(val text: String) : InlineToken
    data class Bold(val text: String) : InlineToken
    data class Italic(val text: String) : InlineToken
    data class Code(val text: String) : InlineToken
    data class Strikethrough(val text: String) : InlineToken
    data class Link(val label: String, val url: String) : InlineToken
}

private val NUMBERED_ITEM_REGEX = Regex("^(\\d+)\\.\\s+(.+)$")
private val HORIZONTAL_RULE_REGEX = Regex("^([-*_])(?:\\s*\\1){2,}\\s*$")

internal fun parseMarkdownBlocks(rawMarkdown: String): List<MarkdownBlock> {
    val lines = rawMarkdown.replace("\r\n", "\n").replace('\r', '\n').split('\n')
    val blocks = mutableListOf<MarkdownBlock>()
    var i = 0

    while (i < lines.size) {
        val rawLine = lines[i]
        val trimmed = rawLine.trim()

        if (trimmed.isEmpty()) {
            i++
            continue
        }

        // Fenced code block ```...```
        if (trimmed.startsWith("```")) {
            val codeLines = mutableListOf<String>()
            i++
            while (i < lines.size && !lines[i].trim().startsWith("```")) {
                codeLines.add(lines[i])
                i++
            }
            if (i < lines.size) i++ // consume closing fence
            if (codeLines.isNotEmpty()) {
                blocks.add(MarkdownBlock.CodeBlock(codeLines.joinToString("\n")))
            }
            continue
        }

        // Horizontal rule --- / *** / ___
        if (HORIZONTAL_RULE_REGEX.matches(trimmed)) {
            blocks.add(MarkdownBlock.Divider)
            i++
            continue
        }

        // Headings # / ## / ### / ####
        val headingHashes = trimmed.takeWhile { it == '#' }.length
        if (headingHashes in 1..4 && trimmed.length > headingHashes && trimmed[headingHashes] == ' ') {
            val headingText = trimmed.substring(headingHashes + 1).trim().trimEnd('#').trim()
            if (headingText.isNotEmpty()) {
                blocks.add(MarkdownBlock.Heading(headingHashes, headingText))
                i++
                continue
            }
        }

        // Blockquote > ...
        if (trimmed.startsWith(">")) {
            val quoteText = trimmed.removePrefix(">").trim()
            if (quoteText.isNotEmpty()) {
                blocks.add(MarkdownBlock.Quote(quoteText))
            }
            i++
            continue
        }

        // Unordered bullet list (- , * , • )
        val leadingSpaces = rawLine.takeWhile { it == ' ' || it == '\t' }.sumOf { if (it == '\t') 2 else 1 }
        val bulletPrefixLen = when {
            trimmed.startsWith("- ") || trimmed.startsWith("* ") || trimmed.startsWith("• ") -> 2
            else -> 0
        }
        if (bulletPrefixLen > 0) {
            val itemText = trimmed.substring(bulletPrefixLen).trim()
            if (itemText.isNotEmpty()) {
                blocks.add(MarkdownBlock.Bullet(itemText, indentLevel = (leadingSpaces / 2).coerceAtMost(2)))
            }
            i++
            continue
        }

        // Ordered list (1. , 2. )
        val numberedMatch = NUMBERED_ITEM_REGEX.matchEntire(trimmed)
        if (numberedMatch != null) {
            blocks.add(
                MarkdownBlock.Numbered(
                    number = numberedMatch.groupValues[1],
                    text = numberedMatch.groupValues[2].trim()
                )
            )
            i++
            continue
        }

        // Plain paragraph
        blocks.add(MarkdownBlock.Paragraph(trimmed))
        i++
    }

    return blocks
}

internal fun tokenizeInlineMarkdown(text: String): List<InlineToken> {
    val tokens = mutableListOf<InlineToken>()
    val plainBuf = StringBuilder()

    fun flushPlain() {
        if (plainBuf.isNotEmpty()) {
            tokens.add(InlineToken.Plain(plainBuf.toString()))
            plainBuf.clear()
        }
    }

    var i = 0
    val n = text.length
    while (i < n) {
        // Inline code: `...`
        if (text[i] == '`') {
            val end = text.indexOf('`', i + 1)
            if (end > i + 1) {
                flushPlain()
                tokens.add(InlineToken.Code(text.substring(i + 1, end)))
                i = end + 1
                continue
            }
        }

        // Markdown link: [label](https://...)
        if (text[i] == '[') {
            val closeBracket = text.indexOf(']', i + 1)
            if (closeBracket > i + 1 && closeBracket + 1 < n && text[closeBracket + 1] == '(') {
                val closeParen = text.indexOf(')', closeBracket + 2)
                if (closeParen > closeBracket + 2) {
                    val label = text.substring(i + 1, closeBracket)
                    val url = text.substring(closeBracket + 2, closeParen).trim()
                    if (url.startsWith("http://") || url.startsWith("https://")) {
                        flushPlain()
                        tokens.add(InlineToken.Link(label, url))
                        i = closeParen + 1
                        continue
                    }
                }
            }
        }

        // Bold: **...** or __...__
        if (i + 1 < n && ((text[i] == '*' && text[i + 1] == '*') || (text[i] == '_' && text[i + 1] == '_'))) {
            val marker = text.substring(i, i + 2)
            val end = text.indexOf(marker, i + 2)
            if (end > i + 2) {
                flushPlain()
                tokens.add(InlineToken.Bold(text.substring(i + 2, end)))
                i = end + 2
                continue
            }
        }

        // Strikethrough: ~~...~~
        if (i + 1 < n && text[i] == '~' && text[i + 1] == '~') {
            val end = text.indexOf("~~", i + 2)
            if (end > i + 2) {
                flushPlain()
                tokens.add(InlineToken.Strikethrough(text.substring(i + 2, end)))
                i = end + 2
                continue
            }
        }

        // Italic: *...* (avoid matching wildcards like c*.uk or spaces right after opening *)
        if (text[i] == '*' && i + 1 < n && text[i + 1] != ' ' && text[i + 1] != '*') {
            val prevIsWord = i > 0 && text[i - 1].isLetterOrDigit()
            if (!prevIsWord) {
                val end = text.indexOf('*', i + 1)
                if (end > i + 1 && text[end - 1] != ' ') {
                    flushPlain()
                    tokens.add(InlineToken.Italic(text.substring(i + 1, end)))
                    i = end + 1
                    continue
                }
            }
        }

        plainBuf.append(text[i])
        i++
    }

    flushPlain()
    return tokens
}

internal data class MarkdownSection(
    val heading: MarkdownBlock.Heading?,
    val body: List<MarkdownBlock>
)

internal fun groupMarkdownSections(blocks: List<MarkdownBlock>): List<MarkdownSection> {
    val sections = mutableListOf<MarkdownSection>()
    var currentHeading: MarkdownBlock.Heading? = null
    val currentBody = mutableListOf<MarkdownBlock>()

    fun flush() {
        if (currentHeading != null || currentBody.isNotEmpty()) {
            sections.add(MarkdownSection(currentHeading, currentBody.toList()))
            currentHeading = null
            currentBody.clear()
        }
    }

    for (block in blocks) {
        when (block) {
            is MarkdownBlock.Heading -> {
                if (block.level <= 2) {
                    flush()
                    currentHeading = block
                } else {
                    currentBody.add(block)
                }
            }
            MarkdownBlock.Divider -> {
                if (currentBody.isNotEmpty() || currentHeading != null) {
                    flush()
                }
            }
            else -> currentBody.add(block)
        }
    }
    flush()
    return sections
}

private fun buildMarkdownAnnotatedString(text: String, cs: ColorScheme): AnnotatedString {
    val tokens = tokenizeInlineMarkdown(text)
    return buildAnnotatedString {
        for (token in tokens) {
            when (token) {
                is InlineToken.Plain -> append(token.text)
                is InlineToken.Bold -> withStyle(
                    SpanStyle(
                        fontWeight = FontWeight.SemiBold,
                        color = cs.onSurface
                    )
                ) {
                    append(token.text)
                }
                is InlineToken.Italic -> withStyle(
                    SpanStyle(fontStyle = FontStyle.Italic)
                ) {
                    append(token.text)
                }
                is InlineToken.Code -> withStyle(
                    SpanStyle(
                        fontFamily = FontFamily.Monospace,
                        fontWeight = FontWeight.Medium,
                        fontSize = 13.sp,
                        fontFeatureSettings = "tnum",
                        color = cs.primary
                    )
                ) {
                    append(token.text)
                }
                is InlineToken.Strikethrough -> withStyle(
                    SpanStyle(
                        textDecoration = TextDecoration.LineThrough,
                        color = cs.onSurfaceVariant
                    )
                ) {
                    append(token.text)
                }
                is InlineToken.Link -> withLink(
                    LinkAnnotation.Url(
                        url = token.url,
                        styles = TextLinkStyles(
                            style = SpanStyle(
                                color = cs.primary,
                                fontWeight = FontWeight.Medium,
                                textDecoration = TextDecoration.Underline
                            )
                        )
                    )
                ) {
                    append(token.label)
                }
            }
        }
    }
}

/**
 * Renders Markdown inline text with clean monospace accent spans (no background boxes).
 */
@Composable
private fun MarkdownRichText(
    text: String,
    style: TextStyle,
    color: Color,
    cs: ColorScheme,
    modifier: Modifier = Modifier,
    fontWeight: FontWeight? = null
) {
    val annotated = remember(text, cs) { buildMarkdownAnnotatedString(text, cs) }

    Text(
        text = annotated,
        style = style,
        color = color,
        fontWeight = fontWeight,
        modifier = modifier
    )
}

@Composable
fun MarkdownChangelogContent(
    markdown: String,
    modifier: Modifier = Modifier,
    structuredSections: Boolean = true
) {
    val cs = MaterialTheme.colorScheme
    val blocks = remember(markdown) { parseMarkdownBlocks(markdown) }

    if (structuredSections) {
        val sections = remember(blocks) { groupMarkdownSections(blocks) }
        Column(
            modifier = modifier.fillMaxWidth(),
            verticalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            sections.forEach { section ->
                Surface(
                    shape = RoundedCornerShape(20.dp),
                    color = cs.surfaceContainer,
                    contentColor = cs.onSurface,
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(16.dp),
                        verticalArrangement = Arrangement.spacedBy(12.dp)
                    ) {
                        val heading = section.heading
                        if (heading != null) {
                            Row(
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(8.dp)
                            ) {
                                Box(
                                    modifier = Modifier
                                        .size(8.dp)
                                        .clip(CircleShape)
                                        .background(cs.primary)
                                )
                                MarkdownRichText(
                                    text = heading.text,
                                    style = MaterialTheme.typography.titleMedium,
                                    fontWeight = FontWeight.SemiBold,
                                    color = cs.onSurface,
                                    cs = cs
                                )
                            }
                            if (section.body.isNotEmpty()) {
                                HorizontalDivider(color = hairlineColor())
                            }
                        }
                        Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                            section.body.forEach { block ->
                                RenderMarkdownBlock(block = block, cs = cs)
                            }
                        }
                    }
                }
            }
        }
    } else {
        Column(
            modifier = modifier.fillMaxWidth(),
            verticalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            blocks.forEachIndexed { index, block ->
                if (block is MarkdownBlock.Heading) {
                    val topPad = if (index == 0) 0.dp else if (block.level <= 2) 8.dp else 4.dp
                    val style = when (block.level) {
                        1 -> MaterialTheme.typography.titleLarge
                        2 -> MaterialTheme.typography.titleMedium
                        else -> MaterialTheme.typography.titleSmall
                    }
                    val color = if (block.level == 2) cs.primary else cs.onSurface
                    MarkdownRichText(
                        text = block.text,
                        style = style,
                        fontWeight = FontWeight.SemiBold,
                        color = color,
                        cs = cs,
                        modifier = Modifier.padding(top = topPad)
                    )
                } else {
                    RenderMarkdownBlock(block = block, cs = cs)
                }
            }
        }
    }
}

@Composable
private fun RenderMarkdownBlock(
    block: MarkdownBlock,
    cs: ColorScheme
) {
    when (block) {
        is MarkdownBlock.Heading -> {
            MarkdownRichText(
                text = block.text,
                style = MaterialTheme.typography.titleSmall,
                fontWeight = FontWeight.SemiBold,
                color = cs.primary,
                cs = cs,
                modifier = Modifier.padding(top = 4.dp)
            )
        }

        is MarkdownBlock.Bullet -> {
            val startIndent = (block.indentLevel * 14).dp
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(start = startIndent),
                horizontalArrangement = Arrangement.spacedBy(12.dp),
                verticalAlignment = Alignment.Top
            ) {
                Box(
                    modifier = Modifier
                        .padding(top = 8.dp)
                        .size(if (block.indentLevel == 0) 6.dp else 5.dp)
                        .clip(CircleShape)
                        .background(if (block.indentLevel == 0) cs.primary else cs.onSurfaceVariant)
                )
                MarkdownRichText(
                    text = block.text,
                    style = MaterialTheme.typography.bodyMedium.copy(lineHeight = 22.sp),
                    color = cs.onSurface,
                    cs = cs,
                    modifier = Modifier.weight(1f)
                )
            }
        }

        is MarkdownBlock.Numbered -> {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(12.dp),
                verticalAlignment = Alignment.Top
            ) {
                Text(
                    text = "${block.number}.",
                    style = MaterialTheme.typography.bodyMedium.copy(
                        fontFamily = FontFamily.Monospace,
                        fontWeight = FontWeight.SemiBold,
                        lineHeight = 22.sp
                    ),
                    color = cs.primary
                )
                MarkdownRichText(
                    text = block.text,
                    style = MaterialTheme.typography.bodyMedium.copy(lineHeight = 22.sp),
                    color = cs.onSurface,
                    cs = cs,
                    modifier = Modifier.weight(1f)
                )
            }
        }

        is MarkdownBlock.Quote -> {
            Surface(
                shape = RoundedCornerShape(12.dp),
                color = cs.surfaceContainerHigh,
                modifier = Modifier.fillMaxWidth()
            ) {
                MarkdownRichText(
                    text = block.text,
                    style = MaterialTheme.typography.bodyMedium.copy(
                        fontStyle = FontStyle.Italic,
                        lineHeight = 21.sp
                    ),
                    color = cs.onSurfaceVariant,
                    cs = cs,
                    modifier = Modifier.padding(12.dp)
                )
            }
        }

        is MarkdownBlock.CodeBlock -> {
            Surface(
                shape = RoundedCornerShape(14.dp),
                color = cs.surfaceContainerHighest,
                modifier = Modifier.fillMaxWidth()
            ) {
                Text(
                    text = block.code,
                    style = MaterialTheme.typography.bodySmall.copy(
                        fontFamily = FontFamily.Monospace,
                        lineHeight = 18.sp
                    ),
                    color = cs.onSurface,
                    modifier = Modifier
                        .horizontalScroll(rememberScrollState())
                        .padding(12.dp)
                )
            }
        }

        MarkdownBlock.Divider -> {
            HorizontalDivider(
                color = hairlineColor(),
                modifier = Modifier.padding(vertical = 2.dp)
            )
        }

        is MarkdownBlock.Paragraph -> {
            MarkdownRichText(
                text = block.text,
                style = MaterialTheme.typography.bodyMedium.copy(lineHeight = 22.sp),
                color = cs.onSurfaceVariant,
                cs = cs
            )
        }
    }
}
