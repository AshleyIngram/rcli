package rcli.play

import androidx.compose.remote.core.PaintContext
import androidx.compose.remote.core.RemoteContext
import androidx.compose.remote.core.VariableSupport
import androidx.compose.remote.core.operations.FloatExpression
import androidx.compose.remote.core.operations.ShaderData
import androidx.compose.remote.core.operations.utilities.ArrayAccess
import androidx.compose.remote.core.operations.utilities.DataMap
import androidx.compose.remote.core.types.LongConstant
import java.awt.image.BufferedImage

/**
 * JVM host for a [androidx.compose.remote.core.CoreDocument]. Values live in the document's
 * [androidx.compose.remote.core.RemoteComposeState], which the document installs during
 * [androidx.compose.remote.core.CoreDocument.initializeContext].
 */
class HostRemoteContext : RemoteContext() {
    val bitmaps = HashMap<Int, BufferedImage>()
    val hostActions = ArrayList<String>()

    private class VarEntry(val id: Int, val type: Int)

    private val names = HashMap<String, ArrayList<VarEntry>>()

    override fun loadPathData(instanceId: Int, winding: Int, floatPath: FloatArray) {
        mRemoteComposeState.putPathData(instanceId, floatPath)
        mRemoteComposeState.putPathWinding(instanceId, winding)
    }

    override fun getPathData(instanceId: Int): FloatArray? = mRemoteComposeState.getPathData(instanceId)

    override fun loadVariableName(varName: String, varId: Int, varType: Int) {
        val list = names.getOrPut(varName) { ArrayList() }
        if (list.none { it.id == varId && it.type == varType }) {
            list.add(VarEntry(varId, varType))
        }
    }

    override fun loadColor(id: Int, color: Int) {
        mRemoteComposeState.updateColor(id, color)
    }

    override fun setNamedColorOverride(colorName: String, color: Int) {
        names[colorName]?.forEach { loadColor(it.id, color) }
    }

    override fun setNamedStringOverride(stringName: String, value: String) {
        names[stringName]?.forEach { loadText(it.id, value) }
    }

    override fun clearNamedStringOverride(stringName: String) {
        names[stringName]?.forEach { mRemoteComposeState.clearDataOverride(it.id) }
    }

    override fun setNamedBooleanOverride(booleanName: String, value: Boolean) {
        names[booleanName]?.forEach { overrideInteger(it.id, if (value) 1 else 0) }
    }

    override fun clearNamedBooleanOverride(booleanName: String) {
        names[booleanName]?.forEach { mRemoteComposeState.clearIntegerOverride(it.id) }
    }

    override fun setNamedIntegerOverride(integerName: String, value: Int) {
        names[integerName]?.forEach { overrideInteger(it.id, value) }
    }

    override fun clearNamedIntegerOverride(integerName: String) {
        names[integerName]?.forEach { mRemoteComposeState.clearIntegerOverride(it.id) }
    }

    override fun setNamedFloatOverride(floatName: String, value: Float) {
        names[floatName]?.forEach { overrideFloat(it.id, value) }
    }

    override fun clearNamedFloatOverride(floatName: String) {
        names[floatName]?.forEach { mRemoteComposeState.clearFloatOverride(it.id) }
    }

    override fun setNamedLong(name: String, value: Long) {
        names[name]?.forEach { entry ->
            val obj = mRemoteComposeState.getObject(entry.id)
            if (obj is LongConstant) {
                obj.value = value
            }
        }
    }

    override fun setNamedDataOverride(dataName: String, value: Any) {
        names[dataName]?.forEach { mRemoteComposeState.overrideData(it.id, value) }
    }

    override fun clearNamedDataOverride(dataName: String) {
        names[dataName]?.forEach { mRemoteComposeState.clearDataOverride(it.id) }
    }

    override fun addCollection(id: Int, collection: ArrayAccess) {
        mRemoteComposeState.addCollection(id, collection)
    }

    override fun putDataMap(id: Int, map: DataMap) {
        mRemoteComposeState.putDataMap(id, map)
    }

    override fun getDataMap(id: Int): DataMap? = mRemoteComposeState.getDataMap(id)

    override fun runAction(id: Int, metadata: String) {
        coreDocument?.performClick(this, id, metadata)
    }

    override fun runNamedAction(id: Int, value: Any?) {
        val text = getText(id) ?: return
        hostActions += text
        coreDocument?.runNamedAction(text, value)
    }

    override fun putObject(id: Int, value: Any) {
        mRemoteComposeState.updateObject(id, value)
    }

    override fun getObject(id: Int): Any? = mRemoteComposeState.getObject(id)

    override fun hapticEffect(type: Int) {
        // Profiles reject haptic operations. Click modifiers also ask for a ripple haptic;
        // a terminal has nothing to pulse.
    }

    override fun loadBitmap(
        imageId: Int,
        encoding: Short,
        type: Short,
        width: Int,
        height: Int,
        bitmap: ByteArray,
    ) {
        val image = decodeBitmap(bitmap, width, height)
        if (image != null) {
            bitmaps[imageId] = image
        }
    }

    override fun loadText(id: Int, text: String) {
        if (!mRemoteComposeState.containsId(id)) {
            mRemoteComposeState.cacheData(id, text)
        } else {
            mRemoteComposeState.updateData(id, text)
        }
    }

    override fun getText(id: Int): String? {
        val value = mRemoteComposeState.getFromId(id)
        return value as? String
    }

    override fun loadFloat(id: Int, value: Float) {
        mRemoteComposeState.updateFloat(id, value)
    }

    override fun overrideFloat(id: Int, value: Float) {
        mRemoteComposeState.overrideFloat(id, value)
    }

    override fun loadInteger(id: Int, value: Int) {
        mRemoteComposeState.updateInteger(id, value)
    }

    override fun overrideInteger(id: Int, value: Int) {
        mRemoteComposeState.overrideInteger(id, value)
    }

    override fun overrideText(id: Int, valueId: Int) {
        val text = getText(valueId) ?: return
        // overrideData sticks across later TextData loads, which replay the original string.
        mRemoteComposeState.overrideData(id, text)
    }

    override fun loadAnimatedFloat(id: Int, animatedFloat: FloatExpression) {
        mRemoteComposeState.cacheData(id, animatedFloat)
    }

    override fun loadShader(id: Int, value: ShaderData) {
        mRemoteComposeState.cacheData(id, value)
    }

    override fun getFloat(id: Int): Float = mRemoteComposeState.getFloat(id)

    override fun getInteger(id: Int): Int = mRemoteComposeState.getInteger(id)

    override fun getLong(id: Int): Long {
        val obj = mRemoteComposeState.getObject(id)
        return if (obj is LongConstant) obj.value else 0L
    }

    override fun getColor(id: Int): Int = mRemoteComposeState.getColor(id)

    override fun listensTo(id: Int, variableSupport: VariableSupport) {
        mRemoteComposeState.listenToVar(id, variableSupport)
    }

    override fun getListeners(id: Int): ArrayList<VariableSupport>? = mRemoteComposeState.getListeners(id)

    override fun updateOps(): Int = mRemoteComposeState.getOpsToUpdate(this, currentTime)

    override fun getShader(id: Int): ShaderData? = mRemoteComposeState.getFromId(id) as? ShaderData

    override fun addClickArea(
        id: Int,
        contentDescriptionId: Int,
        left: Float,
        top: Float,
        right: Float,
        bottom: Float,
        metadataId: Int,
    ) {
        coreDocument?.addClickArea(
            id,
            getText(contentDescriptionId),
            left,
            top,
            right,
            bottom,
            getText(metadataId),
        )
    }

    fun paintContextOrNull(): PaintContext? = paintContext

    private val coreDocument get() = getDocument()
}

private fun decodeBitmap(bytes: ByteArray, width: Int, height: Int): BufferedImage? {
    val decoded = javax.imageio.ImageIO.read(java.io.ByteArrayInputStream(bytes))
    if (decoded != null) {
        return decoded
    }
    if (width <= 0 || height <= 0 || bytes.size < width * height * 4) {
        return null
    }
    val image = BufferedImage(width, height, BufferedImage.TYPE_INT_ARGB)
    var offset = 0
    for (y in 0 until height) {
        for (x in 0 until width) {
            val r = bytes[offset].toInt() and 0xFF
            val g = bytes[offset + 1].toInt() and 0xFF
            val b = bytes[offset + 2].toInt() and 0xFF
            val a = bytes[offset + 3].toInt() and 0xFF
            image.setRGB(x, y, (a shl 24) or (r shl 16) or (g shl 8) or b)
            offset += 4
        }
    }
    return image
}
