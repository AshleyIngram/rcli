package rcli.dump

import androidx.compose.remote.core.operations.Header
import androidx.compose.remote.core.operations.TextData
import rcli.document.RcDocument
import rcli.profile.eachOperation

object DocumentDump {
    fun render(document: RcDocument): String = buildString {
        val core = document.document
        appendLine("source: ${document.sourceName}")
        appendLine("bytes: ${document.bytes.size}")
        val header = core.operations.filterIsInstance<Header>().firstOrNull()
        val width = core.width.takeIf { it > 0 } ?: (header?.get(Header.DOC_WIDTH) as? Int) ?: 0
        val height = core.height.takeIf { it > 0 } ?: (header?.get(Header.DOC_HEIGHT) as? Int) ?: 0
        appendLine("width: $width")
        appendLine("height: $height")
        val description = core.contentDescription
        if (!description.isNullOrBlank()) {
            appendLine("description: $description")
        }
        appendLine("components: ${core.componentCount}")
        appendLine()
        appendLine("text:")
        var texts = 0
        eachOperation(core.operations) { op ->
            if (op is TextData) {
                texts++
                appendLine("  [${op.mTextId}] ${op.mText}")
            }
        }
        if (texts == 0) {
            appendLine("  (none)")
        }
        appendLine()
        appendLine("operations:")
        eachOperation(core.operations) { op ->
            val extra = if (op is TextData) " \"${op.mText}\"" else ""
            appendLine("  ${op.javaClass.simpleName}$extra")
        }
        appendLine()
        appendLine("hierarchy:")
        val hierarchy = core.displayHierarchy().trimEnd()
        if (hierarchy.isEmpty()) {
            appendLine("  (empty)")
        } else {
            appendLine(hierarchy)
        }
    }.trimEnd()
}
