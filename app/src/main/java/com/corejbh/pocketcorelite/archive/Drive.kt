package com.corejbh.pocketcorelite.archive

import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URL
import java.net.URLEncoder
import java.util.Properties
import java.util.concurrent.Callable
import java.util.concurrent.ExecutionException
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.ThreadPoolExecutor
import java.util.concurrent.TimeUnit
import java.util.concurrent.locks.ReentrantLock
import kotlin.concurrent.withLock
import kotlin.random.Random

/** Header names are in lower case. */
class HttpReply(val code: Int, val headers: Map<String, String>, val body: ByteArray)

fun interface Http {
    fun send(method: String, url: String, headers: Map<String, String>, body: ByteArray?): HttpReply
}

/**
 * Plain requests over the platform's own connection, without redirects. An answer
 * is read to its end, after which the platform can use the connection again.
 */
class UrlHttp : Http {
    override fun send(method: String, url: String, headers: Map<String, String>, body: ByteArray?): HttpReply {
        val connection = URL(url).openConnection() as HttpURLConnection
        var finished = false
        try {
            connection.requestMethod = method
            connection.instanceFollowRedirects = false
            connection.connectTimeout = 20_000
            connection.readTimeout = 60_000
            headers.forEach(connection::setRequestProperty)
            if (body != null) {
                connection.doOutput = true
                connection.setFixedLengthStreamingMode(body.size)
                connection.outputStream.use { it.write(body) }
            }
            val code = connection.responseCode
            val stream = if (code >= 400) connection.errorStream else connection.inputStream
            val bytes = stream?.use { it.readBytes() } ?: ByteArray(0)
            val answer = HashMap<String, String>()
            connection.headerFields.forEach { (name, values) -> if (name != null) answer[name.lowercase()] = values.last() }
            finished = true
            return HttpReply(code, answer, bytes)
        } finally {
            // Setting up a new one takes several trips before the request itself.
            if (!finished) connection.disconnect()
        }
    }
}

/**
 * Permission to use the owner's Drive, limited to files this app created. Both
 * calls throw a [PlaceException] with SIGN_IN when the owner has to agree again.
 */
interface DriveAccess {
    fun token(): String

    /** A new token in place of one that Drive refused. */
    fun renew(refused: String): String
}

/** Lets a limited number of requests through at a time: half as many after a complaint, and one more after every twenty good ones. */
private class Lanes(private val most: Int) {
    private val lock = ReentrantLock()
    private val free = lock.newCondition()
    private var limit = most
    private var busy = 0
    private var good = 0

    fun <T> use(block: () -> T): T {
        lock.withLock {
            while (busy >= limit) free.await()
            busy++
        }
        try {
            return block()
        } finally {
            lock.withLock {
                busy--
                free.signalAll()
            }
        }
    }

    fun fewer() = lock.withLock {
        limit = maxOf(1, limit / 2)
        good = 0
    }

    fun worked() = lock.withLock {
        if (limit < most && ++good >= 20) {
            limit++
            good = 0
            free.signalAll()
        }
    }
}

private inline fun <T> online(block: () -> T): T = try {
    block()
} catch (error: PlaceException) {
    throw error
} catch (error: IOException) {
    throw PlaceException(PlaceProblem.OFFLINE, "Google Drive cannot be reached", error)
}

/**
 * The archive in a folder of the owner's Google Drive.
 *
 * Uploads use Drive's resumable protocol. The address of an unfinished upload is
 * kept in [sessions], so an upload goes on after the app was closed.
 *
 * Reads do not hold the lock while they wait for Drive, and [readAll] sends up to
 * [LANES] of them at once. When Drive asks for patience, fewer are sent for a while.
 */
class DriveStore(
    private val http: Http,
    private val access: DriveAccess,
    private val folder: String,
    private val sessions: File,
    private val pause: (Long) -> Unit = { Thread.sleep(it + Random.nextLong(it / 4 + 1)) },
    private val api: String = "https://www.googleapis.com"
) : ManagedStore {
    private class Remote(val ids: List<String>, val size: Long)

    private var folderId: String? = null
    private var index: HashMap<String, Remote>? = null
    private val open = Properties().also { if (sessions.isFile) sessions.inputStream().use(it::load) }
    private val arrived = HashMap<String, Long>()
    private var room: Long? = null
    private var roomAt = 0L

    private val lanes = Lanes(LANES)
    private val readers = ThreadPoolExecutor(LANES, LANES, 10, TimeUnit.SECONDS, LinkedBlockingQueue()) { task ->
        Thread(task, "drive-read").apply { isDaemon = true }
    }.apply { allowCoreThreadTimeOut(true) }
    private val tokenLock = Any()
    private var token: String? = null
    private var tokenAt = 0L

    private fun encode(text: String) = URLEncoder.encode(text, "UTF-8").replace("+", "%20")

    /**
     * One request with a valid permission, tried again when Google asks for patience.
     *
     * A connection that was not used for a while may be closed already, and that shows only
     * when something is sent. So one that breaks is no sign that Drive is out of reach. With
     * [again] the request is repeated then. It has to be one that may arrive twice.
     */
    private fun call(method: String, url: String, headers: Map<String, String> = emptyMap(), body: ByteArray? = null, again: Boolean = true): HttpReply {
        var token = token()
        var renewed = false
        var waits = 0
        var broken = 0
        while (true) {
            val reply = try {
                lanes.use { online { http.send(method, url, headers + ("Authorization" to "Bearer $token"), body) } }
            } catch (error: PlaceException) {
                if (!again || error.problem != PlaceProblem.OFFLINE || ++broken > BREAKS) throw error
                pause(1000L * broken)
                continue
            }
            val reason = if (reply.code == 403) reason(reply) else null
            when {
                reply.code == 401 && !renewed -> {
                    renewed = true
                    token = renew(token)
                }
                reply.code == 401 -> throw PlaceException(PlaceProblem.SIGN_IN, CONNECT_AGAIN)
                reason == "storageQuotaExceeded" -> throw PlaceException(PlaceProblem.FULL, "Google Drive is full")
                reply.code == 429 || reply.code >= 500 || reason in BUSY -> {
                    if (waits == 4) throw PlaceException(PlaceProblem.OFFLINE, "Google Drive is busy, try again later")
                    lanes.fewer()
                    val asked = reply.headers["retry-after"]?.toLongOrNull()?.coerceIn(0, 60) ?: 0
                    pause(maxOf(1000L shl waits++, asked * 1000))
                }
                else -> {
                    lanes.worked()
                    return reply
                }
            }
        }
    }

    /** Asking Google's services for the permission takes time as well, so the answer is used for a few minutes. */
    private fun token(): String = synchronized(tokenLock) {
        token?.takeIf { System.nanoTime() - tokenAt < 300_000_000_000 } ?: access.token().also(::keep)
    }

    /** Several requests can be refused for the same permission; only the first of them has to get a new one. */
    private fun renew(refused: String): String = synchronized(tokenLock) {
        token?.takeIf { it != refused } ?: run {
            token = null
            access.renew(refused).also(::keep)
        }
    }

    private fun keep(value: String) {
        token = value
        tokenAt = System.nanoTime()
    }

    private fun reason(reply: HttpReply): String? {
        val error = Json.fields(reply.body)["error"] as? Map<*, *> ?: return null
        return ((error["errors"] as? List<*>)?.firstOrNull() as? Map<*, *>)?.get("reason") as? String
    }

    @Synchronized
    private fun refused(reply: HttpReply, what: String): IOException {
        index = null
        folderId = null
        return if (reply.code == 404) PlaceException(PlaceProblem.INCOMPLETE, "$what is not in Google Drive")
        else IOException("Google Drive answered ${reply.code} ${reason(reply).orEmpty()} for $what".trim())
    }

    private fun list(query: String): List<Map<*, *>> {
        val found = ArrayList<Map<*, *>>()
        var page: String? = null
        do {
            val url = "$api/drive/v3/files?pageSize=1000&spaces=drive&fields=" +
                encode("nextPageToken,files(id,name,size)") + "&q=" + encode(query) + (page?.let { "&pageToken=" + encode(it) } ?: "")
            val reply = call("GET", url)
            if (reply.code != 200) throw refused(reply, folder)
            val fields = Json.fields(reply.body)
            (fields["files"] as? List<*>)?.forEach { if (it is Map<*, *>) found.add(it) }
            page = fields["nextPageToken"] as? String
        } while (page != null)
        return found
    }

    private fun folderId(create: Boolean): String? {
        folderId?.let { return it }
        val found = list("name = '$folder' and mimeType = '$FOLDER_TYPE' and trashed = false")
        // With two of them the one that was found first stays in use as long as the app runs.
        folderId = found.minOfOrNull { it["id"] as String }
        if (folderId == null && create) {
            val body = """{"name":${Json.quote(folder)},"mimeType":"$FOLDER_TYPE"}""".toByteArray()
            // Arriving twice, this would make two folders.
            val reply = call("POST", "$api/drive/v3/files?fields=id", JSON, body, again = false)
            if (reply.code != 200) throw refused(reply, folder)
            folderId = Json.fields(reply.body)["id"] as? String
        }
        return folderId
    }

    private fun index(): HashMap<String, Remote> = index ?: HashMap<String, Remote>().also { map ->
        val parent = folderId(create = false)
        if (parent != null) list("'$parent' in parents and trashed = false").groupBy { it["name"] as? String }.forEach { (name, files) ->
            if (name == null) return@forEach
            fun size(file: Map<*, *>) = (file["size"] as? String)?.toLongOrNull() ?: 0
            val sorted = files.sortedByDescending(::size)
            map[name] = Remote(sorted.map { it["id"] as String }, size(sorted[0]))
        }
        index = map
    }

    @Synchronized
    override fun objects(): Map<String, Long> {
        // The owner may have deleted the folder by hand, so nothing is taken from memory here.
        index = null
        folderId = null
        return index().mapValues { it.value.size }
    }

    override fun names(prefix: String): Set<String> {
        val parent = synchronized(this) { folderId(create = false) } ?: return emptySet()
        // Drive looks for words that begin like this, so what it finds is compared once more.
        return list("'$parent' in parents and name contains '$prefix' and trashed = false")
            .mapNotNullTo(HashSet()) { file -> (file["name"] as? String)?.takeIf { it.startsWith(prefix) } }
    }

    private fun keepSession(name: String, value: String?) {
        if (value == null) open.remove(name) else open[name] = value
        arrived.remove(name)
        val temporary = File(sessions.path + ".tmp")
        FileOutputStream(temporary).use { open.store(it, null) }
        if (!temporary.renameTo(sessions)) throw IOException("cannot remember the upload")
    }

    @Synchronized
    override fun uploaded(name: String): Long {
        requireObjectName(name)
        index()[name]?.let { return it.size }
        arrived[name]?.let { return it }
        val (total, address) = open.getProperty(name)?.split(' ', limit = 2) ?: return 0
        val reply = call("PUT", address, mapOf("Content-Range" to "bytes */$total"), ByteArray(0))
        return progress(name, reply, total.toLong())
    }

    /** Reads how far an upload is from Drive's answer. */
    private fun progress(name: String, reply: HttpReply, total: Long): Long = when (reply.code) {
        200, 201 -> {
            val id = Json.fields(reply.body)["id"] as? String
            keepSession(name, null)
            if (id == null) index = null else index?.put(name, Remote(listOf(id), total))
            room = null
            total
        }
        308 -> (reply.headers["range"]?.substringAfter('-')?.toLongOrNull()?.plus(1) ?: 0L).also { arrived[name] = it }
        // The address has run out after a week. The upload starts over.
        else -> {
            keepSession(name, null)
            if (reply.code != 404 && reply.code != 410 && reply.code != 400) throw refused(reply, name)
            0L
        }
    }

    @Synchronized
    override fun upload(name: String, offset: Long, bytes: ByteArray, total: Long) {
        require(uploaded(name) == offset && offset + bytes.size <= total) { "upload of $name does not continue at $offset" }
        require(offset + bytes.size == total || bytes.size % UNIT == 0) { "Drive takes pieces of 256 KB" }
        if (open.getProperty(name)?.substringBefore(' ') != total.toString()) keepSession(name, "$total " + begin(name, total))
        val address = open.getProperty(name).substringAfter(' ')
        val range = if (bytes.isEmpty()) "bytes */$total" else "bytes $offset-${offset + bytes.size - 1}/$total"
        var broken = 0
        while (true) {
            arrived.remove(name)
            try {
                progress(name, call("PUT", address, mapOf("Content-Range" to range), bytes, again = false), total)
                return
            } catch (error: PlaceException) {
                if (error.problem != PlaceProblem.OFFLINE || ++broken > BREAKS) throw error
                pause(1000L * broken)
                // Some of the piece may have arrived, or all of it. Then the caller goes on from there.
                index = null
                if (uploaded(name) != offset) return
            }
        }
    }

    private fun begin(name: String, total: Long): String {
        val body = """{"name":${Json.quote(name)},"parents":[${Json.quote(folderId(create = true)!!)}]}""".toByteArray()
        val headers = JSON + mapOf("X-Upload-Content-Type" to "application/octet-stream", "X-Upload-Content-Length" to total.toString())
        val reply = call("POST", "$api/upload/drive/v3/files?uploadType=resumable&fields=id", headers, body)
        if (reply.code != 200) throw refused(reply, name)
        // The permission is sent along with every piece, so it must not go anywhere else.
        return reply.headers["location"]?.takeIf { it.startsWith("$api/") }
            ?: throw IOException("Google Drive gave no usable upload address")
    }

    @Synchronized
    private fun idOf(name: String): String {
        requireObjectName(name)
        val remote = index()[name] ?: throw PlaceException(PlaceProblem.INCOMPLETE, "$name is not in Google Drive").also { index = null }
        return remote.ids[0]
    }

    override fun read(name: String, offset: Long, length: Int): ByteArray =
        if (length == 0) ByteArray(0) else download(idOf(name), name, offset, length)

    /** Drive works it out on its side, for every file it keeps. Right after an upload it can be missing for a moment. */
    override fun sha256(name: String): ByteArray? {
        val reply = call("GET", "$api/drive/v3/files/${encode(idOf(name))}?fields=sha256Checksum")
        if (reply.code != 200) throw refused(reply, name)
        val text = Json.fields(reply.body)["sha256Checksum"] as? String ?: return null
        return if (text.matches(Regex("[0-9a-fA-F]{64}"))) ByteArray(32) { text.substring(2 * it, 2 * it + 2).toInt(16).toByte() } else null
    }

    override fun readAll(parts: List<ObjectStore.Part>): List<ByteArray> {
        if (parts.size < 2) return parts.map { read(it.name, it.offset, it.length) }
        val ids = parts.map { idOf(it.name) }
        val running = parts.mapIndexed { index, part ->
            readers.submit(Callable { if (part.length == 0) ByteArray(0) else download(ids[index], part.name, part.offset, part.length) })
        }
        try {
            return running.map { it.get() }
        } catch (error: ExecutionException) {
            throw error.cause ?: error
        } finally {
            // After a failure nobody waits for the rest.
            running.forEach { it.cancel(true) }
        }
    }

    private fun download(id: String, name: String, offset: Long, length: Int): ByteArray {
        val reply = call(
            "GET", "$api/drive/v3/files/${encode(id)}?alt=media",
            // Without "identity" the platform may ask for a compressed answer, which a range does not fit.
            mapOf("Range" to "bytes=$offset-${offset + length - 1}", "Accept-Encoding" to "identity")
        )
        return when {
            reply.code == 206 && reply.body.size == length -> reply.body
            reply.code == 200 && reply.body.size >= offset + length -> reply.body.copyOfRange(offset.toInt(), offset.toInt() + length)
            reply.code == 206 || reply.code == 200 -> throw PlaceException(PlaceProblem.DAMAGED, "$name came back incomplete")
            else -> throw refused(reply, name)
        }
    }

    @Synchronized
    override fun delete(name: String) {
        requireObjectName(name)
        if (open.containsKey(name)) keepSession(name, null)
        for (id in index()[name]?.ids.orEmpty()) remove(id, name)
        index?.remove(name)
        room = null
    }

    private fun remove(id: String, what: String) {
        val reply = call("DELETE", "$api/drive/v3/files/${encode(id)}")
        if (reply.code != 204 && reply.code != 200 && reply.code != 404) throw refused(reply, what)
    }

    @Synchronized
    override fun freeBytes(): Long? {
        // Asked before every piece of an upload, so the answer is used for a minute.
        if (room == null || System.nanoTime() - roomAt > 60_000_000_000) {
            val reply = call("GET", "$api/drive/v3/about?fields=storageQuota")
            if (reply.code != 200) throw refused(reply, "the free space")
            val quota = Json.fields(reply.body)["storageQuota"] as? Map<*, *>
            val limit = (quota?.get("limit") as? String)?.toLongOrNull() ?: return null
            room = maxOf(0, limit - ((quota["usage"] as? String)?.toLongOrNull() ?: 0))
            roomAt = System.nanoTime()
        }
        return room
    }

    @Synchronized
    override fun removeIfEmpty() {
        val id = folderId(create = false) ?: return
        if (objects().isNotEmpty()) return
        remove(id, folder)
        folderId = null
        index = null
    }

    /** Names of all archives this app made in the account, also from another phone. */
    fun archives(): List<String> =
        list("name contains '$ARCHIVE_PREFIX' and mimeType = '$FOLDER_TYPE' and trashed = false")
            .mapNotNull { it["name"] as? String }.filter { it.startsWith(ARCHIVE_PREFIX) }.distinct()

    companion object {
        const val CONNECT_AGAIN = "Google Drive has to be connected again"
        private const val FOLDER_TYPE = "application/vnd.google-apps.folder"
        private const val UNIT = 256 shl 10
        private const val LANES = 8
        /** So often a request is repeated after its connection broke. */
        private const val BREAKS = 2
        private val JSON = mapOf("Content-Type" to "application/json; charset=UTF-8")
        private val BUSY = setOf("rateLimitExceeded", "userRateLimitExceeded", "backendError")
    }
}
