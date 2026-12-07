package com.example.cloner

import java.io.ByteArrayOutputStream
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.charset.StandardCharsets

/**
 * Configuration for rewriting an Android binary XML (AXML) AndroidManifest.xml
 * to produce an independently installable clone package.
 */
data class ManifestRewriteConfig(
    val newPackageName: String,
    val cloneSuffix: String,
    val customLabel: String? = null,
    val stripSharedUserId: Boolean = true,
    val disambiguateProviders: Boolean = true,
    val disambiguatePermissions: Boolean = true,
    val isSplitManifest: Boolean = false
)

data class ManifestInspection(
    val packageName: String,
    val sharedUserId: String?,
    val label: String?,
    val splitName: String?,
    val providerAuthorities: List<String>,
    val declaredPermissions: List<String>,
    val componentCount: Int
)

/**
 * Pure Kotlin Android Binary XML (AXML) parser and rewriter.
 *
 * Modifies AndroidManifest.xml chunks in-place while preserving resource IDs,
 * namespaces, UTF-8 / UTF-16 string pools, and 4-byte chunk alignment.
 */
object AxmlManifestRewriter {

    private const val RES_STRING_POOL_TYPE = 0x0001
    private const val RES_XML_TYPE = 0x0003
    private const val RES_XML_START_NAMESPACE_TYPE = 0x0100
    private const val RES_XML_END_NAMESPACE_TYPE = 0x0101
    private const val RES_XML_START_ELEMENT_TYPE = 0x0102
    private const val RES_XML_END_ELEMENT_TYPE = 0x0103
    private const val RES_XML_CDATA_TYPE = 0x0104
    private const val RES_XML_RESOURCE_MAP_TYPE = 0x0180

    private const val FLAG_UTF8 = 1 shl 8
    private const val TYPE_STRING = 0x03

    private const val ATTR_LABEL = 0x01010001
    private const val ATTR_NAME = 0x01010003
    private const val ATTR_PERMISSION = 0x01010006
    private const val ATTR_SHARED_USER_ID = 0x0101000b
    private const val ATTR_AUTHORITIES = 0x01010018
    private const val ATTR_TARGET_ACTIVITY = 0x01010202
    private const val ATTR_SHARED_USER_LABEL = 0x01010261

    private const val ANDROID_NAMESPACE = "http://schemas.android.com/apk/res/android"

    private val COMPONENT_TAGS = setOf(
        "application", "activity", "activity-alias", "service", "receiver", "provider"
    )

    fun inspect(axmlBytes: ByteArray): ManifestInspection {
        val doc = parseAxml(axmlBytes)
        var packageName = ""
        var sharedUserId: String? = null
        var label: String? = null
        var splitName: String? = null
        val authorities = mutableListOf<String>()
        val permissions = mutableListOf<String>()
        var componentCount = 0

        for (chunk in doc.bodyChunks) {
            if (chunk !is StartElementChunk) continue
            val tagName = doc.stringOrNull(chunk.nameIdx) ?: continue
            when (tagName) {
                "manifest" -> {
                    for (attr in chunk.attributes) {
                        val aName = doc.stringOrNull(attr.nameIdx)
                        val aResId = doc.resourceIdFor(attr.nameIdx)
                        if (aName == "package" && attr.nsIdx == -1) {
                            packageName = attr.stringValue(doc) ?: packageName
                        } else if (aName == "split" && attr.nsIdx == -1) {
                            splitName = attr.stringValue(doc)
                        } else if (aResId == ATTR_SHARED_USER_ID || aName == "sharedUserId") {
                            sharedUserId = attr.stringValue(doc)
                        }
                    }
                }
                "application" -> {
                    for (attr in chunk.attributes) {
                        val aResId = doc.resourceIdFor(attr.nameIdx)
                        val aName = doc.stringOrNull(attr.nameIdx)
                        if (aResId == ATTR_LABEL || aName == "label") {
                            label = attr.stringValue(doc)
                        }
                    }
                }
                "provider" -> {
                    componentCount++
                    for (attr in chunk.attributes) {
                        val aResId = doc.resourceIdFor(attr.nameIdx)
                        val aName = doc.stringOrNull(attr.nameIdx)
                        if (aResId == ATTR_AUTHORITIES || aName == "authorities") {
                            attr.stringValue(doc)?.split(";")?.filter { it.isNotBlank() }?.let {
                                authorities.addAll(it)
                            }
                        }
                    }
                }
                "permission", "permission-tree" -> {
                    for (attr in chunk.attributes) {
                        val aResId = doc.resourceIdFor(attr.nameIdx)
                        val aName = doc.stringOrNull(attr.nameIdx)
                        if (aResId == ATTR_NAME || aName == "name") {
                            attr.stringValue(doc)?.let { permissions.add(it) }
                        }
                    }
                }
                in COMPONENT_TAGS -> componentCount++
            }
        }

        return ManifestInspection(
            packageName = packageName,
            sharedUserId = sharedUserId,
            label = label,
            splitName = splitName,
            providerAuthorities = authorities,
            declaredPermissions = permissions,
            componentCount = componentCount
        )
    }

    fun rewrite(axmlBytes: ByteArray, config: ManifestRewriteConfig): ByteArray {
        val doc = parseAxml(axmlBytes)

        // Pass 1: discover original package name, android namespace index, and app-declared custom permissions
        var originalPackage = ""
        val declaredPermissions = mutableSetOf<String>()
        var androidNsIdx = doc.strings.indexOf(ANDROID_NAMESPACE)

        for (chunk in doc.bodyChunks) {
            if (chunk is StartElementChunk) {
                val tagName = doc.stringOrNull(chunk.nameIdx) ?: continue
                if (tagName == "manifest") {
                    for (attr in chunk.attributes) {
                        if (attr.nsIdx == -1 && doc.stringOrNull(attr.nameIdx) == "package") {
                            originalPackage = attr.stringValue(doc) ?: ""
                        }
                    }
                } else if (tagName == "permission" || tagName == "permission-tree") {
                    for (attr in chunk.attributes) {
                        val resId = doc.resourceIdFor(attr.nameIdx)
                        if (resId == ATTR_NAME || doc.stringOrNull(attr.nameIdx) == "name") {
                            attr.stringValue(doc)?.let { perm ->
                                if (!perm.startsWith("android.permission.") &&
                                    !perm.startsWith("com.android.")
                                ) {
                                    declaredPermissions.add(perm)
                                }
                            }
                        }
                    }
                }
            }
        }

        require(originalPackage.isNotBlank()) {
            "Invalid AndroidManifest.xml: missing manifest package attribute"
        }

        val newPkgIdx = doc.addOrGetString(config.newPackageName)
        val suffix = config.cloneSuffix

        // Pass 2: rewrite elements
        for (chunk in doc.bodyChunks) {
            if (chunk !is StartElementChunk) continue
            val tagName = doc.stringOrNull(chunk.nameIdx) ?: continue

            when (tagName) {
                "manifest" -> {
                    val iterator = chunk.attributes.listIterator()
                    while (iterator.hasNext()) {
                        val attr = iterator.next()
                        val attrName = doc.stringOrNull(attr.nameIdx)
                        val attrResId = doc.resourceIdFor(attr.nameIdx)
                        when {
                            attr.nsIdx == -1 && attrName == "package" -> {
                                attr.rawValueIdx = newPkgIdx
                                attr.valueType = TYPE_STRING
                                attr.valueData = newPkgIdx
                            }
                            config.stripSharedUserId &&
                                (attrResId == ATTR_SHARED_USER_ID ||
                                    attrResId == ATTR_SHARED_USER_LABEL ||
                                    attrName == "sharedUserId" ||
                                    attrName == "sharedUserLabel") -> {
                                iterator.remove()
                            }
                        }
                    }
                }

                "application" -> {
                    var labelUpdated = false
                    for (attr in chunk.attributes) {
                        val attrResId = doc.resourceIdFor(attr.nameIdx)
                        val attrName = doc.stringOrNull(attr.nameIdx)
                        when {
                            !config.isSplitManifest && !config.customLabel.isNullOrBlank() &&
                                (attrResId == ATTR_LABEL || attrName == "label") -> {
                                val labelIdx = doc.addOrGetString(config.customLabel)
                                attr.rawValueIdx = labelIdx
                                attr.valueType = TYPE_STRING
                                attr.valueData = labelIdx
                                labelUpdated = true
                            }
                            attrResId == ATTR_NAME || attrName == "name" -> {
                                expandRelativeClassName(doc, attr, originalPackage)
                            }
                            config.disambiguatePermissions &&
                                (attrResId == ATTR_PERMISSION || attrName == "permission") -> {
                                rewriteIfCustomPermission(doc, attr, declaredPermissions, suffix)
                            }
                        }
                    }
                    if (!config.isSplitManifest && !config.customLabel.isNullOrBlank() && !labelUpdated) {
                        val labelNameIdx = doc.findResourceStringIndex(ATTR_LABEL, "label")
                        if (labelNameIdx >= 0 && androidNsIdx >= 0) {
                            val labelValIdx = doc.addOrGetString(config.customLabel)
                            chunk.attributes.add(
                                AxmlAttribute(
                                    nsIdx = androidNsIdx,
                                    nameIdx = labelNameIdx,
                                    rawValueIdx = labelValIdx,
                                    valueType = TYPE_STRING,
                                    valueData = labelValIdx
                                )
                            )
                        }
                    }
                }

                "activity", "activity-alias", "service", "receiver", "provider" -> {
                    for (attr in chunk.attributes) {
                        val attrResId = doc.resourceIdFor(attr.nameIdx)
                        val attrName = doc.stringOrNull(attr.nameIdx)
                        when {
                            attrResId == ATTR_NAME || attrName == "name" -> {
                                expandRelativeClassName(doc, attr, originalPackage)
                            }
                            attrResId == ATTR_TARGET_ACTIVITY || attrName == "targetActivity" -> {
                                expandRelativeClassName(doc, attr, originalPackage)
                            }
                            tagName == "provider" && config.disambiguateProviders &&
                                (attrResId == ATTR_AUTHORITIES || attrName == "authorities") -> {
                                val raw = attr.stringValue(doc)
                                if (!raw.isNullOrBlank()) {
                                    val rewritten = raw.split(";")
                                        .filter { it.isNotBlank() }
                                        .joinToString(";") { auth ->
                                            if (auth.contains(originalPackage)) {
                                                auth.replace(originalPackage, config.newPackageName)
                                            } else {
                                                "$auth.$suffix"
                                            }
                                        }
                                    val idx = doc.addOrGetString(rewritten)
                                    attr.rawValueIdx = idx
                                    attr.valueType = TYPE_STRING
                                    attr.valueData = idx
                                }
                            }
                            config.disambiguatePermissions &&
                                (attrResId == ATTR_PERMISSION || attrName == "permission") -> {
                                rewriteIfCustomPermission(doc, attr, declaredPermissions, suffix)
                            }
                        }
                    }
                }

                "permission", "permission-tree", "uses-permission", "uses-permission-sdk-23" -> {
                    if (config.disambiguatePermissions && declaredPermissions.isNotEmpty()) {
                        for (attr in chunk.attributes) {
                            val attrResId = doc.resourceIdFor(attr.nameIdx)
                            val attrName = doc.stringOrNull(attr.nameIdx)
                            if (attrResId == ATTR_NAME || attrName == "name") {
                                rewriteIfCustomPermission(doc, attr, declaredPermissions, suffix)
                            }
                        }
                    }
                }
            }
        }

        return serializeAxml(doc)
    }

    private fun expandRelativeClassName(
        doc: AxmlDocument,
        attr: AxmlAttribute,
        originalPackage: String
    ) {
        val current = attr.stringValue(doc) ?: return
        if (current.isBlank()) return
        val expanded = when {
            current.startsWith(".") -> "$originalPackage$current"
            !current.contains(".") -> "$originalPackage.$current"
            else -> return
        }
        val idx = doc.addOrGetString(expanded)
        attr.rawValueIdx = idx
        attr.valueType = TYPE_STRING
        attr.valueData = idx
    }

    private fun rewriteIfCustomPermission(
        doc: AxmlDocument,
        attr: AxmlAttribute,
        declaredPermissions: Set<String>,
        suffix: String
    ) {
        val current = attr.stringValue(doc) ?: return
        if (current in declaredPermissions) {
            val idx = doc.addOrGetString("$current.$suffix")
            attr.rawValueIdx = idx
            attr.valueType = TYPE_STRING
            attr.valueData = idx
        }
    }

    // ---- Binary AXML Parsing & Serialization ----

    private class AxmlDocument(
        val strings: MutableList<String>,
        val stringPoolFlags: Int,
        val styleCount: Int,
        val rawStyleOffsets: ByteArray,
        val rawStyleData: ByteArray,
        val resourceIds: IntArray,
        val bodyChunks: MutableList<AxmlChunk>
    ) {
        fun stringOrNull(idx: Int): String? =
            if (idx in strings.indices) strings[idx] else null

        fun resourceIdFor(nameIdx: Int): Int =
            if (nameIdx in resourceIds.indices) resourceIds[nameIdx] else 0

        fun addOrGetString(value: String): Int {
            // Note: never reuse indices below resourceIds.size if the string wasn't already there,
            // because string indices 0 until resourceIds.size map 1:1 to resource IDs!
            val existing = strings.indexOf(value)
            if (existing >= 0) return existing
            // Ensure appended strings always lie past resourceIds table
            while (strings.size < resourceIds.size) {
                strings.add("")
            }
            strings.add(value)
            return strings.lastIndex
        }

        fun findResourceStringIndex(resId: Int, fallbackName: String): Int {
            for (i in resourceIds.indices) {
                if (resourceIds[i] == resId) return i
            }
            return strings.indexOf(fallbackName)
        }
    }

    private sealed class AxmlChunk {
        abstract fun toBytes(): ByteArray
    }

    private class RawChunk(private val bytes: ByteArray) : AxmlChunk() {
        override fun toBytes(): ByteArray = bytes
    }

    private class AxmlAttribute(
        var nsIdx: Int,
        var nameIdx: Int,
        var rawValueIdx: Int,
        var valueType: Int,
        var valueData: Int
    ) {
        fun stringValue(doc: AxmlDocument): String? {
            if (rawValueIdx >= 0) return doc.stringOrNull(rawValueIdx)
            if (valueType == TYPE_STRING) return doc.stringOrNull(valueData)
            return null
        }
    }

    private class StartElementChunk(
        val lineNumber: Int,
        val commentIdx: Int,
        val nsIdx: Int,
        val nameIdx: Int,
        val attrStart: Int,
        val attrSize: Int,
        var idIndex: Int,
        var classIndex: Int,
        var styleIndex: Int,
        val attributes: MutableList<AxmlAttribute>
    ) : AxmlChunk() {
        override fun toBytes(): ByteArray {
            val chunkSize = 36 + attributes.size * 20
            val buf = ByteBuffer.allocate(chunkSize).order(ByteOrder.LITTLE_ENDIAN)
            buf.putShort(RES_XML_START_ELEMENT_TYPE.toShort())
            buf.putShort(16.toShort()) // headerSize
            buf.putInt(chunkSize)
            buf.putInt(lineNumber)
            buf.putInt(commentIdx)
            buf.putInt(nsIdx)
            buf.putInt(nameIdx)
            buf.putShort(20.toShort()) // attributeStart
            buf.putShort(20.toShort()) // attributeSize
            buf.putShort(attributes.size.toShort())
            buf.putShort(if (idIndex <= attributes.size) idIndex.toShort() else 0.toShort())
            buf.putShort(if (classIndex <= attributes.size) classIndex.toShort() else 0.toShort())
            buf.putShort(if (styleIndex <= attributes.size) styleIndex.toShort() else 0.toShort())
            for (attr in attributes) {
                buf.putInt(attr.nsIdx)
                buf.putInt(attr.nameIdx)
                buf.putInt(attr.rawValueIdx)
                buf.putShort(8.toShort()) // Res_value.size
                buf.put(0.toByte()) // Res_value.res0
                buf.put(attr.valueType.toByte())
                buf.putInt(attr.valueData)
            }
            return buf.array()
        }
    }

    private fun parseAxml(bytes: ByteArray): AxmlDocument {
        val buf = ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN)
        require(bytes.size >= 8) { "AXML data too short" }
        val fileType = buf.short.toInt() and 0xFFFF
        val fileHeaderSize = buf.short.toInt() and 0xFFFF
        val fileSize = buf.int
        require(fileType == RES_XML_TYPE) {
            "Expected RES_XML_TYPE (0x0003), got 0x${fileType.toString(16)}"
        }

        var pos = fileHeaderSize
        val strings = mutableListOf<String>()
        var stringPoolFlags = 0
        var styleCount = 0
        var rawStyleOffsets = ByteArray(0)
        var rawStyleData = ByteArray(0)
        var resourceIds = IntArray(0)
        val bodyChunks = mutableListOf<AxmlChunk>()

        val limit = minOf(fileSize, bytes.size)
        while (pos + 8 <= limit) {
            buf.position(pos)
            val chunkType = buf.short.toInt() and 0xFFFF
            val chunkHeaderSize = buf.short.toInt() and 0xFFFF
            val chunkSize = buf.int
            if (chunkSize < 8 || pos + chunkSize > limit) break

            when (chunkType) {
                RES_STRING_POOL_TYPE -> {
                    val strCount = buf.int
                    styleCount = buf.int
                    stringPoolFlags = buf.int
                    val stringsStart = buf.int
                    val stylesStart = buf.int
                    val isUtf8 = (stringPoolFlags and FLAG_UTF8) != 0

                    val offsets = IntArray(strCount) { buf.int }
                    if (styleCount > 0) {
                        rawStyleOffsets = ByteArray(styleCount * 4)
                        buf.get(rawStyleOffsets)
                    }

                    val dataBase = pos + stringsStart
                    for (i in 0 until strCount) {
                        val sPos = dataBase + offsets[i]
                        strings.add(readPoolString(bytes, sPos, isUtf8))
                    }

                    if (styleCount > 0 && stylesStart > 0 && pos + stylesStart < pos + chunkSize) {
                        val styleLen = (pos + chunkSize) - (pos + stylesStart)
                        rawStyleData = bytes.copyOfRange(pos + stylesStart, pos + stylesStart + styleLen)
                    }
                }

                RES_XML_RESOURCE_MAP_TYPE -> {
                    val count = (chunkSize - chunkHeaderSize) / 4
                    buf.position(pos + chunkHeaderSize)
                    resourceIds = IntArray(count) { buf.int }
                }

                RES_XML_START_ELEMENT_TYPE -> {
                    val lineNumber = buf.int
                    val commentIdx = buf.int
                    val nsIdx = buf.int
                    val nameIdx = buf.int
                    val attrStart = buf.short.toInt() and 0xFFFF
                    val attrSize = buf.short.toInt() and 0xFFFF
                    val attrCount = buf.short.toInt() and 0xFFFF
                    val idIndex = buf.short.toInt() and 0xFFFF
                    val classIndex = buf.short.toInt() and 0xFFFF
                    val styleIndex = buf.short.toInt() and 0xFFFF

                    val attrs = mutableListOf<AxmlAttribute>()
                    val attrsBase = pos + chunkHeaderSize + attrStart
                    for (i in 0 until attrCount) {
                        val aPos = attrsBase + i * attrSize
                        buf.position(aPos)
                        val aNs = buf.int
                        val aName = buf.int
                        val aRawVal = buf.int
                        buf.short // valSize
                        buf.get() // res0
                        val aType = buf.get().toInt() and 0xFF
                        val aData = buf.int
                        attrs.add(AxmlAttribute(aNs, aName, aRawVal, aType, aData))
                    }
                    bodyChunks.add(
                        StartElementChunk(
                            lineNumber, commentIdx, nsIdx, nameIdx,
                            attrStart, attrSize, idIndex, classIndex, styleIndex, attrs
                        )
                    )
                }

                else -> {
                    bodyChunks.add(RawChunk(bytes.copyOfRange(pos, pos + chunkSize)))
                }
            }

            pos += chunkSize
        }

        return AxmlDocument(
            strings = strings,
            stringPoolFlags = stringPoolFlags,
            styleCount = styleCount,
            rawStyleOffsets = rawStyleOffsets,
            rawStyleData = rawStyleData,
            resourceIds = resourceIds,
            bodyChunks = bodyChunks
        )
    }

    private fun readPoolString(bytes: ByteArray, start: Int, isUtf8: Boolean): String {
        var idx = start
        if (isUtf8) {
            // Skip char length (1 or 2 bytes)
            val c1 = bytes[idx++].toInt() and 0xFF
            if ((c1 and 0x80) != 0) idx++
            // Read byte length (1 or 2 bytes)
            var byteLen = bytes[idx++].toInt() and 0xFF
            if ((byteLen and 0x80) != 0) {
                byteLen = ((byteLen and 0x7F) shl 8) or (bytes[idx++].toInt() and 0xFF)
            }
            return String(bytes, idx, byteLen, StandardCharsets.UTF_8)
        } else {
            var charLen = ((bytes[idx].toInt() and 0xFF) or ((bytes[idx + 1].toInt() and 0xFF) shl 8))
            idx += 2
            if ((charLen and 0x8000) != 0) {
                val low = ((bytes[idx].toInt() and 0xFF) or ((bytes[idx + 1].toInt() and 0xFF) shl 8))
                idx += 2
                charLen = ((charLen and 0x7FFF) shl 16) or low
            }
            val chars = CharArray(charLen)
            for (i in 0 until charLen) {
                val lo = bytes[idx + i * 2].toInt() and 0xFF
                val hi = bytes[idx + i * 2 + 1].toInt() and 0xFF
                chars[i] = ((hi shl 8) or lo).toChar()
            }
            return String(chars)
        }
    }

    private fun serializeAxml(doc: AxmlDocument): ByteArray {
        val stringPoolBytes = serializeStringPool(doc)
        val resMapBytes = if (doc.resourceIds.isNotEmpty()) {
            val size = 8 + doc.resourceIds.size * 4
            val b = ByteBuffer.allocate(size).order(ByteOrder.LITTLE_ENDIAN)
            b.putShort(RES_XML_RESOURCE_MAP_TYPE.toShort())
            b.putShort(8.toShort())
            b.putInt(size)
            for (id in doc.resourceIds) b.putInt(id)
            b.array()
        } else {
            ByteArray(0)
        }

        val bodyBytes = doc.bodyChunks.map { it.toBytes() }
        val totalSize = 8 + stringPoolBytes.size + resMapBytes.size + bodyBytes.sumOf { it.size }

        val out = ByteArrayOutputStream(totalSize)
        val header = ByteBuffer.allocate(8).order(ByteOrder.LITTLE_ENDIAN)
        header.putShort(RES_XML_TYPE.toShort())
        header.putShort(8.toShort())
        header.putInt(totalSize)
        out.write(header.array())
        out.write(stringPoolBytes)
        out.write(resMapBytes)
        for (chunk in bodyBytes) {
            out.write(chunk)
        }
        return out.toByteArray()
    }

    private fun serializeStringPool(doc: AxmlDocument): ByteArray {
        val isUtf8 = (doc.stringPoolFlags and FLAG_UTF8) != 0
        // Clear SORTED_FLAG (0x01) because we may have appended new strings
        val outFlags = doc.stringPoolFlags and 0x01.inv()

        val strData = ByteArrayOutputStream()
        val offsets = IntArray(doc.strings.size)

        for (i in doc.strings.indices) {
            offsets[i] = strData.size()
            val s = doc.strings[i]
            if (isUtf8) {
                writeLength8(strData, s.length)
                val utf8 = s.toByteArray(StandardCharsets.UTF_8)
                writeLength8(strData, utf8.size)
                strData.write(utf8)
                strData.write(0)
            } else {
                writeLength16(strData, s.length)
                for (ch in s) {
                    strData.write(ch.code and 0xFF)
                    strData.write((ch.code ushr 8) and 0xFF)
                }
                strData.write(0)
                strData.write(0)
            }
        }
        // Pad string data to 4-byte boundary
        while (strData.size() % 4 != 0) {
            strData.write(0)
        }

        val headerSize = 28
        val offsetsSize = doc.strings.size * 4 + doc.rawStyleOffsets.size
        val stringsStart = headerSize + offsetsSize
        val strDataBytes = strData.toByteArray()
        val hasStyles = doc.styleCount > 0 && doc.rawStyleData.isNotEmpty()
        val stylesStart = if (hasStyles) stringsStart + strDataBytes.size else 0

        val stylePad = if (hasStyles) (4 - (doc.rawStyleData.size % 4)) % 4 else 0
        val chunkSize = stringsStart + strDataBytes.size +
            if (hasStyles) doc.rawStyleData.size + stylePad else 0

        val buf = ByteBuffer.allocate(chunkSize).order(ByteOrder.LITTLE_ENDIAN)
        buf.putShort(RES_STRING_POOL_TYPE.toShort())
        buf.putShort(headerSize.toShort())
        buf.putInt(chunkSize)
        buf.putInt(doc.strings.size)
        buf.putInt(if (hasStyles) doc.styleCount else 0)
        buf.putInt(outFlags)
        buf.putInt(stringsStart)
        buf.putInt(stylesStart)
        for (off in offsets) buf.putInt(off)
        if (hasStyles) buf.put(doc.rawStyleOffsets)
        buf.put(strDataBytes)
        if (hasStyles) {
            buf.put(doc.rawStyleData)
            repeat(stylePad) { buf.put(0.toByte()) }
        }
        return buf.array()
    }

    private fun writeLength8(out: ByteArrayOutputStream, len: Int) {
        if (len >= 0x80) {
            out.write(((len ushr 8) and 0x7F) or 0x80)
            out.write(len and 0xFF)
        } else {
            out.write(len and 0x7F)
        }
    }

    private fun writeLength16(out: ByteArrayOutputStream, len: Int) {
        if (len >= 0x8000) {
            val hi = ((len ushr 16) and 0x7FFF) or 0x8000
            val lo = len and 0xFFFF
            out.write(hi and 0xFF)
            out.write((hi ushr 8) and 0xFF)
            out.write(lo and 0xFF)
            out.write((lo ushr 8) and 0xFF)
        } else {
            out.write(len and 0xFF)
            out.write((len ushr 8) and 0xFF)
        }
    }
}
