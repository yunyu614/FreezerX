package dev.freezerx.xposed.compat

import java.io.File
import java.util.zip.ZipFile

/**
 * [TypeLookup] that reads DEX files directly. It lets the hook table be checked on a desktop
 * against the exact jars shipped on a device, without that device being present.
 *
 * Only the DEX tables needed for signatures are read: strings, types, protos, method ids and
 * each class's method list.
 */
class DexTypeLookup(files: Collection<File>) : TypeLookup {
    private val classes = HashMap<String, MutableList<MethodView>>()

    init {
        for (file in files) dexFilesOf(file).forEach { parse(it) }
    }

    val classCount: Int get() = classes.size

    fun classNames(): Set<String> = classes.keys

    override fun methodsOf(className: String): List<MethodView>? = classes[className]

    private fun dexFilesOf(file: File): List<ByteArray> {
        val name = file.name.lowercase()
        return when {
            name.endsWith(".dex") -> listOf(file.readBytes())
            (name.endsWith(".jar") || name.endsWith(".apk")) -> ZipFile(file).use { zip ->
                zip.entries().asSequence().filter { DEX_ENTRY.matches(it.name) }.map { entry ->
                    zip.getInputStream(entry).use { it.readBytes() }
                }.toList()
            }
            else -> emptyList()
        }
    }

    private fun parse(dex: ByteArray) {
        require(String(dex, 0, 4) == "dex\n") { "not a DEX file" }
        fun u2(o: Int) = (dex[o].toInt() and 0xff) or ((dex[o + 1].toInt() and 0xff) shl 8)
        fun u4(o: Int): Int = (dex[o].toInt() and 0xff) or ((dex[o + 1].toInt() and 0xff) shl 8) or
            ((dex[o + 2].toInt() and 0xff) shl 16) or ((dex[o + 3].toInt() and 0xff) shl 24)

        val stringIdsOff = u4(0x3C)
        val stringIdsSize = u4(0x38)
        val typeIdsOff = u4(0x44)
        val typeIdsSize = u4(0x40)
        val protoIdsOff = u4(0x4C)
        val methodIdsOff = u4(0x5C)
        val methodIdsSize = u4(0x58)
        val classDefsSize = u4(0x60)
        val classDefsOff = u4(0x64)

        val strings = HashMap<Int, String>()
        fun string(index: Int): String {
            require(index in 0 until stringIdsSize) { "bad string index $index" }
            return strings.getOrPut(index) {
                var p = u4(stringIdsOff + index * 4)
                while (dex[p++].toInt() and 0x80 != 0) Unit // skip the uleb128 utf16 length
                var end = p
                while (dex[end].toInt() != 0) end++
                String(dex, p, end - p, Charsets.UTF_8)
            }
        }
        val types = HashMap<Int, String>()
        fun type(index: Int): String {
            require(index in 0 until typeIdsSize) { "bad type index $index" }
            return types.getOrPut(index) { javaName(string(u4(typeIdsOff + index * 4))) }
        }

        for (i in 0 until classDefsSize) {
            val def = classDefsOff + i * 32
            val className = type(u4(def))
            val classDataOff = u4(def + 24)
            val methods = classes.getOrPut(className) { ArrayList() }
            if (classDataOff == 0) continue
            var p = classDataOff
            fun uleb(): Int {
                var result = 0
                var shift = 0
                while (true) {
                    val b = dex[p++].toInt() and 0xff
                    result = result or ((b and 0x7f) shl shift)
                    if (b and 0x80 == 0) break
                    shift += 7
                }
                return result
            }
            val staticFields = uleb()
            val instanceFields = uleb()
            val directMethods = uleb()
            val virtualMethods = uleb()
            repeat(staticFields + instanceFields) { uleb(); uleb() } // field index diff, flags
            // Direct and virtual methods are two lists; the method index diff restarts at 0 for each.
            for (count in intArrayOf(directMethods, virtualMethods)) {
                var methodIndex = 0
                repeat(count) {
                    methodIndex += uleb()
                    uleb() // access flags
                    uleb() // code offset
                    val mid = methodIdsOff + methodIndex * 8
                    require(methodIndex in 0 until methodIdsSize) { "bad method index in $className" }
                    val proto = protoIdsOff + u2(mid + 2) * 12
                    val paramsOff = u4(proto + 8)
                    val params = ArrayList<String>()
                    if (paramsOff != 0) {
                        val size = u4(paramsOff)
                        require(size in 0..1024) { "bad type_list in $className" }
                        // A type_list is a uint size followed by ushort type indices.
                        for (k in 0 until size) params += type(u2(paramsOff + 4 + k * 2))
                    }
                    methods += MethodView(string(u4(mid + 4)), type(u4(proto + 4)), params)
                }
            }
        }
    }

    /** Converts a DEX descriptor such as `Ljava/lang/String;` or `[I` to a [Class.getName]-style name. */
    private fun javaName(descriptor: String): String {
        val primitives = mapOf(
            "Z" to "boolean", "B" to "byte", "C" to "char", "S" to "short", "I" to "int",
            "J" to "long", "F" to "float", "D" to "double", "V" to "void",
        )
        val dims = descriptor.count { it == '[' }
        val base = descriptor.substring(dims)
        val name = if (base.startsWith("L")) base.substring(1, base.length - 1).replace('/', '.') else primitives[base] ?: base
        return "[".repeat(dims) + name
    }

    private companion object {
        val DEX_ENTRY = Regex("classes\\d*\\.dex")
    }
}
