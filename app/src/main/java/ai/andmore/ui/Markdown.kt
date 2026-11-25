package ai.andmore.ui

import ai.andmore.device.AppLinks
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.LinkAnnotation
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.TextLinkStyles
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextDecoration
import androidx.compose.ui.text.withLink
import androidx.compose.ui.text.withStyle
import org.commonmark.node.*
import org.commonmark.parser.Parser

private val parser = Parser.builder().build()

@Composable
fun Markdown(value: String, open: (String) -> Unit) {
    val primary = MaterialTheme.colorScheme.primary
    val codeBg = MaterialTheme.colorScheme.surfaceVariant
    val content = remember(value, primary, codeBg, open) {
        val root = parser.parse(value)
        buildAnnotatedString {
            val linkStyle = TextLinkStyles(style = SpanStyle(color = primary, textDecoration = TextDecoration.Underline))
            val code = SpanStyle(fontFamily = FontFamily.Monospace, background = codeBg)
            fun render(node: Node, depth: Int = 0, ordered: Int? = null) {
                fun children(nextDepth: Int = depth) {
                    var child = node.firstChild
                    var index = (node as? OrderedList)?.markerStartNumber ?: 1
                    while (child != null) {
                        render(child, nextDepth, if (node is OrderedList) index++ else null)
                        child = child.next
                    }
                }
                when (node) {
                    is org.commonmark.node.Text -> append(node.literal)
                    is SoftLineBreak, is HardLineBreak -> append('\n')
                    is Paragraph -> { children(); if (node.next != null) append("\n\n") }
                    is Heading -> {
                        withStyle(SpanStyle(fontWeight = FontWeight.Bold)) { children() }
                        if (node.next != null) append("\n\n")
                    }
                    is Emphasis -> withStyle(SpanStyle(fontStyle = FontStyle.Italic)) { children() }
                    is StrongEmphasis -> withStyle(SpanStyle(fontWeight = FontWeight.Bold)) { children() }
                    is Code -> withStyle(code) { append(node.literal) }
                    is FencedCodeBlock -> withStyle(code) { append(node.literal.trimEnd()); append("\n\n") }
                    is IndentedCodeBlock -> withStyle(code) { append(node.literal.trimEnd()); append("\n\n") }
                    is BlockQuote -> { append("│ "); children(depth + 1); append("\n\n") }
                    is ThematicBreak -> append("────────\n")
                    is Link -> if (AppLinks.validHttps(node.destination)) {
                        withLink(LinkAnnotation.Url(node.destination, linkStyle) { open(node.destination) }) { children() }
                    } else children()
                    is BulletList, is OrderedList -> {
                        children(depth + 1)
                        if (node.next != null) append('\n')
                    }
                    is ListItem -> {
                        append("  ".repeat((depth - 1).coerceAtLeast(0)))
                        append(ordered?.let { "$it. " } ?: "• ")
                        children()
                        if (length == 0 || this[length - 1] != '\n') append('\n')
                    }
                    is HtmlInline -> append(node.literal)
                    is HtmlBlock -> append(node.literal)
                    else -> children()
                }
            }
            render(root)
        }.trimEnd()
    }
    SelectionContainer { Text(content, style = MaterialTheme.typography.bodyLarge) }
}

private fun AnnotatedString.trimEnd(): AnnotatedString = subSequence(0, text.trimEnd().length)
