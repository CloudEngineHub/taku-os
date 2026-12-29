package org.agentos.lab

import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.File
import java.net.URL
import java.nio.file.Files
import java.security.MessageDigest
import java.util.zip.GZIPOutputStream
import org.json.JSONArray
import org.json.JSONObject
import org.taku.acphost.*

/** Synthetic tar and deterministic transport. No network, executable, account or real profile. */
internal object AgyHostTest {
    private const val ADDRESS =
        "https://storage.googleapis.com/antigravity-public/antigravity-cli/1.0.1-123/android-arm/cli_android_arm64.tar.gz"
    private val elf = ByteArray(64).apply {
        byteArrayOf(127, 69, 76, 70, 2, 1, 1).copyInto(this)
        byteArrayOf(3, 0, -73, 0).copyInto(this, 16)
    }
    private fun ByteArray.sha() = MessageDigest.getInstance("SHA-256").digest(this).hex()

    val executableHash get() = elf.sha()

    fun archive(member: String = "antigravity", type: String = "0", extra: Boolean = false): ByteArray {
        val header = ByteArray(512)
        fun field(offset: Int, value: String) = value.toByteArray().copyInto(header, offset)
        field(0, member)
        field(124, elf.size.toString(8))
        field(156, type)
        field(257, "ustar")
        header.fill(32, 148, 156)
        field(148, header.sumOf { it.toInt() }.toString(8).padStart(6, '0') + "\u0000 ")
        val output = ByteArrayOutputStream()
        GZIPOutputStream(output).use {
            it.write(header)
            it.write(elf.copyOf(512))
            if (extra) it.write(header)
            it.write(ByteArray(1024))
        }
        return output.toByteArray()
    }

    fun run() {
        verifyHandshake()
        val dir = Files.createTempDirectory("agy-host").toFile()
        try { verify(dir) } finally { dir.deleteRecursively() }
    }

    private fun verifyHandshake() {
        fun handshake() = JSONObject().put("protocolVersion", 1)
            .put("agentInfo", JSONObject().put("version", "1.6.5"))
            .put("agentCapabilities", JSONObject().put("loadSession", true)
                .put("mcpCapabilities", JSONObject().put("http", true)))
            .put("authMethods", JSONArray().put(JSONObject().put("id", "oauth-personal")))
        check(acceptsAgyHandshake(handshake(), "1.6.5"))
        check(!acceptsAgyHandshake(handshake(), "1.6.4"))
        check(!acceptsAgyHandshake(handshake().put("protocolVersion", 2), "1.6.5"))
        check(!acceptsAgyHandshake(handshake().put("authMethods", JSONArray()
            .put(JSONObject().put("id", "gemini-api-key"))), "1.6.5"))
        for (key in listOf("loadSession", "mcpCapabilities")) {
            val result = handshake()
            result.getJSONObject("agentCapabilities").remove(key)
            check(!acceptsAgyHandshake(result, "1.6.5"))
        }
    }

    private fun verify(dir: File) {
        val bytes = archive()
        val pin = File(dir, "agy.txt")
        val cache = File(dir, "acp")
        val home = File(dir, "agy").apply { mkdir() }
        val marker = File(home, "preserved").apply { writeText("snapshot") }
        val hash = elf.sha()
        val pinRow = "agy.tar.gz ${bytes.sha()} ${bytes.size} $ADDRESS $hash ${elf.size}\n"
        var truncate = true
        val offsets = mutableListOf<Long>()
        val transport = Transport { url, offset ->
            check(url.toString() == ADDRESS)
            offsets += offset
            val count = bytes.size - offset.toInt()
            Response(if (offset == 0L) 200 else 206, mapOf("content-length" to count.toString(),
                "content-range" to "bytes $offset-${bytes.lastIndex}/${bytes.size}"),
                ByteArrayInputStream(bytes, offset.toInt(), if (truncate) 17 else count)) {}
        }
        fun host() = RuntimeDownloads(File(dir, "opencode.txt"), cache, transport = transport)
        for (bad in listOf(pinRow + pinRow, pinRow.replace("storage.googleapis.com", "example.org"))) {
            pin.writeText(bad)
            check(host().status("agy").getString("state") == "unavailable")
        }
        pin.writeText(pinRow)
        var manager = host()
        fun settled(): JSONObject {
            repeat(500) {
                val status = manager.status("agy")
                if (!status.getBoolean("busy") && status.getBoolean("costConfirmed")) return status
                Thread.sleep(10)
            }
            error("agy transfer did not settle")
        }
        check(settled().getLong("remainingBytes") == bytes.size.toLong() && offsets.isEmpty())
        manager.change("agy", "install")
        check(settled().getLong("transferredBytes") == 17L)
        manager.change("agy", "cancelDownload")
        check(settled().getString("state") == "available" && settled().getLong("downloadedBytes") == 0L)
        manager.change("agy", "install")
        check(settled().getString("state") == "failed")
        manager = host()
        check(settled().getString("state") == "paused" && settled().getLong("remainingBytes") == bytes.size - 17L)
        truncate = false
        manager.change("agy", "install")
        check(settled().getString("state") == "installed" && settled().getLong("transferredBytes") == bytes.size - 17L)
        check(offsets == listOf(0L, 0L, 17L) && File(cache, "agy-$hash").sha256() == hash)
        val release = Release("agy", "1.0.1", 1L, true, "QA",
            listOf(RuntimeFile("agy.tar.gz", bytes.size.toLong(), bytes.sha(), URL(ADDRESS))),
            hash, emptyMap(), "", Long.MAX_VALUE)
        val slots = RuntimeSlots(File(dir, "slots"), transport, probe = { _, _ -> })
        slots.prepare(release) {}
        check(slots.agyTransferredBytes == 0L && offsets.size == 3)
        val active = slots.verify(release)
        val env = ProcessBuilder().apply { useSlot(release, active) }.environment()
        check(env["TAKU_AGY_SHA256"] == hash && env["TAKU_RUNTIME_ID"] == "agy")
        check(runCatching { slots.prepare(release.copy(tree = "a".repeat(64))) {} }.exceptionOrNull()?.message ==
            "RUNTIME_INTEGRITY_FAILED")
        check(slots.verify(release) == active)
        manager.change("agy", "uninstall")
        check(marker.readText() == "snapshot" && !File(cache, "agy-$hash").exists() && !manager.installed("agy"))
        slots.prune("agy", emptySet())
        truncate = true
        check(runCatching { slots.prepare(release) {} }.exceptionOrNull()?.message == "RUNTIME_DOWNLOAD_FAILED")
        check(slots.agyTransferredBytes == 17L)
        truncate = false
        slots.prune("agy", emptySet(), release)
        slots.prepare(release) {}
        check(slots.agyTransferredBytes == bytes.size - 17L && offsets.takeLast(2) == listOf(0L, 17L))
        val target = File(slots.verify(release), "agy")
        check(target.delete())
        Files.createSymbolicLink(target.toPath(), marker.toPath())
        check(runCatching { slots.verify(release) }.exceptionOrNull()?.message == "RUNTIME_INTEGRITY_FAILED")
        slots.prune("agy", emptySet())
        check(marker.readText() == "snapshot")
        for (bad in listOf(archive("../outside"), archive(type = "2"), archive(extra = true))) {
            val malformed = File(dir, "malformed").apply { writeBytes(bad) }
            check(runCatching { extractAgy(malformed, marker, hash) }.exceptionOrNull()?.message == "RUNTIME_INTEGRITY_FAILED")
            check(marker.readText() == "snapshot")
        }
        println("agy host passed: vendor pins, cancel, resumed bytes, extraction, slot reuse, isolation")
    }
}
