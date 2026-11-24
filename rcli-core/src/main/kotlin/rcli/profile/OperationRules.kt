package rcli.profile

import androidx.compose.remote.core.Operation
import androidx.compose.remote.core.operations.layout.Container
import androidx.compose.remote.core.operations.layout.modifiers.ComponentModifiers
import androidx.compose.remote.core.Operations
import androidx.compose.remote.core.operations.BitmapData
import androidx.compose.remote.core.operations.BitmapFontData
import androidx.compose.remote.core.operations.ClipPath
import androidx.compose.remote.core.operations.DrawArc
import androidx.compose.remote.core.operations.DrawBitmap
import androidx.compose.remote.core.operations.DrawBitmapInt
import androidx.compose.remote.core.operations.DrawBitmapScaled
import androidx.compose.remote.core.operations.DrawCircle
import androidx.compose.remote.core.operations.DrawLine
import androidx.compose.remote.core.operations.DrawOval
import androidx.compose.remote.core.operations.DrawPath
import androidx.compose.remote.core.operations.DrawRect
import androidx.compose.remote.core.operations.DrawRoundRect
import androidx.compose.remote.core.operations.DrawSector
import androidx.compose.remote.core.operations.DrawText
import androidx.compose.remote.core.operations.DrawTextOnPath
import androidx.compose.remote.core.operations.DrawToBitmap
import androidx.compose.remote.core.operations.DrawTweenPath
import androidx.compose.remote.core.operations.HapticFeedback
import androidx.compose.remote.core.operations.MatrixFromPath
import androidx.compose.remote.core.operations.ParticlesCompare
import androidx.compose.remote.core.operations.ParticlesCreate
import androidx.compose.remote.core.operations.ParticlesLoop
import androidx.compose.remote.core.operations.PathAppend
import androidx.compose.remote.core.operations.PathCombine
import androidx.compose.remote.core.operations.PathCreate
import androidx.compose.remote.core.operations.PathData
import androidx.compose.remote.core.operations.PathExpression
import androidx.compose.remote.core.operations.PathTween
import androidx.compose.remote.core.operations.ShaderData
import androidx.compose.remote.core.operations.TouchExpression
import androidx.compose.remote.core.operations.layout.ImpulseOperation
import androidx.compose.remote.core.operations.layout.ImpulseProcess
import androidx.compose.remote.core.operations.layout.TouchCancelModifierOperation
import androidx.compose.remote.core.operations.layout.TouchDownModifierOperation
import androidx.compose.remote.core.operations.layout.TouchUpModifierOperation
import androidx.compose.remote.core.operations.layout.managers.CanvasLayout
import androidx.compose.remote.core.operations.layout.managers.ImageLayout
import androidx.compose.remote.core.operations.AddMesh2D
import androidx.compose.remote.core.operations.DrawMesh2D
import androidx.compose.remote.core.operations.MatrixFromMesh2D

data class OpFact(
    val opcode: Int,
    val opcodeName: String,
    val typeName: String,
    val capability: Capability,
)

private data class Rule(
    val type: Class<out Operation>,
    val opcode: Int,
    val opcodeName: String,
    val capability: Capability,
)

private val rules = listOf(
    Rule(ShaderData::class.java, Operations.DATA_SHADER, "DATA_SHADER", Capability.SHADER),
    Rule(ParticlesCreate::class.java, Operations.PARTICLE_DEFINE, "PARTICLE_DEFINE", Capability.PARTICLES),
    Rule(ParticlesLoop::class.java, Operations.PARTICLE_LOOP, "PARTICLE_LOOP", Capability.PARTICLES),
    Rule(ParticlesCompare::class.java, Operations.PARTICLE_COMPARE, "PARTICLE_COMPARE", Capability.PARTICLES),
    Rule(ImpulseOperation::class.java, Operations.IMPULSE_START, "IMPULSE_START", Capability.PARTICLES),
    Rule(ImpulseProcess::class.java, Operations.IMPULSE_PROCESS, "IMPULSE_PROCESS", Capability.PARTICLES),
    Rule(PathData::class.java, Operations.DATA_PATH, "DATA_PATH", Capability.PATH),
    Rule(PathCreate::class.java, Operations.PATH_CREATE, "PATH_CREATE", Capability.PATH),
    Rule(PathAppend::class.java, Operations.PATH_ADD, "PATH_ADD", Capability.PATH),
    Rule(PathCombine::class.java, Operations.PATH_COMBINE, "PATH_COMBINE", Capability.PATH),
    Rule(PathTween::class.java, Operations.PATH_TWEEN, "PATH_TWEEN", Capability.PATH),
    Rule(PathExpression::class.java, Operations.PATH_EXPRESSION, "PATH_EXPRESSION", Capability.PATH),
    Rule(DrawPath::class.java, Operations.DRAW_PATH, "DRAW_PATH", Capability.PATH),
    Rule(DrawTweenPath::class.java, Operations.DRAW_TWEEN_PATH, "DRAW_TWEEN_PATH", Capability.PATH),
    Rule(DrawTextOnPath::class.java, Operations.DRAW_TEXT_ON_PATH, "DRAW_TEXT_ON_PATH", Capability.PATH),
    Rule(ClipPath::class.java, Operations.CLIP_PATH, "CLIP_PATH", Capability.PATH),
    Rule(MatrixFromPath::class.java, Operations.MATRIX_FROM_PATH, "MATRIX_FROM_PATH", Capability.PATH),
    Rule(AddMesh2D::class.java, Operations.ADD_MESH_2D, "ADD_MESH_2D", Capability.MESH3D),
    Rule(DrawMesh2D::class.java, Operations.DRAW_MESH_2D, "DRAW_MESH_2D", Capability.MESH3D),
    Rule(MatrixFromMesh2D::class.java, Operations.MATRIX_FROM_MESH_2D, "MATRIX_FROM_MESH_2D", Capability.MESH3D),
    Rule(BitmapData::class.java, Operations.DATA_BITMAP, "DATA_BITMAP", Capability.BITMAP),
    Rule(BitmapFontData::class.java, Operations.DATA_BITMAP_FONT, "DATA_BITMAP_FONT", Capability.BITMAP),
    Rule(DrawBitmap::class.java, Operations.DRAW_BITMAP, "DRAW_BITMAP", Capability.BITMAP),
    Rule(DrawBitmapInt::class.java, Operations.DRAW_BITMAP_INT, "DRAW_BITMAP_INT", Capability.BITMAP),
    Rule(DrawBitmapScaled::class.java, Operations.DRAW_BITMAP_SCALED, "DRAW_BITMAP_SCALED", Capability.BITMAP),
    Rule(DrawToBitmap::class.java, Operations.DRAW_TO_BITMAP, "DRAW_TO_BITMAP", Capability.BITMAP),
    Rule(ImageLayout::class.java, Operations.LAYOUT_IMAGE, "LAYOUT_IMAGE", Capability.BITMAP),
    Rule(HapticFeedback::class.java, Operations.HAPTIC_FEEDBACK, "HAPTIC_FEEDBACK", Capability.HAPTIC),
    Rule(TouchExpression::class.java, Operations.TOUCH_EXPRESSION, "TOUCH_EXPRESSION", Capability.POINTER_TOUCH),
    Rule(TouchDownModifierOperation::class.java, Operations.MODIFIER_TOUCH_DOWN, "MODIFIER_TOUCH_DOWN", Capability.POINTER_TOUCH),
    Rule(TouchUpModifierOperation::class.java, Operations.MODIFIER_TOUCH_UP, "MODIFIER_TOUCH_UP", Capability.POINTER_TOUCH),
    Rule(TouchCancelModifierOperation::class.java, Operations.MODIFIER_TOUCH_CANCEL, "MODIFIER_TOUCH_CANCEL", Capability.POINTER_TOUCH),
    Rule(DrawRect::class.java, Operations.DRAW_RECT, "DRAW_RECT", Capability.CANVAS_PAINT),
    Rule(DrawCircle::class.java, Operations.DRAW_CIRCLE, "DRAW_CIRCLE", Capability.CANVAS_PAINT),
    Rule(DrawOval::class.java, Operations.DRAW_OVAL, "DRAW_OVAL", Capability.CANVAS_PAINT),
    Rule(DrawLine::class.java, Operations.DRAW_LINE, "DRAW_LINE", Capability.CANVAS_PAINT),
    Rule(DrawRoundRect::class.java, Operations.DRAW_ROUND_RECT, "DRAW_ROUND_RECT", Capability.CANVAS_PAINT),
    Rule(DrawArc::class.java, Operations.DRAW_ARC, "DRAW_ARC", Capability.CANVAS_PAINT),
    Rule(DrawSector::class.java, Operations.DRAW_SECTOR, "DRAW_SECTOR", Capability.CANVAS_PAINT),
    Rule(DrawText::class.java, Operations.DRAW_TEXT_RUN, "DRAW_TEXT_RUN", Capability.CANVAS_PAINT),
    Rule(CanvasLayout::class.java, Operations.LAYOUT_CANVAS, "LAYOUT_CANVAS", Capability.CANVAS_PAINT),
)

fun classify(op: Operation): OpFact? {
    val rule = rules.firstOrNull { it.type.isInstance(op) }
    if (rule != null) {
        return OpFact(rule.opcode, rule.opcodeName, op.javaClass.simpleName, rule.capability)
    }
    val name = op.javaClass.simpleName
    val capability = when {
        name.contains("Shader") -> Capability.SHADER
        name.contains("Particle") || name.contains("Impulse") -> Capability.PARTICLES
        name.contains("Mesh") || name.contains("3D") -> Capability.MESH3D
        name.contains("Haptic") -> Capability.HAPTIC
        name.contains("Bitmap") || name.contains("ImageLayout") -> Capability.BITMAP
        name.contains("Path") -> Capability.PATH
        name.contains("Touch") -> Capability.POINTER_TOUCH
        else -> return null
    }
    return OpFact(-1, name, name, capability)
}

fun eachOperation(operations: List<Operation>, visit: (Operation) -> Unit) {
    fun walk(op: Operation) {
        visit(op)
        val children = when (op) {
            is ComponentModifiers -> op.list
            is Container -> op.list
            else -> emptyList()
        }
        for (child in children) {
            walk(child)
        }
    }
    operations.forEach(::walk)
}
