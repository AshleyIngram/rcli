package rcli.documents

import androidx.compose.remote.core.CoreDocument
import androidx.compose.remote.core.RcPlatformServices
import androidx.compose.remote.core.RcProfiles
import androidx.compose.remote.creation.CreationDisplayInfo
import androidx.compose.remote.creation.JvmRcPlatformServices
import androidx.compose.remote.creation.RemoteComposeWriter
import androidx.compose.remote.creation.dsl.Modifier
import androidx.compose.remote.creation.dsl.RcDensityBehavior
import androidx.compose.remote.creation.dsl.RcHaptic
import androidx.compose.remote.creation.dsl.RcHeaderTag
import androidx.compose.remote.creation.dsl.RcPaintStyle
import androidx.compose.remote.creation.dsl.RcProfile
import androidx.compose.remote.creation.dsl.createRcBuffer
import androidx.compose.remote.creation.dsl.fillMaxSize
import androidx.compose.remote.creation.dsl.onClick
import androidx.compose.remote.creation.dsl.onTouchDown
import androidx.compose.remote.creation.dsl.padding
import androidx.compose.remote.creation.dsl.rsp
import androidx.compose.remote.creation.dsl.size
import androidx.compose.remote.creation.profile.Profile
import androidx.compose.remote.creation.profile.RemoteComposeWriterFactory
import java.awt.Color
import java.awt.image.BufferedImage
import java.nio.file.Path
import kotlin.io.path.createDirectories
import kotlin.io.path.writeBytes

/**
 * Writes sample `.rc` documents for the player tests.
 *
 * This is a fixture generator, not a player command and not an authoring CLI.
 * It uses the JVM creation core (the public document writer). `remote-creation-compose`
 * capture entry points in 1.0.0-alpha24 are internal, so fixtures are authored here.
 */
fun main(args: Array<String>) {
    val out = if (args.isNotEmpty()) Path.of(args[0]) else Path.of("fixtures")
    out.createDirectories()
    write(out.resolve("hello.rc"), helloDocument())
    write(out.resolve("kitty.rc"), kittyDocument())
    write(out.resolve("rejected.rc"), rejectedDocument())
    println("wrote fixtures to $out")
}

private fun write(path: Path, bytes: ByteArray) {
    path.writeBytes(bytes)
    println("${path.fileName} (${bytes.size} bytes)")
}

private fun profile(): RcProfile {
    val platform: RcPlatformServices = JvmRcPlatformServices()
    val factory = RemoteComposeWriterFactory { info: CreationDisplayInfo, writerProfile: Profile, callback: Any? ->
        RemoteComposeWriter(info, "", writerProfile, callback)
    }
    val creation = Profile(
        CoreDocument.DOCUMENT_API_LEVEL,
        RcProfiles.PROFILE_ANDROIDX,
        platform,
        factory,
    )
    return RcProfile(creation)
}

private fun helloDocument(): ByteArray = createRcBuffer(
    profile(),
    RcHeaderTag.docWidth(640),
    RcHeaderTag.docHeight(384),
    RcHeaderTag.densityBehavior(RcDensityBehavior.Pixels),
    RcHeaderTag.contentDescription("Hello from rcli"),
) {
    Column(Modifier.fillMaxSize().padding(8f)) {
        Text("Hello rcli", fontSize = 16.rsp)
        Row {
            Text("Left", fontSize = 16.rsp)
            Text("Right", fontSize = 16.rsp)
        }
        val label = remoteText("Click me")
        Text(
            label,
            fontSize = 16.rsp,
            modifier = Modifier.onClick { setValue(label, "Clicked") },
        )
    }
}

private fun kittyDocument(): ByteArray {
    val swatch = BufferedImage(8, 8, BufferedImage.TYPE_INT_ARGB)
    for (y in 0 until 8) {
        for (x in 0 until 8) {
            swatch.setRGB(x, y, Color(0x22, 0x66, 0xCC, 0xFF).rgb)
        }
    }
    return createRcBuffer(
        profile(),
        RcHeaderTag.docWidth(640),
        RcHeaderTag.docHeight(384),
        RcHeaderTag.densityBehavior(RcDensityBehavior.Pixels),
        RcHeaderTag.contentDescription("Kitty paint sample"),
    ) {
        Column(Modifier.padding(8f)) {
            Text("Shape", fontSize = 16.rsp)
            Canvas(Modifier.size(80f, 64f)) {
                val path = remotePathData {
                    moveTo(4f, 60f)
                    lineTo(76f, 60f)
                    lineTo(40f, 8f)
                    close()
                }
                paint {
                    color(0xFFCC4400.toInt())
                    style(RcPaintStyle.Fill)
                }
                drawPath(path)
                val image = remoteBitmap(swatch)
                drawBitmap(image, 8f, 8f, 28f, 28f)
            }
        }
    }
}

private fun rejectedDocument(): ByteArray = createRcBuffer(
    profile(),
    RcHeaderTag.docWidth(320),
    RcHeaderTag.docHeight(180),
    RcHeaderTag.densityBehavior(RcDensityBehavior.Pixels),
    RcHeaderTag.contentDescription("Rejected operations"),
) {
    shader("half4 main(float2 p) { return half4(1.0, 0.0, 0.0, 1.0); }")
    performHaptic(RcHaptic.Confirm)
    Text(
        "No touch",
        fontSize = 16.rsp,
        modifier = Modifier.onTouchDown { hostAction("touch-down") },
    )
}
