package org.agentos.lab

import java.io.BufferedReader
import java.io.File
import java.io.IOException
import java.net.InetAddress
import java.net.ServerSocket
import java.net.Socket
import java.nio.file.Files
import java.util.Collections
import java.util.UUID
import java.util.concurrent.CompletableFuture
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import kotlin.concurrent.thread
import org.json.JSONArray
import org.json.JSONObject

/**
 * Archiving, restoring, deleting, pinning and listing conversations through the production broker: its
 * [SessionRemovalRuntime] with the backend it has on the phone, and the queue's own [CodexAppServer.control].
 * Only what the host lacks is replaced: the directory, the device's shell (tests/session-removals/device),
 * the Codex process, which answers from memory here, and the other runtime, a loopback ACP server.
 */
object SessionRemovalRuntimeTest {
    private val root: File = Files.createTempDirectory("session-removal-runtime").toFile()
    private val registry by lazy { RuntimeRegistry() }

    @JvmStatic
    fun main(args: Array<String>) {
        broker(File(root, "runtime"))
        FakeCodex.start()
        try {
            // Codex cannot start on this host: each list needs a conversation of another runtime to show at all.
            conversation("claude", "Kept"); carryOut(conversation("claude", "Kept archived"), "archive")
            otherRuntimesArchiveRestoreAndDelete()
            archivingEndsThePinAndDeletingTheRecord()
            onlyAConversationInTheListCanBePinned()
            anArchivedConversationIsReadButNotRun()
            theArchivedListHoldsEveryRuntime()
            deletingStopsTheTurnOfAnotherRuntime()
            otherRuntimesNeedNoCodex()
            anUnreadableCodexFamilyIsRetried()
            aRestoredConversationIsInTheSavedListAtOnce()
        } finally { root.deleteRecursively() }
        println("Session removal runtime passed: every runtime's conversations archive, restore, delete, pin and list alike")
        System.exit(0)
    }

    /** Before any class of the broker reads it: the broker's directory is a constant. */
    private fun broker(runtime: File) {
        File(runtime, "tasks").mkdirs()
        val unsafe = Class.forName("sun.misc.Unsafe").getDeclaredField("theUnsafe").apply { isAccessible = true }.get(null) as sun.misc.Unsafe
        val constants = Class.forName("org.agentos.lab.TaskBroker")
        for ((name, value) in mapOf("ROOT" to runtime, "TASKS" to File(runtime, "tasks"))) {
            val field = constants.getDeclaredField(name)
            @Suppress("DEPRECATION")
            unsafe.putObject(unsafe.staticFieldBase(field), unsafe.staticFieldOffset(field), value)
        }
        check(TaskBroker.ROOT == runtime)
    }

    /** Codex as the broker's queue sees it: the conversations it holds, active or archived. */
    private object FakeCodex {
        /** Codex is away: whatever it is asked fails, and is counted. */
        @Volatile var away = false
        val asked = AtomicInteger()
        /** The next requests for a conversation's sub-agents fail. */
        @Volatile var familyUnreadable = false
        val active: MutableSet<String> = Collections.synchronizedSet(LinkedHashSet())
        val archived: MutableSet<String> = Collections.synchronizedSet(LinkedHashSet())
        fun start() = thread(isDaemon = true, name = "fake-codex") {
            while (true) {
                val call = NativeBridge.inbox.take()
                asked.incrementAndGet()
                try { call.result.complete(answer(call.method, call.params)) } catch (error: Exception) { call.result.completeExceptionally(error) }
            }
        }
        private fun row(id: String) = JSONObject().put("id", id).put("name", "Codex").put("preview", "").put("createdAt", 1).put("updatedAt", 1)
        fun answer(method: String, params: JSONObject): JSONObject {
            if (away) throw IOException("Codex is away")
            if (familyUnreadable && params.has("ancestorThreadId")) throw IOException("SESSION_FAMILY_INCOMPLETE")
            val id = params.optString("threadId")
            if (id.isNotEmpty() && id !in active && id !in archived) throw IOException("Codex has no conversation $id")
            when (method) {
                "thread/archive" -> { active -= id; archived += id }
                "thread/unarchive" -> { archived -= id; active += id }
                "thread/delete" -> { active -= id; archived -= id }
                "thread/read", "thread/loaded/list" -> {}
                "thread/list" -> {
                    val rows = if (params.has("ancestorThreadId")) emptySet() else if (params.optBoolean("archived")) archived else active
                    return JSONObject().put("data", JSONArray(rows.map(::row))).put("nextCursor", JSONObject.NULL)
                }
                else -> throw IOException("Unexpected Codex request $method")
            }
            return JSONObject().put("thread", row(id)).put("data", JSONArray()).put("nextCursor", JSONObject.NULL)
        }
    }

    private fun conversation(runtimeId: String, name: String): String {
        val id = UUID.randomUUID().toString()
        if (runtimeId != RuntimeRegistry.CODEX_ID) registry.saveThreadMeta(id, runtimeId, "") else FakeCodex.active += id
        AgentViews.save(JSONObject().put("id", id).put("name", name).put("preview", name).put("createdAt", 1).put("updatedAt", 1)
            .put("status", JSONObject().put("type", "idle")).put("runtimeId", runtimeId).put("turns", JSONArray()))
        return id
    }

    /** What the queue answers the App and the Agent. */
    private fun control(method: String, vararg params: Pair<String, Any>): JSONObject {
        val directory = Files.createTempDirectory(root.toPath(), "control").toFile()
        CodexAppServer.control(directory, JSONObject().put("method", method).put("params", JSONObject(params.toMap())))
        return JSONObject(File(directory, "response.json").readText())
    }
    private fun listed(archived: Boolean): List<String> {
        val answer = control("thread/list", "archived" to archived)
        check(answer.getBoolean("ok")) { "list archived=$archived: $answer" }
        val rows = answer.getJSONObject("result").getJSONArray("data")
        return (0 until rows.length()).map { rows.getJSONObject(it).getString("id") }
    }
    private fun pin(id: String, pinned: Boolean = true) = control("thread/pinToTop/set", "threadId" to id, "pinned" to pinned)
    private fun pinned(id: String) = ThreadActivity.fields(id, JSONObject().put("id", id)).optBoolean("pinnedToTop")
    /** Whether the activity record holds [id] in the end; it is written a moment after a change. */
    private fun recorded(id: String): Boolean {
        Thread.sleep(2 * ThreadActivity.WRITE_DELAY_MS)
        return JSONObject(File(AgentViews.ROOT, "thread-activity.json").readText()).getJSONObject("threads").has(id)
    }

    private fun carryOut(id: String, target: String) {
        val request = SessionRemovalRuntime.submit(id, target).getString("requestId")
        val until = System.nanoTime() + TimeUnit.SECONDS.toNanos(20)
        while (true) {
            val now = SessionRemovalRuntime.control(JSONObject().put("action", "get").put("threadId", id).put("requestId", request))
            if (now.getBoolean("completed")) { check(now.getBoolean("targetReached")) { "$target: $now" }; return }
            check(System.nanoTime() < until) { "$target of $id never ended: $now" }
            Thread.sleep(20)
        }
    }

    private fun otherRuntimesArchiveRestoreAndDelete() {
        val id = conversation("claude", "Trip")
        check(id in listed(false) && id !in listed(true))
        carryOut(id, "archive")
        check(id !in listed(false) && id in listed(true)) { "an archived conversation moves to the archived ones" }
        carryOut(id, "restore")
        check(id in listed(false) && id !in listed(true)) { "a restored one is back" }
        carryOut(id, "delete")
        check(id !in listed(false) && id !in listed(true)) { "a deleted one is in neither list" }
        check(registry.removalState(id) == SessionRemovals.State.ABSENT)
    }

    private fun archivingEndsThePinAndDeletingTheRecord() {
        for (runtime in listOf(RuntimeRegistry.CODEX_ID, "claude")) {
            val id = conversation(runtime, "Pinned in $runtime")
            ThreadActivity.pinToTop(id, true, 1)
            check(pinned(id))
            carryOut(id, "archive")
            check(!pinned(id)) { "$runtime: archiving ends the pin" }
            carryOut(id, "restore")
            check(!pinned(id)) { "$runtime: restoring does not bring it back" }
            ThreadActivity.pinToTop(id, true, 2)
            check(recorded(id))
            carryOut(id, "delete")
            check(!recorded(id)) { "$runtime: nothing is kept of a deleted conversation" }
        }
    }

    private fun onlyAConversationInTheListCanBePinned() {
        val live = conversation("claude", "Live"); val archived = conversation("claude", "Archived"); val deleted = conversation("claude", "Deleted")
        carryOut(archived, "archive"); carryOut(deleted, "delete")
        check(pin(live).getBoolean("ok") && pinned(live))
        for (id in listOf(archived, deleted)) {
            val refused = pin(id)
            check(!refused.getBoolean("ok") && refused.getString("message") == "THREAD_UNAVAILABLE") { "pinning what is not in the list: $refused" }
            check(!pinned(id))
            check(pin(id, pinned = false).getBoolean("ok")) { "unpinning always works" }
        }
    }

    private fun anArchivedConversationIsReadButNotRun() {
        val id = conversation("claude", "Notes")
        carryOut(id, "archive")
        check(control("thread/read", "threadId" to id).getBoolean("ok")) { "an archived conversation can be read" }
        val refused = runCatching { run(id, "claude") }.exceptionOrNull()
        check(refused is IOException && refused.message == "THREAD_UNAVAILABLE") { "an archived conversation takes no turn: $refused" }
        carryOut(id, "restore")
        val task = run(id, "claude")
        check(JSONObject(File(task, "state.json").readText()).getString("messageCode") == "RUNTIME_NOT_INSTALLED") { "a restored one gets as far as its runtime" }
    }

    private fun theArchivedListHoldsEveryRuntime() {
        val other = conversation("claude", "Other"); val codex = conversation(RuntimeRegistry.CODEX_ID, "Codex")
        carryOut(other, "archive"); carryOut(codex, "archive")
        check(other in listed(true)) { "Codex being away takes the other runtimes' conversations from neither list" }
        for (id in listed(true)) carryOut(id, "delete")
        val failed = control("thread/list", "archived" to true)
        check(!failed.getBoolean("ok")) { "with nothing else to show, Codex being away is an error, not an empty list: $failed" }
    }

    private fun run(id: String, runtimeId: String): File {
        val directory = File(TaskBroker.ROOT, "tasks/${System.nanoTime()}").apply { mkdirs() }
        RuntimeManager.runReserved(directory, JSONObject().put("id", directory.name).put("prompt", "Hello").put("conversationId", id), id, runtimeId)
        return directory
    }

    /** Another runtime over a socket: it takes a prompt and works on it until it is told to stop. */
    private class FakeRuntime : AutoCloseable {
        private val server = ServerSocket(0, 1, InetAddress.getByName("127.0.0.1"))
        val endpoint = "127.0.0.1:${server.localPort}"
        val prompted = CompletableFuture<Unit>()
        val cancelled = CompletableFuture<String>()
        private val loop = thread(isDaemon = true, name = "fake-runtime") { runCatching { server.accept().use(::serve) } }

        private fun serve(socket: Socket) {
            val reader: BufferedReader = socket.getInputStream().bufferedReader()
            val writer = socket.getOutputStream().bufferedWriter()
            fun reply(request: JSONObject, result: JSONObject) {
                writer.write(JSONObject().put("jsonrpc", "2.0").put("id", request.getInt("id")).put("result", result).toString() + "\n")
                writer.flush()
            }
            var prompt: JSONObject? = null
            while (true) {
                val message = JSONObject(reader.readLine() ?: return)
                when (message.optString("method")) {
                    "session/new" -> reply(message, JSONObject().put("sessionId", "remote"))
                    "session/prompt" -> { prompt = message; prompted.complete(Unit) }
                    "session/cancel" -> {
                        cancelled.complete(message.getJSONObject("params").getString("sessionId"))
                        reply(prompt!!, JSONObject().put("stopReason", "cancelled"))
                    }
                    else -> if (message.has("id")) reply(message, JSONObject())
                }
            }
        }
        override fun close() { server.close(); loop.interrupt() }
    }

    private fun deletingStopsTheTurnOfAnotherRuntime() {
        FakeRuntime().use { runtime ->
            val profile = RuntimeManager.control(JSONObject().put("action", "configure").put("id", "acp:fake").put("name", "Fake")
                .put("transport", RuntimeProfile.TRANSPORT_ACP_TCP).put("endpoint", runtime.endpoint)).getString("id")
            val id = conversation(profile, "Working")
            val turn = CompletableFuture.supplyAsync { run(id, profile) }
            CompletableFuture.anyOf(runtime.prompted, turn).get(20, TimeUnit.SECONDS)
            check(runtime.prompted.isDone && !turn.isDone) { "the turn is running: " + runCatching { File(turn.get(), "state.json").readText() } }
            carryOut(id, "delete")
            check(runtime.cancelled.get(5, TimeUnit.SECONDS) == "remote") { "the runtime is told to stop" }
            val state = JSONObject(File(turn.get(10, TimeUnit.SECONDS), "state.json").readText())
            check(state.getString("state") == "cancelled") { "its task ends as stopped: $state" }
            check(id !in listed(false)) { "and nothing of it comes back" }
        }
    }

    /** What [id]'s removal came to, waiting for its record to reach [phase]. */
    private fun awaitPhase(id: String, phase: String): JSONObject {
        val until = System.nanoTime() + TimeUnit.SECONDS.toNanos(20)
        while (true) {
            val now = SessionRemovalRuntime.control(JSONObject().put("action", "get").put("threadId", id))
            if (now.optString("phase") == phase) return now
            check(System.nanoTime() < until) { "$id never reached $phase: $now" }
            Thread.sleep(10)
        }
    }

    /** Codex may be unable to start for good, and a conversation it never had must still go. */
    private fun otherRuntimesNeedNoCodex() {
        FakeCodex.away = true
        val before = FakeCodex.asked.get()
        try {
            for ((target, marker) in listOf("archive" to "archived", "delete" to "deleted")) {
                val id = conversation("claude", "Without Codex"); val child = conversation("claude", "Its recorded child")
                families()[child] = listOf(child, id)
                carryOut(id, target)
                val receipt = SessionRemovalRuntime.control(JSONObject().put("action", "get").put("threadId", id))
                check(receipt.getInt("sessionCount") == 2 && receipt.getInt("cancelledCount") == 2) { "the child on record goes with it: $receipt" }
                check(!AgentViews.threads.containsKey(child) && child !in families()) { "nothing of the child is kept" }
                val saved = JSONObject(File(TaskBroker.ROOT, "thread-availability/$id.json").readText())
                check(saved.getString("state") == marker) { "$target: $saved" }
                check(!SessionRemovalRuntime.pending(id) && !SessionRemovalRuntime.pending(child)) { "$target lifts its fence" }
            }
            check(FakeCodex.asked.get() == before) { "Codex is asked nothing: ${FakeCodex.asked.get() - before}" }
        } finally { FakeCodex.away = false }
    }
    @Suppress("UNCHECKED_CAST")
    private fun families(): MutableMap<String, List<String>> = DedicatedScreens::class.java.getDeclaredField("sessionFamilies")
        .apply { isAccessible = true }.get(DedicatedScreensOnDevice.shared()) as MutableMap<String, List<String>>

    private fun anUnreadableCodexFamilyIsRetried() {
        val id = conversation(RuntimeRegistry.CODEX_ID, "Family unknown")
        FakeCodex.familyUnreadable = true
        try {
            SessionRemovalRuntime.submit(id, "archive")
            val waiting = awaitPhase(id, "retry")
            check(!waiting.getBoolean("completed") && id in FakeCodex.active && SessionRemovalRuntime.pending(id)) { "nothing is archived without its family: $waiting" }
        } finally { FakeCodex.familyUnreadable = false }
        carryOut(id, "delete")
    }

    /** The saved list itself, which others read without asking for it to be made. */
    private fun savedRow(id: String): JSONObject? {
        val rows = JSONObject(File(AgentViews.ROOT, "threads.json").readText()).getJSONArray("data")
        return (0 until rows.length()).map { rows.getJSONObject(it) }.firstOrNull { it.getString("id") == id }
    }
    private fun aRestoredConversationIsInTheSavedListAtOnce() {
        val id = conversation("claude", "Back at once")
        ThreadActivity.pinToTop(id, true, 1)
        carryOut(id, "archive")
        check(savedRow(id) == null) { "archived: not in the saved list" }
        carryOut(id, "restore")
        val row = checkNotNull(savedRow(id)) { "restored: in the saved list before anyone opens or lists it" }
        check(row.getString("name") == "Back at once" && !row.optBoolean("pinnedToTop")) { "as it was, but not on top: $row" }
    }
}
