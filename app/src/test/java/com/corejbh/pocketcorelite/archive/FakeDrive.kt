package com.corejbh.pocketcorelite.archive

import java.io.ByteArrayOutputStream
import java.io.IOException
import java.net.URLDecoder

/** Google Drive as far as the archive uses it, with its rules about pieces, ranges and permissions. */
internal class FakeDrive(private val clientId: String = "client", private val clientSecret: String = "secret") : Http {
    class Stored(val name: String, val parent: String?, val folder: Boolean, var bytes: ByteArray)
    private class Session(val name: String, val parent: String, val total: Long) { val data = ByteArrayOutputStream() }

    val files = LinkedHashMap<String, Stored>()
    private val sessions = HashMap<String, Session>()
    private var counter = 0
    private var validToken = ""
    var allowed = false
    var revoked = false
    var limit: Long? = 15L shl 30
    var offline = false
    /** The next answers, used up one by one, before the real ones. */
    val trouble = ArrayDeque<HttpReply>()
    /** When set, an upload piece is taken only up to this many bytes. */
    var takeAtMost: Int? = null
    var requests = 0

    val used: Long get() = files.values.sumOf { it.bytes.size.toLong() }

    fun expireToken() {
        validToken = ""
    }

    fun expireSessions() = sessions.clear()

    private fun json(code: Int, text: String) = HttpReply(code, emptyMap(), text.toByteArray())

    fun error(code: Int, reason: String) = json(code, """{"error":{"code":$code,"errors":[{"reason":"$reason","domain":"x"}]}}""")

    private fun form(text: String) = text.split('&').filter { '=' in it }
        .associate { it.substringBefore('=') to URLDecoder.decode(it.substringAfter('='), "UTF-8") }

    override fun send(method: String, url: String, headers: Map<String, String>, body: ByteArray?): HttpReply {
        requests++
        if (offline) throw IOException("no route to host")
        val path = url.substringAfter("://").substringAfter('/').substringBefore('?')
        val query = form(url.substringAfter('?', ""))
        if (url.startsWith("https://sign.test/")) return sign(path, form(String(body!!)))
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
                val (from, to) = headers["Range"]!!.removePrefix("bytes=").split('-').map(String::toInt)
                if (from >= file.bytes.size) return error(416, "requestedRangeNotSatisfiable")
                HttpReply(206, emptyMap(), file.bytes.copyOfRange(from, minOf(to + 1, file.bytes.size)))
            }
            else -> error(400, "badRequest")
        }
    }

    private fun sign(path: String, form: Map<String, String>): HttpReply {
        if (form["client_id"] != clientId) return json(401, """{"error":"invalid_client"}""")
        if (path == "device/code") return json(
            200, """{"device_code":"dev","user_code":"ABCD-EFGH","verification_url":"https:\/\/www.google.com\/device","expires_in":1800,"interval":5}"""
        )
        if (form["client_secret"] != clientSecret) return json(401, """{"error":"invalid_client"}""")
        if (form["grant_type"] == "refresh_token") {
            if (revoked || form["refresh_token"] != "refresh") return json(400, """{"error":"invalid_grant"}""")
        } else if (!allowed) return json(428, """{"error":"authorization_pending"}""")
        validToken = "token${++counter}"
        return json(
            200, """{"access_token":"$validToken","expires_in":3599,"refresh_token":"refresh","scope":"${DriveAccount.SCOPE}","token_type":"Bearer"}"""
        )
    }

    private fun add(file: Stored): String = "f${1000 + ++counter}".also { files[it] = file }

    private fun list(query: Map<String, String>): HttpReply {
        val q = query["q"]!!
        val quoted = Regex("'([^']*)'").findAll(q).map { it.groupValues[1] }.toList()
        val found = files.entries.filter { (_, file) -> if ("in parents" in q) file.parent == quoted[0] else file.folder && file.name == quoted[0] }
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
            return json(200, """{"id":"${add(Stored(session.name, session.parent, false, session.data.toByteArray()))}"}""")
        }
        return HttpReply(308, if (size == 0) emptyMap() else mapOf("range" to "bytes=0-${size - 1}"), ByteArray(0))
    }
}
