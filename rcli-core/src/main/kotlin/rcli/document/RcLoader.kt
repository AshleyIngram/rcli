package rcli.document

import androidx.compose.remote.core.CoreDocument
import androidx.compose.remote.core.RemoteComposeBuffer
import java.io.ByteArrayInputStream
import java.io.InputStream
import java.nio.file.Path
import kotlin.io.path.inputStream
import kotlin.io.path.name

/** A Remote Compose document inflated by `remote-core`. */
class RcDocument(
    val sourceName: String,
    val bytes: ByteArray,
    val document: CoreDocument,
)

object RcLoader {
    fun load(bytes: ByteArray, sourceName: String = "stdin"): RcDocument {
        val buffer = RemoteComposeBuffer.fromInputStream(ByteArrayInputStream(bytes))
        val document = CoreDocument()
        document.initFromBuffer(buffer)
        if (document.operations.isEmpty()) {
            throw IllegalArgumentException("No operations in $sourceName")
        }
        return RcDocument(sourceName, bytes, document)
    }

    fun load(stream: InputStream, sourceName: String): RcDocument {
        return load(stream.readBytes(), sourceName)
    }

    fun load(path: Path): RcDocument = path.inputStream().use { load(it, path.name) }
}
