package org.projectnox.desktop.bridge

import com.google.gson.GsonBuilder
import com.googlecode.d2j.DexConstants
import com.googlecode.d2j.Method
import com.googlecode.d2j.Proto
import com.googlecode.d2j.dex.Dex2jar
import com.googlecode.d2j.dex.DexExceptionHandler
import com.googlecode.d2j.node.DexClassNode
import com.googlecode.d2j.node.DexCodeNode
import com.googlecode.d2j.node.DexFileNode
import com.googlecode.d2j.node.DexMethodNode
import com.googlecode.d2j.node.insn.DexLabelStmtNode
import com.googlecode.d2j.node.insn.DexStmtNode
import com.googlecode.d2j.node.insn.FieldStmtNode
import com.googlecode.d2j.node.insn.JumpStmtNode
import com.googlecode.d2j.node.insn.MethodStmtNode
import com.googlecode.d2j.node.insn.Stmt1RNode
import com.googlecode.d2j.node.insn.Stmt2R1NNode
import com.googlecode.d2j.node.insn.Stmt2RNode
import com.googlecode.d2j.node.insn.Stmt3RNode
import com.googlecode.d2j.node.insn.TypeStmtNode
import com.googlecode.d2j.node.insn.ConstStmtNode
import com.googlecode.d2j.node.insn.FilledNewArrayStmtNode
import com.googlecode.d2j.node.insn.PackedSwitchStmtNode
import com.googlecode.d2j.node.insn.SparseSwitchStmtNode
import com.googlecode.d2j.reader.BaseDexFileReader
import com.googlecode.d2j.reader.MultiDexFileReader
import com.googlecode.d2j.reader.Op
import com.googlecode.d2j.visitors.DexFileVisitor
import org.objectweb.asm.ClassReader
import org.objectweb.asm.ClassWriter
import org.objectweb.asm.MethodVisitor
import org.objectweb.asm.Opcodes
import org.objectweb.asm.Type
import org.objectweb.asm.tree.AbstractInsnNode
import org.objectweb.asm.tree.ClassNode
import org.objectweb.asm.tree.FieldInsnNode
import org.objectweb.asm.tree.InsnNode
import org.objectweb.asm.tree.InsnList
import org.objectweb.asm.tree.MethodInsnNode
import org.objectweb.asm.tree.MethodNode
import org.objectweb.asm.tree.TypeInsnNode
import org.objectweb.asm.tree.VarInsnNode
import org.objectweb.asm.tree.analysis.Analyzer
import org.objectweb.asm.tree.analysis.BasicValue
import org.objectweb.asm.tree.analysis.SimpleVerifier
import org.objectweb.asm.tree.analysis.SourceInterpreter
import java.io.File
import java.io.FileOutputStream
import java.nio.file.Files
import java.security.MessageDigest
import java.util.zip.ZipEntry
import java.util.zip.ZipFile
import java.util.zip.ZipOutputStream

data class ConvertedExtensionMeta(
    val packageName: String,
    val versionCode: Long,
    val versionName: String,
    val appLabel: String,
    val extensionClass: String,
    val nsfw: Int,
    val contentWarning: Int,
    val extensionLib: String,
    val apkSha256: String,
    val jarSha256: String,
    val dexCount: Int,
    val hasNativeLibs: Boolean,
    val nativeLibs: List<String>,
    val iconPath: String? = null,
    val converterVersion: Int = 3,
    val bridgeSha256: String = "",
    val signingCertSha256: String = "",
    val isDebuggable: Boolean = false,
)

object ApkConverter {
    private const val MAX_APK_BYTES = 100L * 1024L * 1024L
    private const val MAX_ENTRY_BYTES = 64L * 1024L * 1024L
    private const val MAX_ENTRIES = 10_000
    internal const val CURRENT_CONVERTER_VERSION = 3
    private val gson = GsonBuilder().setPrettyPrinting().create()

    fun convert(apkFile: File, outJar: File, outMeta: File): ConvertedExtensionMeta {
        require(apkFile.isFile) { "APK not found: ${apkFile.name}" }
        require(apkFile.length() in 1..MAX_APK_BYTES) { "APK size out of bounds: ${apkFile.length()}" }

        val apkSha = sha256(apkFile)
        val selfBridgeSha = runCatching {
            val loc = ApkConverter::class.java.protectionDomain?.codeSource?.location
            if (loc != null) {
                val f = File(loc.toURI())
                if (f.isFile) sha256(f) else ""
            } else ""
        }.getOrDefault("")
        // Always place scratch dir inside ACL-granted output directory (NEVER system TEMP in AppContainer).
        val baseOutDir = outJar.parentFile ?: File(".")
        baseOutDir.mkdirs()
        // Sweep orphaned converter temp dirs left by killed/crashed runs older than 10 minutes.
        runCatching {
            val cutoff = System.currentTimeMillis() - 10L * 60L * 1000L
            baseOutDir.listFiles { f -> f.isDirectory && f.name.startsWith("_nox_d2j_") && f.lastModified() < cutoff }
                ?.forEach { it.deleteRecursively() }
        }
        // Conversion cache hit: skip expensive dex2jar + ASM passes when exact APK + converter + bridge match.
        if (outJar.isFile && outJar.length() > 0 && outMeta.isFile) {
            val cached = runCatching {
                gson.fromJson(outMeta.readText(Charsets.UTF_8), ConvertedExtensionMeta::class.java)
            }.getOrNull()
            if (cached != null &&
                cached.apkSha256 == apkSha &&
                cached.converterVersion >= CURRENT_CONVERTER_VERSION &&
                selfBridgeSha.isNotEmpty() &&
                cached.bridgeSha256 == selfBridgeSha &&
                cached.jarSha256 == sha256(outJar)
            ) {
                return cached
            }
        }
        val tmpDir = File(baseOutDir, "_nox_d2j_${System.nanoTime()}").apply { mkdirs() }
        try {
            var manifestMeta = AxmlMetadata()
            val dexFiles = mutableListOf<Pair<String, ByteArray>>()
            val assetEntries = mutableListOf<Pair<String, ByteArray>>()
            val iconCandidates = mutableListOf<Pair<String, ByteArray>>()
            val nativeLibs = mutableListOf<String>()

            ZipFile(apkFile).use { zip ->
                var count = 0
                val entries = zip.entries()
                while (entries.hasMoreElements()) {
                    val entry = entries.nextElement()
                    count++
                    require(count <= MAX_ENTRIES) { "APK exceeds max entry count" }
                    val name = entry.name
                    // ZIP Slip guard (blocks Unix absolute, parent traversal, Windows backslashes and drive prefixes)
                    require(
                        !name.contains('\u0000') &&
                            !name.startsWith("/") &&
                            !name.contains("..") &&
                            !name.contains("\\") &&
                            !Regex("^[A-Za-z]:").containsMatchIn(name),
                    ) {
                        "Unsafe ZIP entry path: $name"
                    }
                    if (entry.isDirectory) continue

                    if (name.startsWith("lib/") && name.endsWith(".so")) {
                        nativeLibs.add(name)
                        continue
                    }

                    if (name == "AndroidManifest.xml") {
                        val bytes = readBounded(zip, entry)
                        manifestMeta = AxmlParser.parse(bytes)
                    } else if (name == "manifest.json" && manifestMeta.packageName.isBlank()) {
                        val rawJson = readBounded(zip, entry).toString(Charsets.UTF_8)
                        runCatching {
                            val obj = com.google.gson.JsonParser.parseString(rawJson).asJsonObject
                            val pluginCls = obj.get("pluginClassName")?.asString.orEmpty()
                            val pkg = obj.get("packageName")?.asString?.takeIf { it.isNotBlank() }
                                ?: pluginCls.substringBeforeLast('.', "").ifBlank { apkFile.nameWithoutExtension }
                            val ver = obj.get("version")?.asLong ?: 1L
                            val appName = obj.get("name")?.asString?.takeIf { it.isNotBlank() } ?: pkg
                            if (pluginCls.isNotBlank()) {
                                manifestMeta = AxmlMetadata(
                                    packageName = pkg,
                                    versionCode = ver,
                                    versionName = ver.toString(),
                                    appLabel = appName,
                                    extensionClass = pluginCls,
                                    extensionLib = "cloudstream-cs3",
                                )
                            }
                        }
                    } else if (name.matches(Regex("^classes\\d*\\.dex$"))) {
                        dexFiles.add(name to readBounded(zip, entry))
                    } else if (name.startsWith("assets/")) {
                        assetEntries.add(name to readBounded(zip, entry))
                    } else if (
                        name.startsWith("res/") &&
                        (name.endsWith(".png", ignoreCase = true) || name.endsWith(".webp", ignoreCase = true)) &&
                        !name.endsWith(".9.png", ignoreCase = true) &&
                        entry.size in 128..(2L * 1024L * 1024L)
                    ) {
                        iconCandidates.add(name to readBounded(zip, entry))
                    }
                }
            }

            require(dexFiles.isNotEmpty()) { "APK contains no classes*.dex" }
            require(manifestMeta.packageName.isNotBlank()) { "APK manifest missing package name" }
            require(manifestMeta.extensionClass.isNotBlank()) { "APK manifest missing tachiyomi.extension.class / tachiyomi.animeextension.class" }

            // Extract best raster launcher icon if present in APK (per-JAR unique name avoids concurrent races)
            val iconStem = outJar.nameWithoutExtension.ifBlank { "ext" }
            val extractedIconPath = extractBestIcon(iconCandidates, outJar.parentFile, iconStem)

            // Parse ALL DEX files first into DexFileNode so multidex R8-inlined constructors
            // can be normalized deterministically BEFORE dex2jar's NewTransformer runs.
            dexFiles.sortBy { it.first }
            val dexNodes = mutableListOf<Pair<String, DexFileNode>>()
            for ((dexName, dexBytes) in dexFiles) {
                val reader = MultiDexFileReader.open(dexBytes)
                val node = DexFileNode()
                reader.accept(node, 0)
                dexNodes.add(dexName to node)
            }
            val normalizedCount = normalizeR8InlinedConstructors(dexNodes.map { it.second })
            System.err.println("[CONVERT] Pre-translation DEX normalization fixed $normalizedCount R8-inlined constructor call(s)")

            // Convert each normalized DEX to plain .class files in a normal directory (NO jdk.zipfs ZipFileSystem!)
            // Fixes ReadOnlyFileSystemException inside Windows AppContainer.
            // Release raw DEX byte arrays immediately after parsing to keep peak heap minimal.
            dexFiles.clear()
            val partDirs = mutableListOf<File>()
            for (idx in dexNodes.indices) {
                val (dexName, dexNode) = dexNodes[idx]
                // Drop reference in list as soon as we process it so GC can reclaim large ASTs incrementally
                dexNodes[idx] = "" to DexFileNode()
                val partDir = File(tmpDir, "part_$idx").apply { mkdirs() }
                val wrappedReader = DexFileNodeReader(dexNode)
                val handler = object : DexExceptionHandler {
                    override fun handleFileException(e: Exception) {
                        System.err.println("[D2J-FILE-ERR] ${e.message}")
                    }
                    override fun handleMethodTranslateException(
                        method: com.googlecode.d2j.Method,
                        methodNode: DexMethodNode,
                        mv: MethodVisitor,
                        e: Exception,
                    ) {
                        System.err.println("[D2J-METHOD-ERR] $method: ${e.message}")
                    }
                }
                Dex2jar.from(wrappedReader)
                    .withExceptionHandler(handler)
                    .reUseReg(false)
                    .topoLogicalSort()
                    .skipDebug(true)
                    .optimizeSynchronized(false)
                    .printIR(false)
                    .noCode(false)
                    .skipExceptions(false)
                    .dontSanitizeNames(true)
                    .computeFrames(true)
                    .doTranslate(partDir.toPath())
                partDirs.add(partDir)
                System.err.println("[CONVERT] Converted $dexName -> directory ${partDir.name}")
            }
            dexNodes.clear()

            outJar.parentFile?.mkdirs()
            var workClasses: Map<String, ByteArray> = LinkedHashMap()
            val otherEntries = LinkedHashMap<String, ByteArray>()
            val seen = HashSet<String>()
            for (partDir in partDirs) {
                partDir.walkTopDown().filter { it.isFile }.forEach { f ->
                    val relName = f.relativeTo(partDir).invariantSeparatorsPath
                    if (!seen.add(relName)) return@forEach
                    val bytes = f.readBytes()
                    if (relName.endsWith(".class")) {
                        (workClasses as MutableMap<String, ByteArray>)[relName] = bytes
                    } else {
                        otherEntries[relName] = bytes
                    }
                }
            }
            // Sequential reference replacement so GC can reclaim each intermediate map immediately
            workClasses = repairSkippedSuperConstructors(workClasses)
            workClasses = repairInterfaceMethodRefs(workClasses)
            workClasses = repairInterfaceMethodModifiers(workClasses)
            val framedPass1 = recomputeFramesWithDexHierarchy(workClasses)
            val checkcasted = insertMissingCheckcastsForStrictVerification(framedPass1)
            workClasses = recomputeFramesWithDexHierarchy(checkcasted, fallbackBytesByEntry = framedPass1)
            val finalClasses = workClasses
            val stagedJar = File(tmpDir, "${outJar.name}.staged")
            ZipOutputStream(FileOutputStream(stagedJar)).use { zos ->
                for ((name, bytes) in finalClasses) {
                    zos.putNextEntry(ZipEntry(name))
                    zos.write(bytes)
                    zos.closeEntry()
                }
                for ((name, bytes) in otherEntries) {
                    zos.putNextEntry(ZipEntry(name))
                    zos.write(bytes)
                    zos.closeEntry()
                }
                for ((assetName, assetBytes) in assetEntries) {
                    if (seen.add(assetName)) {
                        zos.putNextEntry(ZipEntry(assetName))
                        zos.write(assetBytes)
                        zos.closeEntry()
                    }
                }
            }
            moveAtomicReplace(stagedJar, outJar)

            val jarSha = sha256(outJar)
            val signingCertSha = extractSigningCertSha256(apkFile)
            val meta = ConvertedExtensionMeta(
                packageName = manifestMeta.packageName,
                versionCode = manifestMeta.versionCode,
                versionName = manifestMeta.versionName,
                appLabel = manifestMeta.appLabel,
                extensionClass = manifestMeta.extensionClass,
                nsfw = manifestMeta.nsfw,
                contentWarning = manifestMeta.contentWarning,
                extensionLib = manifestMeta.extensionLib,
                apkSha256 = apkSha,
                jarSha256 = jarSha,
                dexCount = partDirs.size,
                hasNativeLibs = nativeLibs.isNotEmpty(),
                nativeLibs = nativeLibs.sorted(),
                iconPath = extractedIconPath,
                converterVersion = CURRENT_CONVERTER_VERSION,
                bridgeSha256 = selfBridgeSha,
                signingCertSha256 = signingCertSha,
                isDebuggable = manifestMeta.isDebuggable,
            )
            outMeta.parentFile?.mkdirs()
            val stagedMeta = File(tmpDir, "${outMeta.name}.staged")
            stagedMeta.writeText(gson.toJson(meta), Charsets.UTF_8)
            moveAtomicReplace(stagedMeta, outMeta)
            return meta
        } finally {
            tmpDir.deleteRecursively()
        }
    }

    private fun moveAtomicReplace(src: File, dst: File) {
        dst.parentFile?.mkdirs()
        try {
            java.nio.file.Files.move(
                src.toPath(),
                dst.toPath(),
                java.nio.file.StandardCopyOption.REPLACE_EXISTING,
                java.nio.file.StandardCopyOption.ATOMIC_MOVE,
            )
        } catch (_: java.nio.file.AtomicMoveNotSupportedException) {
            java.nio.file.Files.move(
                src.toPath(),
                dst.toPath(),
                java.nio.file.StandardCopyOption.REPLACE_EXISTING,
            )
        }
    }

    /**
     * Extracts the SHA-256 hex digest of the APK's signing certificate (v1 META-INF certs
     * or APK Signing Block v2/v3 first signer certificate), matching Android ExtensionLoader.getSignatures.
     */
    internal fun extractSigningCertSha256(apkFile: File): String {
        // 1. Try v1 JAR signature certificate block (META-INF RSA, DSA, EC)
        runCatching {
            val cf = java.security.cert.CertificateFactory.getInstance("X.509")
            ZipFile(apkFile).use { zip ->
                val entries = zip.entries()
                while (entries.hasMoreElements()) {
                    val e = entries.nextElement()
                    val upper = e.name.uppercase()
                    if (upper.startsWith("META-INF/") && (upper.endsWith(".RSA") || upper.endsWith(".DSA") || upper.endsWith(".EC"))) {
                        val certs = zip.getInputStream(e).use { cf.generateCertificates(it) }
                        val first = certs.firstOrNull()
                        if (first != null) {
                            return sha256Bytes(first.encoded)
                        }
                    }
                }
            }
        }
        // 2. Fallback: scan APK Signing Block (v2 ID 0x7109871a / v3 ID 0xf05368c0) before EOCD Central Directory
        return runCatching {
            java.io.RandomAccessFile(apkFile, "r").use { raf ->
                val len = raf.length()
                if (len < 64) return@use ""
                val searchLen = minOf(len, 65557L).toInt()
                raf.seek(len - searchLen)
                val tail = ByteArray(searchLen)
                raf.readFully(tail)
                var eocdOff = -1
                for (i in searchLen - 22 downTo 0) {
                    if (tail[i] == 0x50.toByte() && tail[i + 1] == 0x4B.toByte() && tail[i + 2] == 0x05.toByte() && tail[i + 3] == 0x06.toByte()) {
                        eocdOff = i
                        break
                    }
                }
                if (eocdOff < 0) return@use ""
                val cdOffset = java.nio.ByteBuffer.wrap(tail, eocdOff + 16, 4).order(java.nio.ByteOrder.LITTLE_ENDIAN).int.toLong() and 0xFFFFFFFFL
                if (cdOffset < 32L) return@use ""
                raf.seek(cdOffset - 24L)
                val footer = ByteArray(24)
                raf.readFully(footer)
                val magic = String(footer, 8, 16, Charsets.US_ASCII)
                if (magic != "APK Sig Block 42") return@use ""
                val blockSize = java.nio.ByteBuffer.wrap(footer, 0, 8).order(java.nio.ByteOrder.LITTLE_ENDIAN).long
                val blockStart = cdOffset - blockSize - 8L
                if (blockStart < 0L || blockSize > 8L * 1024L * 1024L) return@use ""
                raf.seek(blockStart + 8L)
                val body = ByteArray((blockSize - 24L).toInt())
                raf.readFully(body)
                val bb = java.nio.ByteBuffer.wrap(body).order(java.nio.ByteOrder.LITTLE_ENDIAN)
                val cf = java.security.cert.CertificateFactory.getInstance("X.509")
                while (bb.remaining() >= 12) {
                    val pairLen = bb.long
                    if (pairLen < 4 || pairLen > bb.remaining()) break
                    val id = bb.int
                    val valLen = (pairLen - 4).toInt()
                    val valBytes = ByteArray(valLen)
                    bb.get(valBytes)
                    if (id == 0x7109871a || id == 0xf05368c0.toInt()) {
                        val sb = java.nio.ByteBuffer.wrap(valBytes).order(java.nio.ByteOrder.LITTLE_ENDIAN)
                        if (sb.remaining() < 16) continue
                        val signersLen = sb.int
                        if (signersLen <= 0 || sb.remaining() < 4) continue
                        sb.int // first signer len
                        val signedDataLen = sb.int
                        if (signedDataLen <= 0 || signedDataLen > sb.remaining()) continue
                        val sd = ByteArray(signedDataLen)
                        sb.get(sd)
                        val db = java.nio.ByteBuffer.wrap(sd).order(java.nio.ByteOrder.LITTLE_ENDIAN)
                        val digestsLen = db.int
                        if (digestsLen < 0 || digestsLen > db.remaining()) continue
                        db.position(db.position() + digestsLen)
                        if (db.remaining() < 8) continue
                        db.int // certs seq len
                        val certLen = db.int
                        if (certLen <= 0 || certLen > db.remaining()) continue
                        val certBytes = ByteArray(certLen)
                        db.get(certBytes)
                        val cert = cf.generateCertificate(java.io.ByteArrayInputStream(certBytes))
                        return@use sha256Bytes(cert.encoded)
                    }
                }
                ""
            }
        }.getOrDefault("")
    }

    private fun sha256Bytes(bytes: ByteArray): String {
        val md = MessageDigest.getInstance("SHA-256")
        return md.digest(bytes).joinToString("") { "%02x".format(it) }
    }

    private class DexFileNodeReader(private val node: DexFileNode) : BaseDexFileReader {
        override fun getDexVersion(): Int = node.dexVersion
        override fun accept(dv: DexFileVisitor) { node.accept(dv) }
        override fun accept(dv: DexFileVisitor, config: Int) { node.accept(dv) }
        override fun accept(dv: DexFileVisitor, dexIdx: Int, config: Int) { node.accept(dv) }
        override fun getClassNames(): List<String> = node.clzs.map { it.className }
    }

    /**
     * Root-cause fix for R8 constructor inlining + dex-ir 2.4.39 `NewTransformer` bug.
     *
     * In R8 full mode, stateless subclasses (e.g., Comparator `b`, Function0 `c0`/`w`, Enum,
     * ContinuationImpl, or concrete subclasses of abstract/concrete supers) have their trivial
     * `<init>` stripped and call sites emit:
     *   `new-instance v0, LT;`
     *   `invoke-direct {v0}, LSuper;-><init>(...)`
     *
     * `dex-ir:2.4.39` `NewTransformer` discards `v0`'s concrete type `LT;` and emits
     * `NEW LSuper; ... INVOKESPECIAL LSuper.<init>`, erasing `LT;` before ASM ever sees it.
     *
     * This pre-translation pass tracks uninitialized allocation IDs/types per Dalvik register
     * (respecting branch label merges across `DexCodeNode.stmts`), rewrites each mismatched
     * `INVOKE_DIRECT <init>` to target the exact concrete `LT;`, and synthesizes the missing
     * forwarding `<init>` constructors directly on `DexClassNode`.
     */
    private fun normalizeR8InlinedConstructors(dexNodes: List<DexFileNode>): Int {
        val classesByDesc = HashMap<String, DexClassNode>()
        for (dn in dexNodes) {
            for (clz in dn.clzs.orEmpty()) {
                classesByDesc[clz.className] = clz
            }
        }

        fun isSubclassOf(sub: String, possibleSuper: String): Boolean {
            if (sub == possibleSuper) return true
            if (possibleSuper == "Ljava/lang/Object;") return true
            var cur = classesByDesc[sub]?.superClass
            val seen = HashSet<String>()
            while (cur != null && seen.add(cur)) {
                if (cur == possibleSuper) return true
                cur = classesByDesc[cur]?.superClass
            }
            return false
        }

        fun isInstantiable(desc: String): Boolean {
            val clz = classesByDesc[desc] ?: return false
            val bad = DexConstants.ACC_INTERFACE or DexConstants.ACC_ABSTRACT
            return (clz.access and bad) == 0 && desc != "Ljava/lang/Object;"
        }

        data class AllocRef(val id: Int, val typeDesc: String)
        data class CtorKey(val owner: String, val proto: Proto)

        val neededForwardCtors = LinkedHashMap<CtorKey, String>()
        var rewrittenCalls = 0
        var nextAllocId = 1

        fun clearReg(state: MutableMap<Int, AllocRef>, reg: Int) {
            if (reg >= 0) state.remove(reg)
        }

        fun mergeInto(
            target: MutableMap<com.googlecode.d2j.DexLabel, Map<Int, AllocRef>>,
            label: com.googlecode.d2j.DexLabel,
            incoming: Map<Int, AllocRef>,
        ) {
            val prev = target[label]
            if (prev == null) {
                target[label] = HashMap(incoming)
            } else {
                val merged = HashMap<Int, AllocRef>()
                for ((k, v) in prev) {
                    if (incoming[k] == v) merged[k] = v
                }
                target[label] = merged
            }
        }

        for (dn in dexNodes) {
            for (clz in dn.clzs.orEmpty()) {
                for (method in clz.methods.orEmpty()) {
                    val code = method.codeNode ?: continue
                    val stmts = code.stmts ?: continue
                    if (stmts.isEmpty()) continue

                    val isInstanceInit = method.method.name == "<init>" &&
                        (method.access and DexConstants.ACC_STATIC) == 0
                    val thisReg = if (isInstanceInit) {
                        code.totalRegister - countMethodParamWords(method)
                    } else {
                        -1
                    }
                    val tryHandlerLabels = HashSet<com.googlecode.d2j.DexLabel>().apply {
                        code.tryStmts?.forEach { ts -> ts.handler?.forEach { h -> add(h) } }
                    }

                    // Run bounded fixpoint pass (<= 4 iterations) to handle backward jumps and try/catch handlers cleanly
                    for (pass in 0 until 4) {
                        var changedThisPass = false
                        var state = HashMap<Int, AllocRef>()
                        val labelStates = HashMap<com.googlecode.d2j.DexLabel, Map<Int, AllocRef>>()
                        var afterUncondJump = false

                        for (i in stmts.indices) {
                            val stmt: DexStmtNode = stmts[i]
                            if (stmt is DexLabelStmtNode) {
                                val lblState = labelStates[stmt.label]
                                state = if (afterUncondJump) {
                                    if (lblState != null) HashMap(lblState) else HashMap()
                                } else if (lblState != null) {
                                    val merged = HashMap<Int, AllocRef>()
                                    for ((k, v) in state) {
                                        if (lblState[k] == v) merged[k] = v
                                    }
                                    merged
                                } else if (stmt.label in tryHandlerLabels) {
                                    HashMap()
                                } else {
                                    state
                                }
                                afterUncondJump = false
                                continue
                            }
                            if (afterUncondJump) continue

                            when (stmt) {
                                is TypeStmtNode -> {
                                    when (stmt.op) {
                                        Op.NEW_INSTANCE -> {
                                            state[stmt.a] = AllocRef(nextAllocId++, stmt.type)
                                        }
                                        Op.NEW_ARRAY, Op.INSTANCE_OF, Op.CHECK_CAST -> {
                                            clearReg(state, stmt.a)
                                        }
                                        else -> clearReg(state, stmt.a)
                                    }
                                }
                                is Stmt2RNode -> {
                                    when (stmt.op) {
                                        Op.MOVE_OBJECT, Op.MOVE_OBJECT_FROM16, Op.MOVE_OBJECT_16 -> {
                                            val srcRef = state[stmt.b]
                                            if (srcRef != null) state[stmt.a] = srcRef else state.remove(stmt.a)
                                        }
                                        else -> clearReg(state, stmt.a)
                                    }
                                }
                                is ConstStmtNode -> clearReg(state, stmt.a)
                                is Stmt1RNode -> {
                                    when (stmt.op) {
                                        Op.MOVE_RESULT_OBJECT, Op.MOVE_RESULT, Op.MOVE_RESULT_WIDE, Op.MOVE_EXCEPTION -> clearReg(state, stmt.a)
                                        Op.THROW, Op.RETURN, Op.RETURN_OBJECT, Op.RETURN_WIDE -> afterUncondJump = true
                                        else -> {}
                                    }
                                }
                                is Stmt2R1NNode -> clearReg(state, stmt.distReg)
                                is Stmt3RNode -> {
                                    val name = stmt.op?.name ?: ""
                                    if (name.startsWith("AGET") || name.startsWith("ADD_") || name.startsWith("SUB_") ||
                                        name.startsWith("MUL_") || name.startsWith("DIV_") || name.startsWith("REM_") ||
                                        name.startsWith("AND_") || name.startsWith("OR_") || name.startsWith("XOR_") ||
                                        name.startsWith("SHL_") || name.startsWith("SHR_") || name.startsWith("USHR_") ||
                                        name.startsWith("CMP")
                                    ) {
                                        clearReg(state, stmt.a)
                                    }
                                }
                                is FieldStmtNode -> {
                                    val name = stmt.op?.name ?: ""
                                    if (name.startsWith("IGET") || name.startsWith("SGET")) {
                                        clearReg(state, stmt.a)
                                    }
                                }
                                is FilledNewArrayStmtNode -> {}
                                is JumpStmtNode -> {
                                    mergeInto(labelStates, stmt.label, state)
                                    if (stmt.op == Op.GOTO || stmt.op == Op.GOTO_16 || stmt.op == Op.GOTO_32) {
                                        afterUncondJump = true
                                    }
                                }
                                is PackedSwitchStmtNode -> {
                                    stmt.labels?.forEach { mergeInto(labelStates, it, state) }
                                }
                                is SparseSwitchStmtNode -> {
                                    stmt.labels?.forEach { mergeInto(labelStates, it, state) }
                                }
                                is MethodStmtNode -> {
                                    val op = stmt.op
                                    val m = stmt.method
                                    if ((op == Op.INVOKE_DIRECT || op == Op.INVOKE_DIRECT_RANGE) &&
                                        m.name == "<init>" &&
                                        stmt.args.isNotEmpty()
                                    ) {
                                        val receiverReg = stmt.args[0]
                                        val ref = state[receiverReg]
                                        if (ref != null) {
                                            val allocType = ref.typeDesc
                                            if (allocType != m.owner &&
                                                isInstantiable(allocType) &&
                                                isSubclassOf(allocType, m.owner)
                                            ) {
                                                val newMethod = Method(allocType, "<init>", m.proto)
                                                stmts[i] = MethodStmtNode(op, stmt.args, newMethod)
                                                val directSuper = classesByDesc[allocType]?.superClass ?: m.owner
                                                neededForwardCtors.putIfAbsent(CtorKey(allocType, m.proto), directSuper)
                                                rewrittenCalls++
                                                changedThisPass = true
                                            }
                                            state.entries.removeIf { it.value.id == ref.id }
                                        } else if (isInstanceInit &&
                                            receiverReg == thisReg &&
                                            clz.superClass != null &&
                                            m.owner != clz.className &&
                                            m.owner != clz.superClass &&
                                            isSubclassOf(clz.superClass, m.owner)
                                        ) {
                                            val directSuper = clz.superClass
                                            val newMethod = Method(directSuper, "<init>", m.proto)
                                            stmts[i] = MethodStmtNode(op, stmt.args, newMethod)
                                            val superOfDirect = classesByDesc[directSuper]?.superClass ?: m.owner
                                            neededForwardCtors.putIfAbsent(CtorKey(directSuper, m.proto), superOfDirect)
                                            rewrittenCalls++
                                            changedThisPass = true
                                        }
                                    }
                                }
                                else -> {
                                    if (stmt.op == Op.RETURN_VOID) {
                                        afterUncondJump = true
                                    }
                                }
                            }
                        }
                        if (!changedThisPass) break
                    }
                }
            }
        }

        // Synthesize missing forwarding <init> constructors recursively directly in DexClassNode
        // ALWAYS chaining strictly to targetClass.superClass (never skipping an intermediate super).
        val queue = ArrayDeque(neededForwardCtors.entries.map { it.key to it.value })
        val visited = HashSet<CtorKey>()
        var synthesized = 0
        while (queue.isNotEmpty()) {
            val (key, superOwner) = queue.removeFirst()
            if (!visited.add(key)) continue
            val targetClass = classesByDesc[key.owner] ?: continue
            val targetMethods = targetClass.methods ?: ArrayList<DexMethodNode>().also { targetClass.methods = it }
            val alreadyExists = targetMethods.any {
                it.method.name == "<init>" && it.method.proto == key.proto
            }
            if (alreadyExists) continue

            val actualSuper = (targetClass.superClass?.takeIf { it.isNotBlank() && it != targetClass.className })
                ?: superOwner.ifBlank { "Ljava/lang/Object;" }
            val paramTypes = key.proto.parameterTypes ?: emptyArray()
            var slot = 1 // slot 0 is `this`
            for (pt in paramTypes) {
                slot += if (pt == "J" || pt == "D") 2 else 1
            }
            val invokeRegs = IntArray(slot) { it }
            val invokeOp = if (slot <= 5) Op.INVOKE_DIRECT else Op.INVOKE_DIRECT_RANGE
            val ctorMethod = Method(key.owner, "<init>", key.proto)
            val isEnum = targetClass.superClass == "Ljava/lang/Enum;"
            val vis = if (isEnum) DexConstants.ACC_PRIVATE else DexConstants.ACC_PUBLIC
            val ctorNode = DexMethodNode(vis or DexConstants.ACC_CONSTRUCTOR, ctorMethod)
            val codeNode = DexCodeNode()
            codeNode.totalRegister = slot
            codeNode.visitMethodStmt(invokeOp, invokeRegs, Method(actualSuper, "<init>", key.proto))
            codeNode.visitStmt0R(Op.RETURN_VOID)
            ctorNode.codeNode = codeNode
            targetMethods.add(0, ctorNode)
            synthesized++

            // If actualSuper is also defined in this DEX without that <init>, queue it too
            if (actualSuper in classesByDesc) {
                val superNode = classesByDesc[actualSuper]!!
                val superHasCtor = superNode.methods.orEmpty().any {
                    it.method.name == "<init>" && it.method.proto == key.proto
                }
                if (!superHasCtor) {
                    queue.add(CtorKey(actualSuper, key.proto) to (superNode.superClass ?: "Ljava/lang/Object;"))
                }
            }
        }
        if (synthesized > 0) {
            System.err.println("[CONVERT] Synthesized $synthesized missing DEX forwarding <init> constructor(s)")
        }
        return rewrittenCalls
    }

    private fun countMethodParamWords(method: DexMethodNode): Int {
        var words = if ((method.access and DexConstants.ACC_STATIC) != 0) 0 else 1
        for (pt in method.method.proto.parameterTypes.orEmpty()) {
            words += if (pt == "J" || pt == "D") 2 else 1
        }
        return words
    }

    private fun extractBestIcon(
        candidates: List<Pair<String, ByteArray>>,
        outDir: File?,
        iconStem: String = "ext",
    ): String? {
        if (candidates.isEmpty() || outDir == null) return null
        fun score(pair: Pair<String, ByteArray>): Long {
            val (name, bytes) = pair
            val l = name.lowercase()
            // Ignore obvious non-launcher assets
            if (l.contains("notification") || l.contains("abc_") || l.contains("design_") || l.contains("mtrl_") || l.contains("common_google")) {
                return -10_000_000L
            }
            var s = bytes.size.toLong().coerceAtMost(200_000L)
            if (l.contains("mipmap")) s += 8_000_000L
            if (l.contains("ic_launcher")) s += 10_000_000L
            if (l.contains("ic_launcher_round")) s += 200_000L
            if (l.endsWith(".png")) s += 100_000L
            if (l.contains("xxxhdpi")) s += 500_000L
            else if (l.contains("xxhdpi")) s += 400_000L
            else if (l.contains("xhdpi")) s += 300_000L
            else if (l.contains("hdpi")) s += 200_000L
            // Only mildly prefer composite ic_launcher over foreground; still pick foreground if adaptive-only!
            if (l.contains("foreground")) s -= 500_000L
            if (l.contains("background") || l.contains("monochrome")) s -= 9_000_000L
            // Fallback bonus for R8-obfuscated res/Xx.png square-sized icons (typically 1KB..120KB)
            if (l.matches(Regex("^res/[a-z0-9_]{1,4}\\.(png|webp)$")) && bytes.size in 800..120_000) {
                s += 1_500_000L
            }
            return s
        }
        val best = candidates.filter { score(it) > -5_000_000L }.maxByOrNull { score(it) } ?: return null
        val ext = if (best.first.lowercase().endsWith(".webp")) "webp" else "png"
        outDir.mkdirs()
        val safeStem = iconStem.replace(Regex("[^a-zA-Z0-9._-]"), "_")
        val outFile = File(outDir, "$safeStem.icon.$ext")
        val tmpIcon = File(outDir, "$safeStem.icon.${System.nanoTime()}.tmp")
        tmpIcon.writeBytes(best.second)
        moveAtomicReplace(tmpIcon, outFile)
        return outFile.absolutePath
    }

    /**
     * Repairs an R8 + dex2jar bytecode artifact where an inlined no-arg constructor (`new-instance T`
     * followed by `invoke-direct java/lang/Object.<init>()V`) is emitted as `NEW java/lang/Object`
     * and subsequently passed to `PUTFIELD T.<field>` / `GETFIELD T.<field>`.
     *
     * Rewrites `NEW` and `INVOKESPECIAL` to `T` and synthesizes `public <init>()V` on `T` if R8
     * stripped it — keeping strict JVM bytecode verification enabled with zero `-noverify` flags.
     */
    /**
     * Repairs R8-skipped intermediate superclass `<init>` invocations in JVM bytecode.
     * Example: `class q extends q1` where `q1 extends f0` calls `f0.<init>()` directly on `this`.
     * JVM strict verification requires invoking direct `superName` (`q1.<init>()`).
     *
     * Note: General R8-inlined object/interface/lambda constructors are now handled
     * deterministically pre-translation in `normalizeR8InlinedConstructors` on `DexFileNode`.
     */
    private fun repairSkippedSuperConstructors(
        classBytesByEntry: Map<String, ByteArray>,
    ): Map<String, ByteArray> {
        val nodes = LinkedHashMap<String, ClassNode>(classBytesByEntry.size)
        val entries = LinkedHashMap<String, String>(classBytesByEntry.size)
        for ((entryName, bytes) in classBytesByEntry) {
            val node = ClassNode()
            runCatching { ClassReader(bytes).accept(node, 0) }.onSuccess {
                nodes[node.name] = node
                entries[node.name] = entryName
            }
        }

        fun isStrictAncestor(sub: String, candidate: String): Boolean {
            var cur = nodes[sub]?.superName
            val seen = HashSet<String>()
            while (cur != null && seen.add(cur)) {
                if (cur == candidate) return true
                cur = nodes[cur]?.superName
            }
            return false
        }

        val modified = HashSet<String>()
        val needForward = LinkedHashMap<Pair<String, String>, String>()

        for (cls in nodes.values) {
            val directSuper = cls.superName ?: continue
            if (directSuper !in nodes) continue
            for (method in cls.methods) {
                if (method.name != "<init>") continue
                val hasCandidate = method.instructions.iterator().asSequence().any {
                    it is MethodInsnNode &&
                        it.opcode == Opcodes.INVOKESPECIAL &&
                        it.name == "<init>" &&
                        it.owner != cls.name &&
                        it.owner != directSuper &&
                        isStrictAncestor(directSuper, it.owner)
                }
                if (!hasCandidate) continue
                val frames = runCatching { Analyzer(SourceInterpreter()).analyze(cls.name, method) }.getOrNull()
                val insns = method.instructions.toArray()
                for (i in insns.indices) {
                    val cur = insns[i]
                    if (cur is MethodInsnNode &&
                        cur.opcode == Opcodes.INVOKESPECIAL &&
                        cur.name == "<init>" &&
                        cur.owner != cls.name &&
                        cur.owner != directSuper &&
                        isStrictAncestor(directSuper, cur.owner)
                    ) {
                        val argCount = Type.getArgumentTypes(cur.desc).size
                        val isThisReceiver = if (frames != null && frames[i] != null && frames[i].stackSize > argCount) {
                            val recv = frames[i].getStack(frames[i].stackSize - 1 - argCount)
                            recv.insns.any { it is VarInsnNode && it.opcode == Opcodes.ALOAD && it.`var` == 0 }
                        } else {
                            // Fallback for unanalyzable frames: simple previous-instruction check
                            var p = cur.previous
                            while (p != null && p.opcode < 0) p = p.previous
                            p is VarInsnNode && p.opcode == Opcodes.ALOAD && p.`var` == 0
                        }
                        if (isThisReceiver) {
                            val oldOwner = cur.owner
                            cur.owner = directSuper
                            needForward.putIfAbsent(directSuper to cur.desc, oldOwner)
                            modified.add(cls.name)
                            System.err.println("[CONVERT] Rewrote skipped super <init> in ${cls.name}.<init>: $oldOwner -> $directSuper (${cur.desc})")
                        }
                    }
                }
            }
        }

        val queue = ArrayDeque(needForward.entries.map { it.key to it.value })
        val visited = HashSet<Pair<String, String>>()
        while (queue.isNotEmpty()) {
            val (key, targetSuper) = queue.removeFirst()
            if (!visited.add(key)) continue
            val (clsName, desc) = key
            val clsNode = nodes[clsName] ?: continue
            if (clsNode.methods.any { it.name == "<init>" && it.desc == desc }) continue
            val actualSuper = if (clsNode.superName != null && clsNode.superName != clsName) clsNode.superName else targetSuper
            val argTypes = Type.getArgumentTypes(desc)
            val ctor = MethodNode(Opcodes.ACC_PUBLIC, "<init>", desc, null, null)
            ctor.instructions.add(VarInsnNode(Opcodes.ALOAD, 0))
            var slot = 1
            for (arg in argTypes) {
                ctor.instructions.add(VarInsnNode(arg.getOpcode(Opcodes.ILOAD), slot))
                slot += arg.size
            }
            ctor.instructions.add(MethodInsnNode(Opcodes.INVOKESPECIAL, actualSuper, "<init>", desc, false))
            ctor.instructions.add(InsnNode(Opcodes.RETURN))
            ctor.maxStack = slot
            ctor.maxLocals = slot
            clsNode.methods.add(0, ctor)
            modified.add(clsName)
            System.err.println("[CONVERT] Synthesized skipped super <init>$desc for $clsName -> $actualSuper")
            if (actualSuper in nodes && !nodes[actualSuper]!!.methods.any { it.name == "<init>" && it.desc == desc }) {
                queue.add((actualSuper to desc) to (nodes[actualSuper]!!.superName ?: "java/lang/Object"))
            }
        }

        if (modified.isEmpty()) return classBytesByEntry
        val out = LinkedHashMap<String, ByteArray>(classBytesByEntry)
        for (name in modified) {
            val node = nodes[name] ?: continue
            val entry = entries[name] ?: continue
            val cw = ClassWriter(0)
            node.accept(cw)
            out[entry] = cw.toByteArray()
        }
        return out
    }

    /**
     * Fixes dex2jar emitting CONSTANT_Methodref (itf=false) instead of CONSTANT_InterfaceMethodref
     * (itf=true) for INVOKESTATIC/INVOKESPECIAL calls targeting interface methods (e.g. Kotlin 2.x
     * `kotlinx.coroutines.Job.cancel$default`), which causes IncompatibleClassChangeError on JVM 21.
     */
    private fun repairInterfaceMethodRefs(
        classBytesByEntry: Map<String, ByteArray>,
    ): Map<String, ByteArray> {
        val interfaceCache = HashMap<String, Boolean>(classBytesByEntry.size)
        for ((entryName, bytes) in classBytesByEntry) {
            runCatching {
                val cr = ClassReader(bytes)
                interfaceCache[cr.className] = (cr.access and Opcodes.ACC_INTERFACE) != 0
            }
        }
        val cl = ApkConverter::class.java.classLoader
        fun isInterface(internalName: String): Boolean {
            interfaceCache[internalName]?.let { return it }
            val result = runCatching {
                cl.getResourceAsStream("$internalName.class")?.use { stream ->
                    val cr = ClassReader(stream)
                    (cr.access and Opcodes.ACC_INTERFACE) != 0
                } ?: false
            }.getOrDefault(false)
            interfaceCache[internalName] = result
            return result
        }

        val out = LinkedHashMap<String, ByteArray>(classBytesByEntry.size)
        var patchedCalls = 0
        var patchedClasses = 0
        for ((entryName, bytes) in classBytesByEntry) {
            val node = ClassNode()
            val parsed = runCatching { ClassReader(bytes).accept(node, 0) }.isSuccess
            if (!parsed) {
                out[entryName] = bytes
                continue
            }
            var changed = false
            for (method in node.methods) {
                var cur = method.instructions.first
                while (cur != null) {
                    if (cur is MethodInsnNode &&
                        !cur.itf &&
                        (cur.opcode == Opcodes.INVOKESTATIC || cur.opcode == Opcodes.INVOKESPECIAL) &&
                        isInterface(cur.owner)
                    ) {
                        cur.itf = true
                        changed = true
                        patchedCalls++
                    }
                    cur = cur.next
                }
            }
            if (changed) {
                // CONSTANT_InterfaceMethodref on INVOKESTATIC requires class file version >= 52 (Java 8).
                if ((node.version and 0xFFFF) < Opcodes.V1_8) {
                    node.version = Opcodes.V1_8
                }
                val cw = ClassWriter(0)
                node.accept(cw)
                out[entryName] = cw.toByteArray()
                patchedClasses++
            } else {
                out[entryName] = bytes
            }
        }
        if (patchedCalls > 0) {
            System.err.println("[CONVERT] Repaired $patchedCalls interface INVOKESTATIC Methodref -> InterfaceMethodref across $patchedClasses classes")
        }
        return out
    }

    /**
     * Fixes dex2jar emitting illegal method modifiers on interface methods (e.g. ACC_PUBLIC=0x1
     * without ACC_ABSTRACT or ACC_STATIC, causing ClassFormatError in `stremio` x8.a / `komga` o0.a).
     */
    private fun repairInterfaceMethodModifiers(
        classBytesByEntry: Map<String, ByteArray>,
    ): Map<String, ByteArray> {
        val out = LinkedHashMap<String, ByteArray>(classBytesByEntry.size)
        var patched = 0
        for ((entryName, bytes) in classBytesByEntry) {
            val node = ClassNode()
            if (runCatching { ClassReader(bytes).accept(node, 0) }.isFailure) {
                out[entryName] = bytes
                continue
            }
            if ((node.access and Opcodes.ACC_INTERFACE) == 0) {
                out[entryName] = bytes
                continue
            }
            var changed = false
            for (m in node.methods) {
                if (m.name == "<clinit>") continue
                val acc = m.access
                val hasBody = m.instructions.size() > 0 && (acc and Opcodes.ACC_ABSTRACT) == 0
                val isStatic = (acc and Opcodes.ACC_STATIC) != 0
                if (isStatic) {
                    val clean = (acc and (Opcodes.ACC_ABSTRACT or Opcodes.ACC_FINAL or Opcodes.ACC_PROTECTED).inv()) or Opcodes.ACC_PUBLIC
                    if (clean != acc) { m.access = clean; changed = true }
                    if ((node.version and 0xFFFF) < Opcodes.V1_8) { node.version = Opcodes.V1_8; changed = true }
                } else if (hasBody) {
                    // Java 8+ default or private interface method: strip illegal flags & ensure V1_8
                    val isPrivate = (acc and Opcodes.ACC_PRIVATE) != 0
                    val clean = if (isPrivate) {
                        acc and (Opcodes.ACC_PUBLIC or Opcodes.ACC_PROTECTED or Opcodes.ACC_ABSTRACT or Opcodes.ACC_FINAL or Opcodes.ACC_SYNCHRONIZED).inv()
                    } else {
                        (acc and (Opcodes.ACC_PROTECTED or Opcodes.ACC_FINAL or Opcodes.ACC_SYNCHRONIZED or Opcodes.ACC_NATIVE).inv()) or Opcodes.ACC_PUBLIC
                    }
                    if (clean != acc) { m.access = clean; changed = true }
                    val targetVer = if (isPrivate) Opcodes.V9 else Opcodes.V1_8
                    if ((node.version and 0xFFFF) < targetVer) { node.version = targetVer; changed = true }
                } else {
                    // Abstract interface method: must be public abstract (or static)
                    val clean = (acc and (Opcodes.ACC_PRIVATE or Opcodes.ACC_PROTECTED or Opcodes.ACC_FINAL or Opcodes.ACC_SYNCHRONIZED or Opcodes.ACC_NATIVE or Opcodes.ACC_STRICT).inv()) or Opcodes.ACC_PUBLIC or Opcodes.ACC_ABSTRACT
                    if (clean != acc) { m.access = clean; changed = true }
                }
            }
            if (changed) {
                val cw = ClassWriter(0)
                node.accept(cw)
                out[entryName] = cw.toByteArray()
                patched++
            } else {
                out[entryName] = bytes
            }
        }
        if (patched > 0) {
            System.err.println("[CONVERT] Repaired illegal interface method modifiers in $patched interface class(es)")
        }
        return out
    }

    /**
     * Kept unreferenced intentionally; replaced by deterministic DexFileNode normalization.
     */
    @Suppress("unused")
    private fun repairR8InlinedObjectConstructors(
        classBytesByEntry: Map<String, ByteArray>,
    ): Map<String, ByteArray> {
        val nodesByInternalName = LinkedHashMap<String, ClassNode>(classBytesByEntry.size)
        val entryByInternalName = LinkedHashMap<String, String>(classBytesByEntry.size)
        for ((entryName, bytes) in classBytesByEntry) {
            val node = ClassNode()
            runCatching { ClassReader(bytes).accept(node, 0) }.onSuccess {
                nodesByInternalName[node.name] = node
                entryByInternalName[node.name] = entryName
            }
        }
        val modifiedClasses = HashSet<String>()
        val needDefaultCtor = HashSet<String>()

        fun nextReal(insn: AbstractInsnNode?): AbstractInsnNode? {
            var cur = insn
            while (cur != null && cur.opcode < 0) cur = cur.next
            return cur
        }

        fun isInstantiable(name: String): Boolean {
            val node = nodesByInternalName[name] ?: return false
            if (name == "java/lang/Object" || name == "java/lang/Enum") return false
            if ((node.access and (Opcodes.ACC_INTERFACE or Opcodes.ACC_ABSTRACT or Opcodes.ACC_ENUM)) != 0) return false
            if (node.superName == "java/lang/Enum") return false
            return true
        }

        fun descriptorToInternalName(desc: String?): String? {
            if (desc == null || !desc.startsWith("L") || !desc.endsWith(";")) return null
            val name = desc.substring(1, desc.length - 1)
            return if (isInstantiable(name)) name else null
        }

        val needEnumCtor = HashSet<String>()
        val needContCtor = HashSet<String>()
        // Pair of (internalClassName, methodDesc) -> superInternalName
        val needForwardCtors = LinkedHashMap<Pair<String, String>, String>()

        for (cls in nodesByInternalName.values) {
            val isEnumSubclass = cls.superName == "java/lang/Enum" &&
                (cls.access and (Opcodes.ACC_INTERFACE or Opcodes.ACC_ABSTRACT)) == 0

            for (method in cls.methods) {
                var cur = method.instructions.first
                while (cur != null) {
                    val newInsn = cur as? TypeInsnNode
                    // Generic R8 + dex2jar artifact (covers both DEX abstract supers like MangaDex `p3`
                    // and host/library supers like MangaPlus `kotlin/jvm/internal/FunctionReferenceImpl`):
                    // `NEW Super; ...; INVOKESPECIAL Super.<init>(sig); PUTSTATIC/PUTFIELD ConcreteSub`
                    if (newInsn != null &&
                        newInsn.opcode == Opcodes.NEW &&
                        newInsn.desc != "java/lang/Object" &&
                        newInsn.desc != "java/lang/Enum" &&
                        newInsn.desc != "kotlin/coroutines/jvm/internal/ContinuationImpl"
                    ) {
                        val superNameCandidate = newInsn.desc
                        val superNode = nodesByInternalName[superNameCandidate]
                        val isDexAbstract = superNode != null && (superNode.access and Opcodes.ACC_ABSTRACT) != 0
                        val dup = nextReal(newInsn.next)
                        if (dup?.opcode == Opcodes.DUP) {
                            var scan = nextReal(dup.next)
                            var steps = 0
                            var foundInit: MethodInsnNode? = null
                            while (scan != null && steps < 18) {
                                if (scan is MethodInsnNode &&
                                    scan.opcode == Opcodes.INVOKESPECIAL &&
                                    scan.owner == superNameCandidate &&
                                    scan.name == "<init>"
                                ) {
                                    foundInit = scan
                                    break
                                }
                                if (scan is TypeInsnNode && scan.opcode == Opcodes.NEW) break
                                scan = nextReal(scan.next)
                                steps++
                            }
                            val afterInit = nextReal(foundInit?.next)
                            if (foundInit != null &&
                                afterInit is FieldInsnNode &&
                                (afterInit.opcode == Opcodes.PUTSTATIC || afterInit.opcode == Opcodes.PUTFIELD)
                            ) {
                                val target = descriptorToInternalName(afterInit.desc)
                                if (target != null &&
                                    target != superNameCandidate &&
                                    nodesByInternalName[target]?.superName == superNameCandidate &&
                                    (isDexAbstract || superNode == null)
                                ) {
                                    newInsn.desc = target
                                    foundInit.owner = target
                                    needForwardCtors[target to foundInit.desc] = superNameCandidate
                                    modifiedClasses.add(cls.name)
                                }
                            } else if (foundInit != null &&
                                afterInit is VarInsnNode &&
                                afterInit.opcode == Opcodes.ASTORE &&
                                superNode != null
                            ) {
                                // Also handles concrete super inlining (e.g. MangaPlus `j3.beginStructure`:
                                // `NEW j3; ...; j3.<init>(sig); ASTORE 1; ALOAD 1; ...; PUTFIELD y2.n` where `y2 extends j3`)
                                val localVar = afterInit.`var`
                                var s2 = nextReal(afterInit.next)
                                var s2Steps = 0
                                var subTarget: String? = null
                                while (s2 != null && s2Steps < 14 && subTarget == null) {
                                    if (s2 is VarInsnNode && s2.`var` == localVar && s2.opcode == Opcodes.ASTORE) break
                                    if (s2 is VarInsnNode && s2.`var` == localVar && s2.opcode == Opcodes.ALOAD) {
                                        val next1 = nextReal(s2.next)
                                        val next2 = nextReal(next1?.next)
                                        val field = (next1 as? FieldInsnNode) ?: (next2 as? FieldInsnNode)
                                        if (field != null &&
                                            (field.opcode == Opcodes.PUTFIELD || field.opcode == Opcodes.GETFIELD) &&
                                            field.owner != superNameCandidate &&
                                            nodesByInternalName[field.owner]?.superName == superNameCandidate &&
                                            isInstantiable(field.owner)
                                        ) {
                                            subTarget = field.owner
                                        }
                                    }
                                    s2 = nextReal(s2.next)
                                    s2Steps++
                                }
                                if (subTarget != null) {
                                    newInsn.desc = subTarget
                                    foundInit.owner = subTarget
                                    needForwardCtors[subTarget to foundInit.desc] = superNameCandidate
                                    modifiedClasses.add(cls.name)
                                }
                            }
                        }
                    }

                    // R8 + dex2jar artifact for ContinuationImpl subclasses whose `(Continuation)` ctor
                    // was inlined straight to `ContinuationImpl.<init>(Continuation)`.
                    if (newInsn != null &&
                        newInsn.opcode == Opcodes.NEW &&
                        newInsn.desc == "kotlin/coroutines/jvm/internal/ContinuationImpl"
                    ) {
                        val dup = nextReal(newInsn.next)
                        var scan = nextReal(dup?.next)
                        var depth = 0
                        var foundInit: MethodInsnNode? = null
                        while (scan != null && depth < 6) {
                            if (scan is MethodInsnNode &&
                                scan.opcode == Opcodes.INVOKESPECIAL &&
                                scan.owner == "kotlin/coroutines/jvm/internal/ContinuationImpl" &&
                                scan.name == "<init>" &&
                                scan.desc == "(Lkotlin/coroutines/Continuation;)V"
                            ) {
                                foundInit = scan
                                break
                            }
                            scan = nextReal(scan.next)
                            depth++
                        }
                        if (dup?.opcode == Opcodes.DUP && foundInit != null) {
                            val afterInit = nextReal(foundInit.next)
                            var inferredCont: String? = null
                            if (afterInit is VarInsnNode && afterInit.opcode == Opcodes.ASTORE) {
                                val localVar = afterInit.`var`
                                var s2 = nextReal(afterInit.next)
                                var steps = 0
                                while (s2 != null && steps < 10 && inferredCont == null) {
                                    if (s2 is VarInsnNode && s2.`var` == localVar && s2.opcode == Opcodes.ALOAD) {
                                        val n1 = nextReal(s2.next)
                                        if (n1 is FieldInsnNode &&
                                            (n1.opcode == Opcodes.GETFIELD || n1.opcode == Opcodes.PUTFIELD) &&
                                            isInstantiable(n1.owner) &&
                                            nodesByInternalName[n1.owner]?.superName == "kotlin/coroutines/jvm/internal/ContinuationImpl"
                                        ) {
                                            inferredCont = n1.owner
                                        }
                                    }
                                    s2 = nextReal(s2.next)
                                    steps++
                                }
                            }
                            if (inferredCont != null) {
                                newInsn.desc = inferredCont
                                foundInit.owner = inferredCont
                                needContCtor.add(inferredCont)
                                modifiedClasses.add(cls.name)
                            }
                        }
                    }

                    // R8 + dex2jar artifact for enum classes whose `(String, int)` ctor was inlined
                    // straight to `java/lang/Enum.<init>(Ljava/lang/String;I)V`:
                    // `NEW java/lang/Enum` inside `<clinit>` fails with `InstantiationError`.
                    if (isEnumSubclass &&
                        method.name == "<clinit>" &&
                        newInsn != null &&
                        newInsn.opcode == Opcodes.NEW &&
                        newInsn.desc == "java/lang/Enum"
                    ) {
                        var scan = nextReal(newInsn.next)
                        var depth = 0
                        var foundInit: MethodInsnNode? = null
                        while (scan != null && depth < 12) {
                            if (scan is MethodInsnNode &&
                                scan.opcode == Opcodes.INVOKESPECIAL &&
                                scan.owner == "java/lang/Enum" &&
                                scan.name == "<init>" &&
                                scan.desc == "(Ljava/lang/String;I)V"
                            ) {
                                foundInit = scan
                                break
                            }
                            if (scan is TypeInsnNode && scan.opcode == Opcodes.NEW) break
                            scan = nextReal(scan.next)
                            depth++
                        }
                        if (foundInit != null) {
                            newInsn.desc = cls.name
                            foundInit.owner = cls.name
                            needEnumCtor.add(cls.name)
                            modifiedClasses.add(cls.name)
                        }
                    }

                    if (newInsn != null && newInsn.opcode == Opcodes.NEW && newInsn.desc == "java/lang/Object") {
                        val dup = nextReal(newInsn.next)
                        val init = nextReal(dup?.next) as? MethodInsnNode
                        if (dup?.opcode == Opcodes.DUP &&
                            init != null &&
                            init.opcode == Opcodes.INVOKESPECIAL &&
                            init.owner == "java/lang/Object" &&
                            init.name == "<init>" &&
                            init.desc == "()V"
                        ) {
                            val afterInit = nextReal(init.next)
                            var inferredOwner: String? = null

                            // Case 1: Direct store to static/instance field immediately after `Object.<init>()V`
                            if (afterInit is FieldInsnNode &&
                                (afterInit.opcode == Opcodes.PUTSTATIC || afterInit.opcode == Opcodes.PUTFIELD)
                            ) {
                                inferredOwner = descriptorToInternalName(afterInit.desc)
                            }

                            // Case 2: Stored into a local variable via `ASTORE v`
                            if (inferredOwner == null && afterInit is VarInsnNode && afterInit.opcode == Opcodes.ASTORE) {
                                val localVar = afterInit.`var`
                                var scan = nextReal(afterInit.next)
                                var steps = 0
                                while (scan != null && steps < 16 && inferredOwner == null) {
                                    if (scan is VarInsnNode && scan.`var` == localVar) {
                                        if (scan.opcode == Opcodes.ASTORE) break
                                        if (scan.opcode == Opcodes.ALOAD) {
                                            val n1 = nextReal(scan.next)
                                            val n2 = nextReal(n1?.next)
                                            if (n1 is FieldInsnNode &&
                                                (n1.opcode == Opcodes.PUTSTATIC || n1.opcode == Opcodes.PUTFIELD)
                                            ) {
                                                // Value stored into a typed field
                                                inferredOwner = descriptorToInternalName(n1.desc)
                                            }
                                            if (inferredOwner == null) {
                                                val receiverField = (n1 as? FieldInsnNode) ?: (n2 as? FieldInsnNode)
                                                if (receiverField != null &&
                                                    (receiverField.opcode == Opcodes.PUTFIELD || receiverField.opcode == Opcodes.GETFIELD) &&
                                                    isInstantiable(receiverField.owner)
                                                ) {
                                                    inferredOwner = receiverField.owner
                                                }
                                            }
                                            if (inferredOwner == null && n1 is MethodInsnNode &&
                                                n1.opcode == Opcodes.INVOKEVIRTUAL &&
                                                isInstantiable(n1.owner)
                                            ) {
                                                inferredOwner = n1.owner
                                            }
                                        }
                                    }
                                    scan = nextReal(scan.next)
                                    steps++
                                }
                            }

                            if (inferredOwner != null) {
                                newInsn.desc = inferredOwner
                                init.owner = inferredOwner
                                needDefaultCtor.add(inferredOwner)
                                modifiedClasses.add(cls.name)
                            }
                        }
                    }
                    cur = cur.next
                }
            }
        }

        // Synthesize forwarding `<init>(args)V` for concrete subclasses whose ctor R8 inlined to abstract super
        for ((key, superName) in needForwardCtors) {
            val (targetName, desc) = key
            val target = nodesByInternalName[targetName] ?: continue
            val hasCtor = target.methods.any { it.name == "<init>" && it.desc == desc }
            if (!hasCtor) {
                val argTypes = org.objectweb.asm.Type.getArgumentTypes(desc)
                val ctor = MethodNode(Opcodes.ACC_PUBLIC, "<init>", desc, null, null)
                ctor.instructions.add(VarInsnNode(Opcodes.ALOAD, 0))
                var slot = 1
                for (arg in argTypes) {
                    ctor.instructions.add(VarInsnNode(arg.getOpcode(Opcodes.ILOAD), slot))
                    slot += arg.size
                }
                ctor.instructions.add(MethodInsnNode(Opcodes.INVOKESPECIAL, superName, "<init>", desc, false))
                ctor.instructions.add(InsnNode(Opcodes.RETURN))
                ctor.maxStack = slot
                ctor.maxLocals = slot
                target.methods.add(0, ctor)
                modifiedClasses.add(targetName)
                System.err.println("[CONVERT] Synthesized R8-stripped forwarding <init>$desc for $targetName (super=$superName)")
            }
        }

        // Synthesize `<init>(Continuation)V` for ContinuationImpl subclasses whose ctor R8 stripped
        for (targetName in needContCtor) {
            val target = nodesByInternalName[targetName] ?: continue
            val desc = "(Lkotlin/coroutines/Continuation;)V"
            val hasContCtor = target.methods.any { it.name == "<init>" && it.desc == desc }
            if (!hasContCtor) {
                val ctor = MethodNode(Opcodes.ACC_PUBLIC, "<init>", desc, null, null)
                ctor.instructions.add(VarInsnNode(Opcodes.ALOAD, 0))
                ctor.instructions.add(VarInsnNode(Opcodes.ALOAD, 1))
                ctor.instructions.add(
                    MethodInsnNode(
                        Opcodes.INVOKESPECIAL,
                        "kotlin/coroutines/jvm/internal/ContinuationImpl",
                        "<init>",
                        desc,
                        false,
                    ),
                )
                ctor.instructions.add(InsnNode(Opcodes.RETURN))
                ctor.maxStack = 2
                ctor.maxLocals = 2
                target.methods.add(0, ctor)
                modifiedClasses.add(targetName)
                System.err.println("[CONVERT] Synthesized R8-stripped ContinuationImpl <init>(Continuation)V for $targetName")
            }
        }

        // Synthesize `<init>(String, int)V` for enum subclasses whose ctor R8 inlined into `<clinit>`
        for (targetName in needEnumCtor) {
            val target = nodesByInternalName[targetName] ?: continue
            val hasEnumCtor = target.methods.any { it.name == "<init>" && it.desc == "(Ljava/lang/String;I)V" }
            if (!hasEnumCtor) {
                val ctor = MethodNode(Opcodes.ACC_PRIVATE, "<init>", "(Ljava/lang/String;I)V", null, null)
                ctor.instructions.add(VarInsnNode(Opcodes.ALOAD, 0))
                ctor.instructions.add(VarInsnNode(Opcodes.ALOAD, 1))
                ctor.instructions.add(VarInsnNode(Opcodes.ILOAD, 2))
                ctor.instructions.add(MethodInsnNode(Opcodes.INVOKESPECIAL, "java/lang/Enum", "<init>", "(Ljava/lang/String;I)V", false))
                ctor.instructions.add(InsnNode(Opcodes.RETURN))
                ctor.maxStack = 3
                ctor.maxLocals = 3
                target.methods.add(0, ctor)
                modifiedClasses.add(targetName)
                System.err.println("[CONVERT] Synthesized R8-stripped enum <init>(String,int)V for $targetName")
            }
        }

        // Recursively ensure every repaired class and any DEX superclass has a public `<init>()V`
        val ctorQueue = ArrayDeque(needDefaultCtor)
        val ctorVisited = HashSet<String>()
        while (ctorQueue.isNotEmpty()) {
            val targetName = ctorQueue.removeFirst()
            if (!ctorVisited.add(targetName)) continue
            val target = nodesByInternalName[targetName] ?: continue
            if ((target.access and Opcodes.ACC_INTERFACE) != 0) continue
            val superName = target.superName ?: "java/lang/Object"
            if (superName in nodesByInternalName) {
                ctorQueue.add(superName)
            }
            val hasNoArgCtor = target.methods.any { it.name == "<init>" && it.desc == "()V" }
            if (!hasNoArgCtor) {
                val ctor = MethodNode(Opcodes.ACC_PUBLIC, "<init>", "()V", null, null)
                ctor.instructions.add(VarInsnNode(Opcodes.ALOAD, 0))
                ctor.instructions.add(MethodInsnNode(Opcodes.INVOKESPECIAL, superName, "<init>", "()V", false))
                ctor.instructions.add(InsnNode(Opcodes.RETURN))
                ctor.maxStack = 1
                ctor.maxLocals = 1
                target.methods.add(0, ctor)
                modifiedClasses.add(targetName)
                System.err.println("[CONVERT] Synthesized R8-stripped <init>()V for $targetName (super=$superName)")
            }
        }

        if (modifiedClasses.isEmpty()) return classBytesByEntry
        val out = LinkedHashMap<String, ByteArray>(classBytesByEntry)
        for (name in modifiedClasses) {
            val node = nodesByInternalName[name] ?: continue
            val entry = entryByInternalName[name] ?: continue
            val cw = ClassWriter(0)
            node.accept(cw)
            out[entry] = cw.toByteArray()
            System.err.println("[CONVERT] Repaired R8-inlined constructor bytecode in $name")
        }
        return out
    }

    /**
     * Recomputes JVM StackMapTable frames with full awareness of the converted DEX's own class
     * hierarchy (`superName`, `interfaces`, `ACC_INTERFACE`) plus the bridge host classpath.
     *
     * `Dex2jar.computeFrames(true)` uses ASM's default `ClassWriter.getCommonSuperClass`, which
     * falls back to `java/lang/Object` whenever obfuscated extension classes (`a5`, `c1`, etc.)
     * are absent from the converter's classpath — producing `VerifyError` under strict JDK 21.
     */
    /**
     * Inserts missing `CHECKCAST` instructions detected by an ASM `SimpleVerifier` aware of the
     * converted DEX class hierarchy + bridge host classpath.
     *
     * This eliminates R8 untyped Dalvik register reuse VerifyErrors (e.g. `c0.intercept @981`,
     * `a5.c @47`, `t.intercept @981`, `f.intercept @929`, `j3.beginStructure @93`) so the worker
     * JVM can run under **default strict JDK 21 bytecode verification** with zero `-noverify` or
     * `-XX:-BytecodeVerificationRemote` flags.
     */
    private fun insertMissingCheckcastsForStrictVerification(
        classBytesByEntry: Map<String, ByteArray>,
    ): Map<String, ByteArray> {
        data class TypeMeta(val superName: String?, val interfaces: List<String>, val isInterface: Boolean)

        val dexHierarchy = HashMap<String, TypeMeta>(classBytesByEntry.size)
        for (bytes in classBytesByEntry.values) {
            runCatching {
                val cr = ClassReader(bytes)
                dexHierarchy[cr.className] = TypeMeta(
                    superName = cr.superName,
                    interfaces = cr.interfaces?.toList().orEmpty(),
                    isInterface = (cr.access and Opcodes.ACC_INTERFACE) != 0,
                )
            }
        }
        val hostLoader = ApkConverter::class.java.classLoader

        fun lookupMeta(internalName: String): TypeMeta? {
            dexHierarchy[internalName]?.let { return it }
            return runCatching {
                val cls = Class.forName(internalName.replace('/', '.'), false, hostLoader)
                TypeMeta(
                    superName = cls.superclass?.name?.replace('.', '/'),
                    interfaces = cls.interfaces.map { it.name.replace('.', '/') },
                    isInterface = cls.isInterface,
                )
            }.getOrNull()
        }

        fun isSubtypeOf(sub: String, sup: String): Boolean {
            if (sub == sup || sup == "java/lang/Object") return true
            val visited = HashSet<String>()
            val queue = ArrayDeque<String>()
            queue.add(sub)
            while (queue.isNotEmpty()) {
                val cur = queue.removeFirst()
                if (!visited.add(cur)) continue
                if (cur == sup) return true
                val meta = lookupMeta(cur) ?: continue
                meta.superName?.let { queue.add(it) }
                queue.addAll(meta.interfaces)
            }
            return false
        }

        fun needsCast(actual: Type?, expectedInternal: String): Boolean {
            if (actual == null) return false
            if (actual.sort != Type.OBJECT) return false
            val actualName = actual.internalName ?: return false
            if (actualName == "null" || actualName == expectedInternal) return false
            if (lookupMeta(expectedInternal)?.isInterface == true) return false
            return !isSubtypeOf(actualName, expectedInternal)
        }

        val out = LinkedHashMap<String, ByteArray>(classBytesByEntry)
        var totalCasts = 0
        var patchedClasses = 0

        for ((entryName, bytes) in classBytesByEntry) {
            val node = ClassNode()
            if (runCatching { ClassReader(bytes).accept(node, 0) }.isFailure) continue
            val currentType = Type.getObjectType(node.name)
            val superType = node.superName?.let { Type.getObjectType(it) }
            val ifaces = node.interfaces?.map { Type.getObjectType(it) }.orEmpty()
            val isIface = (node.access and Opcodes.ACC_INTERFACE) != 0

            val verifier = object : SimpleVerifier(Opcodes.ASM9, currentType, superType, ifaces, isIface) {
                override fun isSubTypeOf(value: BasicValue, expected: BasicValue): Boolean {
                    val expectedType = expected.type
                    val valueType = value.type
                    if (expectedType == null || valueType == null) return true
                    if (expectedType == valueType) return true
                    if (expectedType.sort == Type.OBJECT && valueType.sort == Type.OBJECT) {
                        if (expectedType.internalName == "java/lang/Object" || valueType.internalName == "null") return true
                        if (isSubtypeOf(valueType.internalName, expectedType.internalName)) return true
                    }
                    return runCatching { super.isSubTypeOf(value, expected) }.getOrDefault(false)
                }

                override fun isAssignableFrom(type: Type, other: Type): Boolean {
                    if (type == other) return true
                    if (type.sort == Type.OBJECT && other.sort == Type.OBJECT) {
                        if (type.internalName == "java/lang/Object" || other.internalName == "null") return true
                        if (isSubtypeOf(other.internalName, type.internalName)) return true
                        if (lookupMeta(type.internalName)?.isInterface == true) return true
                    }
                    return runCatching { super.isAssignableFrom(type, other) }.getOrDefault(false)
                }

                override fun isInterface(type: Type): Boolean {
                    if (type.sort != Type.OBJECT) return false
                    dexHierarchy[type.internalName]?.let { return it.isInterface }
                    return runCatching { super.isInterface(type) }.getOrDefault(false)
                }

                override fun getSuperClass(type: Type): Type {
                    if (type.sort == Type.OBJECT) {
                        dexHierarchy[type.internalName]?.superName?.let { return Type.getObjectType(it) }
                    }
                    return runCatching { super.getSuperClass(type) }.getOrDefault(Type.getObjectType("java/lang/Object"))
                }

                override fun merge(value1: BasicValue, value2: BasicValue): BasicValue {
                    if (value1 == value2) return value1
                    val t1 = value1.type
                    val t2 = value2.type
                    if (t1 == null || t2 == null) return BasicValue.UNINITIALIZED_VALUE
                    if (t1.sort == Type.OBJECT && t2.sort == Type.OBJECT) {
                        if (t1.internalName == "null") return value2
                        if (t2.internalName == "null") return value1
                        if (isSubtypeOf(t2.internalName, t1.internalName)) return value1
                        if (isSubtypeOf(t1.internalName, t2.internalName)) return value2
                        // Common ancestor across DEX + host hierarchy (never call Class.forName on DEX class!)
                        val a1 = HashSet<String>().apply {
                            val q = ArrayDeque<String>(); q.add(t1.internalName)
                            while (q.isNotEmpty()) {
                                val c = q.removeFirst()
                                if (add(c)) {
                                    lookupMeta(c)?.superName?.let { q.add(it) }
                                }
                            }
                            add("java/lang/Object")
                        }
                        var cur: String? = t2.internalName
                        val seen = HashSet<String>()
                        while (cur != null && seen.add(cur)) {
                            if (cur in a1) return BasicValue(Type.getObjectType(cur))
                            cur = lookupMeta(cur)?.superName ?: "java/lang/Object"
                        }
                        return BasicValue.REFERENCE_VALUE
                    }
                    return runCatching { super.merge(value1, value2) }.getOrDefault(BasicValue.UNINITIALIZED_VALUE)
                }
            }
            verifier.setClassLoader(hostLoader)

            var classChanged = false
            for (method in node.methods) {
                if (method.instructions.size() == 0) continue
                val frames = try {
                    Analyzer(verifier).analyze(node.name, method)
                } catch (e: Throwable) {
                    if (node.name in setOf("c0", "a5", "u4", "t", "f", "j3")) {
                        System.err.println("[CONVERT] Analyzer skipped ${node.name}.${method.name}: ${e.javaClass.simpleName}: ${e.message}")
                    }
                    continue
                }
                val srcFrames = runCatching { Analyzer(SourceInterpreter()).analyze(node.name, method) }.getOrNull()
                val insns = method.instructions.toArray()
                val insertions = ArrayList<Pair<AbstractInsnNode, TypeInsnNode>>()
                val afterInsertions = ArrayList<Pair<AbstractInsnNode, TypeInsnNode>>()
                for (i in insns.indices) {
                    val frame = frames[i] ?: continue
                    val insn = insns[i]
                    when (insn) {
                        is FieldInsnNode -> {
                            when (insn.opcode) {
                                Opcodes.GETFIELD -> {
                                    val stackTop = frame.stackSize - 1
                                    if (stackTop >= 0 && needsCast(frame.getStack(stackTop).type, insn.owner)) {
                                        insertions.add(insn to TypeInsnNode(Opcodes.CHECKCAST, insn.owner))
                                    }
                                }
                                Opcodes.PUTFIELD -> {
                                    val stackSize = frame.stackSize
                                    val fieldType = Type.getType(insn.desc)
                                    if (stackSize >= 1 && fieldType.sort == Type.OBJECT &&
                                        needsCast(frame.getStack(stackSize - 1).type, fieldType.internalName)
                                    ) {
                                        insertions.add(insn to TypeInsnNode(Opcodes.CHECKCAST, fieldType.internalName))
                                    } else if (stackSize >= 2 && needsCast(frame.getStack(stackSize - 2).type, insn.owner)) {
                                        val sf = srcFrames?.getOrNull(i)
                                        val producers = sf?.getStack(stackSize - 2)?.insns
                                        if (producers != null && producers.size == 1) {
                                            val prod = producers.first()
                                            if (prod.opcode != Opcodes.DUP && prod.opcode != Opcodes.DUP2) {
                                                afterInsertions.add(prod to TypeInsnNode(Opcodes.CHECKCAST, insn.owner))
                                            }
                                        }
                                    }
                                }
                            }
                        }
                        is MethodInsnNode -> {
                            if (insn.opcode == Opcodes.INVOKESTATIC) continue
                            val argTypes = Type.getArgumentTypes(insn.desc)
                            val receiverIdx = frame.stackSize - 1 - argTypes.size
                            if (receiverIdx >= 0 && needsCast(frame.getStack(receiverIdx).type, insn.owner)) {
                                if (argTypes.isEmpty()) {
                                    insertions.add(insn to TypeInsnNode(Opcodes.CHECKCAST, insn.owner))
                                } else {
                                    val sf = srcFrames?.getOrNull(i)
                                    val producers = sf?.getStack(receiverIdx)?.insns
                                    if (producers != null && producers.size == 1) {
                                        val prod = producers.first()
                                        if (prod.opcode != Opcodes.DUP && prod.opcode != Opcodes.DUP2) {
                                            afterInsertions.add(prod to TypeInsnNode(Opcodes.CHECKCAST, insn.owner))
                                        }
                                    }
                                }
                            }
                        }
                    }
                }
                for ((prod, castInsn) in afterInsertions) {
                    method.instructions.insert(prod, castInsn)
                    classChanged = true
                    totalCasts++
                }
                for ((target, castInsn) in insertions) {
                    method.instructions.insertBefore(target, castInsn)
                    classChanged = true
                    totalCasts++
                }
            }
            if (classChanged) {
                val cw = ClassWriter(0)
                node.accept(cw)
                out[entryName] = cw.toByteArray()
                patchedClasses++
            }
        }
        System.err.println("[CONVERT] Strict verifier checkcast pass: inserted $totalCasts casts across $patchedClasses classes")
        return out
    }

    private fun recomputeFramesWithDexHierarchy(
        classBytesByEntry: Map<String, ByteArray>,
        fallbackBytesByEntry: Map<String, ByteArray>? = null,
    ): Map<String, ByteArray> {
        data class TypeMeta(val superName: String?, val interfaces: List<String>, val isInterface: Boolean)

        val dexHierarchy = HashMap<String, TypeMeta>(classBytesByEntry.size)
        for (bytes in classBytesByEntry.values) {
            runCatching {
                val cr = ClassReader(bytes)
                dexHierarchy[cr.className] = TypeMeta(
                    superName = cr.superName,
                    interfaces = cr.interfaces?.toList().orEmpty(),
                    isInterface = (cr.access and Opcodes.ACC_INTERFACE) != 0,
                )
            }
        }
        val hostLoader = ApkConverter::class.java.classLoader

        fun lookupMeta(internalName: String): TypeMeta? {
            dexHierarchy[internalName]?.let { return it }
            return runCatching {
                val cls = Class.forName(internalName.replace('/', '.'), false, hostLoader)
                TypeMeta(
                    superName = cls.superclass?.name?.replace('.', '/'),
                    interfaces = cls.interfaces.map { it.name.replace('.', '/') },
                    isInterface = cls.isInterface,
                )
            }.getOrNull()
        }

        fun ancestors(internalName: String): Set<String> {
            val visited = LinkedHashSet<String>()
            val queue = ArrayDeque<String>()
            queue.add(internalName)
            while (queue.isNotEmpty()) {
                val cur = queue.removeFirst()
                if (!visited.add(cur)) continue
                val meta = lookupMeta(cur) ?: continue
                meta.superName?.let { queue.add(it) }
                queue.addAll(meta.interfaces)
            }
            visited.add("java/lang/Object")
            return visited
        }

        fun superChain(internalName: String): List<String> {
            val chain = ArrayList<String>()
            val seen = HashSet<String>()
            var cur: String? = internalName
            while (cur != null && seen.add(cur)) {
                chain.add(cur)
                if (cur == "java/lang/Object") break
                cur = lookupMeta(cur)?.superName ?: "java/lang/Object"
            }
            if (chain.lastOrNull() != "java/lang/Object") chain.add("java/lang/Object")
            return chain
        }

        fun commonSuperClass(type1: String, type2: String): String {
            if (type1 == type2) return type1
            if (type1 == "java/lang/Object" || type2 == "java/lang/Object") return "java/lang/Object"
            val a1 = ancestors(type1)
            if (type2 in a1) return type2
            val a2 = ancestors(type2)
            if (type1 in a2) return type1
            val m1 = lookupMeta(type1)
            val m2 = lookupMeta(type2)
            if (m1?.isInterface == true || m2?.isInterface == true) {
                return "java/lang/Object"
            }
            val chain1 = superChain(type1)
            val set2 = superChain(type2).toSet()
            return chain1.firstOrNull { it in set2 } ?: "java/lang/Object"
        }

        val out = LinkedHashMap<String, ByteArray>(classBytesByEntry.size)
        var recomputed = 0
        var fallbacks = 0
        for ((entryName, bytes) in classBytesByEntry) {
            val major = if (bytes.size >= 8) ((bytes[6].toInt() and 0xFF) shl 8) or (bytes[7].toInt() and 0xFF) else 0
            if (major < 50) {
                out[entryName] = bytes
                continue
            }
            try {
                val cr = ClassReader(bytes)
                val cw = object : ClassWriter(COMPUTE_FRAMES or COMPUTE_MAXS) {
                    override fun getCommonSuperClass(t1: String, t2: String): String =
                        commonSuperClass(t1, t2)
                }
                cr.accept(cw, ClassReader.SKIP_FRAMES)
                out[entryName] = cw.toByteArray()
                recomputed++
            } catch (e: Throwable) {
                val reverted = fallbackBytesByEntry?.get(entryName)
                if (reverted != null && !reverted.contentEquals(bytes)) {
                    out[entryName] = reverted
                    System.err.println("[CONVERT] Frame recompute fallback (reverted mutated class to pre-mutation bytes) for $entryName: ${e.message}")
                } else {
                    out[entryName] = bytes
                    System.err.println("[CONVERT] Frame recompute fallback for $entryName: ${e.message}")
                }
                fallbacks++
            }
        }
        System.err.println("[CONVERT] Recomputed frames for $recomputed classes (fallbacks=$fallbacks)")
        return out
    }

    private fun readBounded(zip: ZipFile, entry: ZipEntry): ByteArray {
        if (entry.size > MAX_ENTRY_BYTES) {
            throw IllegalArgumentException("ZIP entry exceeds size limit: ${entry.name}")
        }
        zip.getInputStream(entry).use { input ->
            val out = java.io.ByteArrayOutputStream()
            val buf = ByteArray(16 * 1024)
            var total = 0L
            while (true) {
                val n = input.read(buf)
                if (n < 0) break
                total += n
                if (total > MAX_ENTRY_BYTES) {
                    throw IllegalArgumentException("ZIP entry decompressed exceeds limit: ${entry.name}")
                }
                out.write(buf, 0, n)
            }
            return out.toByteArray()
        }
    }

    fun sha256(file: File): String {
        val md = MessageDigest.getInstance("SHA-256")
        file.inputStream().use { input ->
            val buf = ByteArray(64 * 1024)
            while (true) {
                val n = input.read(buf)
                if (n < 0) break
                md.update(buf, 0, n)
            }
        }
        return md.digest().joinToString("") { "%02x".format(it) }
    }
}
