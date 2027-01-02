package com.corejbh.pocketcorelite.archive

import java.io.ByteArrayOutputStream
import java.io.IOException
import java.net.URLDecoder

/** Google Drive as far as the archive uses it, with its rules about pieces, ranges and permissions. */
internal class FakeDrive : Http, DriveAccess {
    class Stored(val name: String, val parent: String?, val folder: Boolean, var bytes: ByteArray)
    private class Session(val name: String, val parent: String, val total: Long) { val data = ByteArrayOutputStream() }

    val files = LinkedHashMap<String, Stored>()
    private val sessions = HashMap<String, Session>()
    private var counter = 0
    private var validToken = ""
    /** The owner withdrew the permission, or Google let it run out. */
    var revoked = false
    var limit: Long? = 15L shl 30
    var offline = false
    /** What happens to the next requests: true when it arrives and its answer is lost, false when it does not arrive. */
    val breaks = ArrayDeque<Boolean>()
    /** The next answers, used up one by one, before the real ones. */
    val trouble = ArrayDeque<HttpReply>()
    /** When set, an upload piece is taken only up to this many bytes. */
    var takeAtMost: Int? = null
    var requests = 0
    /** Drive can need a moment until it knows the hash of a new file. */
    var tellsHashes = true
    var downloaded = 0L
    /** A byte of every new file goes wrong. */
    var spoils = false
    /** How long an answer takes, and the most requests that were on their way at once. */
    var delay = 0L
    var most = 0
    private var waiting = 0
    var renewals = 0

    val used: Long get() = files.values.sumOf { it.bytes.size.toLong() }

    override fun token(): String {
        if (revoked) throw PlaceException(PlaceProblem.SIGN_IN, DriveStore.CONNECT_AGAIN)
        return validToken.ifEmpty { "old" }
    }

    override fun renew(refused: String): String {
        check(refused != validToken)
        renewals++
        token()
        return "token${++counter}".also { validToken = it }
    }

    fun expireToken() {
        validToken = ""
    }

    fun expireSessions() = sessions.clear()

    private fun json(code: Int, text: String) = HttpReply(code, emptyMap(), text.toByteArray())

    fun error(code: Int, reason: String) = json(code, """{"error":{"code":$code,"errors":[{"reason":"$reason","domain":"x"}]}}""")

    private fun form(text: String) = text.split('&').filter { '=' in it }
        .associate { it.substringBefore('=') to URLDecoder.decode(it.substringAfter('='), "UTF-8") }

    override fun send(method: String, url: String, headers: Map<String, String>, body: ByteArray?): HttpReply {
        synchronized(this) { most = maxOf(most, ++waiting) }
        if (delay > 0) Thread.sleep(delay)
        return synchronized(this) {
            waiting--
            val lost = breaks.removeFirstOrNull()
            if (lost == false) throw IOException("unexpected end of stream")
            answer(method, url, headers, body).also { if (lost == true) throw IOException("unexpected end of stream") }
        }
    }

    private fun answer(method: String, url: String, headers: Map<String, String>, body: ByteArray?): HttpReply {
        requests++
        if (offline) throw IOException("no route to host")
        val path = url.substringAfter("://").substringAfter('/').substringBefore('?')
        val query = form(url.substringAfter('?', ""))
        check(url.startsWith("https://api.test/")) { "the permission was sent to $url" }
        trouble.removeFirstOrNull()?.let { return it }
        if (validToken.isEmpty() || headers["Authorization"] != "Bearer $validToken") return json(401, "{}")
        return when {
            path == "drive/v3/about" -> json(200, """{"storageQuota":{${limit?.let { "\"limit\":\"$it\"," } ?: ""}"usage":"$used"}}""")
            path == "drive/v3/files" && method == "GET" -> list(query)
            path == "drive/v3/files" && method == "POST" -> {
                val fields = Json.fields(body!!)
                json(200, """{"id":"${add(Stored(fields["name"] as String, null, true, ByteArray(0)))}"}""")
            }
            path == "upload/drive/v3/files" -> {
                val fields = Json.fields(body!!)
                val total = headers["X-Upload-Content-Length"]!!.toLong()
                if (limit?.let { used + total > it } == true) return error(403, "storageQuotaExceeded")
                val id = "s${++counter}"
                sessions[id] = Session(fields["name"] as String, (fields["parents"] as List<*>)[0] as String, total)
                HttpReply(200, mapOf("location" to "https://api.test/session/$id"), ByteArray(0))
            }
            path.startsWith("session/") -> piece(path.substringAfter('/'), headers["Content-Range"]!!, body!!)
            path.startsWith("drive/v3/files/") -> {
                val id = path.substringAfterLast('/')
                val file = files[id] ?: return error(404, "notFound")
                if (method == "DELETE") {
                    files.remove(id)
                    return HttpReply(204, emptyMap(), ByteArray(0))
                }
                if (query["fields"] == "sha256Checksum") {
                    val hash = java.security.MessageDigest.getInstance("SHA-256").digest(file.bytes).joinToString("") { "%02x".format(it) }
                    return json(200, if (tellsHashes) """{"sha256Checksum":"$hash"}""" else "{}")
                }
                downloaded += headers["Range"]!!.removePrefix("bytes=").split('-').map(String::toLong).let { (a, b) -> b - a + 1 }
                val (from, to) = headers["Range"]!!.removePrefix("bytes=").split('-').map(String::toInt)
                if (from >= file.bytes.size) return error(416, "requestedRangeNotSatisfiable")
                HttpReply(206, emptyMap(), file.bytes.copyOfRange(from, minOf(to + 1, file.bytes.size)))
            }
            else -> error(400, "badRequest")
        }
    }

    private fun add(file: Stored): String = "f${1000 + ++counter}".also { files[it] = file }

    private fun list(query: Map<String, String>): HttpReply {
        val q = query["q"]!!
        val quoted = Regex("'([^']*)'").findAll(q).map { it.groupValues[1] }.toList()
        val found = files.entries.filter { (_, file) -> if ("in parents" in q) file.parent == quoted[0] && (quoted.size == 1 || file.name.startsWith(quoted[1])) else if ("name contains" in q) file.folder && file.name.startsWith(quoted[0]) else file.folder && file.name == quoted[0] }
        // Small pages, so that following them is tested as well.
        val from = query["pageToken"]?.toInt() ?: 0
        val page = found.drop(from).take(2)
        val next = if (from + 2 < found.size) "\"nextPageToken\":\"${from + 2}\"," else ""
        return json(200, "{$next\"files\":[" + page.joinToString(",") { (id, file) ->
            """{"id":"$id","name":"${file.name}"${if (file.folder) "" else ",\"size\":\"${file.bytes.size}\""}}"""
        } + "]}")
    }

    private fun piece(id: String, range: String, body: ByteArray): HttpReply {
        val session = sessions[id] ?: return error(404, "notFound")
        check(range.substringAfter('/').toLong() == session.total)
        if (!range.startsWith("bytes */")) {
            val (from, to) = range.removePrefix("bytes ").substringBefore('/').split('-').map(String::toLong)
            if (from != session.data.size().toLong() || to - from + 1 != body.size.toLong()) return error(400, "badRequest")
            if (to + 1 != session.total && body.size % (256 shl 10) != 0) return error(400, "badRequest")
            session.data.write(body, 0, takeAtMost?.let { minOf(it, body.size) } ?: body.size)
        }
        val size = session.data.size()
        if (size.toLong() == session.total) {
            sessions.remove(id)
            val bytes = session.data.toByteArray()
            if (spoils) bytes[bytes.size / 3]++
            return json(200, """{"id":"${add(Stored(session.name, session.parent, false, bytes))}"}""")
        }
        return HttpReply(308, if (size == 0) emptyMap() else mapOf("range" to "bytes=0-${size - 1}"), ByteArray(0))
    }
}
