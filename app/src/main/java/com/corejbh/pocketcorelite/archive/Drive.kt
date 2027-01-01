package com.corejbh.pocketcorelite.archive

import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URL
import java.net.URLEncoder
import java.util.Properties

/** Header names are in lower case. */
class HttpReply(val code: Int, val headers: Map<String, String>, val body: ByteArray)

fun interface Http {
    fun send(method: String, url: String, headers: Map<String, String>, body: ByteArray?): HttpReply
}

/** Plain requests over the platform's own connection, without redirects. */
class UrlHttp : Http {
    override fun send(method: String, url: String, headers: Map<String, String>, body: ByteArray?): HttpReply {
        val connection = URL(url).openConnection() as HttpURLConnection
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
            return HttpReply(code, answer, bytes)
        } finally {
            connection.disconnect()
        }
    }
}

/** Where Google answers. Tests put a server of their own here. */
class DriveHosts(
    val api: String = "https://www.googleapis.com",
    val sign: String = "https://oauth2.googleapis.com"
)

/** The app registration its owner made at Google, and the permission this phone was given. */
data class DriveKeys(val clientId: String, val clientSecret: String, val refreshToken: String? = null)

/** What to show while the owner allows access in a browser. */
data class DriveCode(
    val userCode: String,
    val page: String,
    internal val deviceCode: String,
    val intervalSeconds: Int,
    val expiresInSeconds: Int
)

/**
 * Access to the owner's Google Drive, limited to files this app made.
 *
 * Google's sign-in for devices is used: the phone shows a short code, the owner
 * types it on Google's own page, and this phone receives a permission that can be
 * withdrawn there. The app never sees a password. It needs nothing but HTTPS, so
 * no Google library is part of the app.
 */
class DriveAccount(
    private val http: Http,
    private val hosts: DriveHosts,
    private val load: () -> DriveKeys?,
    private val save: (DriveKeys) -> Unit,
    private val now: () -> Long = System::currentTimeMillis
) {
    private var token: String? = null
    private var tokenUntil = 0L

    val connected: Boolean get() = load()?.refreshToken != null

    private fun post(path: String, vararg form: Pair<String, String>): HttpReply {
        val body = form.joinToString("&") { (key, value) -> "$key=" + URLEncoder.encode(value, "UTF-8") }
        return online {
            http.send("POST", hosts.sign + path, mapOf("Content-Type" to "application/x-www-form-urlencoded"), body.toByteArray())
        }
    }

    /** First step: a code for the owner to enter at [DriveCode.page]. */
    fun start(keys: DriveKeys): DriveCode {
        val reply = post("/device/code", "client_id" to keys.clientId, "scope" to SCOPE)
        val fields = Json.fields(reply.body)
        if (reply.code != 200) throw PlaceException(
            PlaceProblem.SIGN_IN,
            if (fields["error"] == "invalid_client") "Google does not know this client ID. It has to be of the type \"TVs and Limited Input devices\"."
            else "Google answered ${fields["error"] ?: fields["error_code"] ?: reply.code}"
        )
        save(keys.copy(refreshToken = null))
        token = null
        return DriveCode(
            fields["user_code"] as? String ?: throw PlaceException(PlaceProblem.SIGN_IN, "Google sent no code"),
            (fields["verification_url"] ?: fields["verification_uri"]) as? String ?: "https://www.google.com/device",
            fields["device_code"] as? String ?: throw PlaceException(PlaceProblem.SIGN_IN, "Google sent no code"),
            (fields["interval"] as? String)?.toIntOrNull() ?: 5,
            (fields["expires_in"] as? String)?.toIntOrNull() ?: 1800
        )
    }

    /** Second step, repeated every [DriveCode.intervalSeconds]: true once the owner has agreed. */
    fun poll(code: DriveCode): Boolean {
        val keys = load() ?: throw notConnected()
        val reply = post(
            "/token", "client_id" to keys.clientId, "client_secret" to keys.clientSecret, "device_code" to code.deviceCode,
            "grant_type" to "urn:ietf:params:oauth:grant-type:device_code"
        )
        val fields = Json.fields(reply.body)
        if (reply.code == 200) {
            val scope = (fields["scope"] as? String).orEmpty()
            if (SCOPE !in scope.split(' ')) throw PlaceException(PlaceProblem.SIGN_IN, "Access to Drive was not allowed")
            save(keys.copy(refreshToken = fields["refresh_token"] as? String ?: throw notConnected()))
            remember(fields)
            return true
        }
        return when (fields["error"]) {
            "authorization_pending", "slow_down" -> false
            "access_denied" -> throw PlaceException(PlaceProblem.SIGN_IN, "Access was refused on Google's page")
            "expired_token", "invalid_grant" -> throw PlaceException(PlaceProblem.SIGN_IN, "The code has expired")
            "invalid_client" -> throw PlaceException(PlaceProblem.SIGN_IN, "The client secret does not match the client ID")
            else -> if (reply.code >= 500) false else throw PlaceException(PlaceProblem.SIGN_IN, "Google answered ${fields["error"] ?: reply.code}")
        }
    }

    private fun remember(fields: Map<*, *>) {
        token = fields["access_token"] as? String ?: throw notConnected()
        tokenUntil = now() + ((fields["expires_in"] as? String)?.toLongOrNull() ?: 0) * 1000 - 60_000
    }

    @Synchronized
    internal fun accessToken(fresh: Boolean = false): String {
        if (!fresh && now() < tokenUntil) token?.let { return it }
        val keys = load() ?: throw notConnected()
        val reply = post(
            "/token", "client_id" to keys.clientId, "client_secret" to keys.clientSecret,
            "refresh_token" to (keys.refreshToken ?: throw notConnected()), "grant_type" to "refresh_token"
        )
        if (reply.code >= 500 || reply.code == 429) throw PlaceException(PlaceProblem.OFFLINE, "Google is not answering right now")
        if (reply.code != 200) throw notConnected()
        remember(Json.fields(reply.body))
        return token!!
    }

    private fun notConnected() = PlaceException(PlaceProblem.SIGN_IN, "Google Drive has to be connected again")

    companion object {
        /** Files this app created, and nothing else in the owner's Drive. */
        const val SCOPE = "https://www.googleapis.com/auth/drive.file"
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
 */
class DriveStore(
    private val http: Http,
    private val hosts: DriveHosts,
    private val account: DriveAccount,
    private val folder: String,
    private val sessions: File,
    private val pause: (Long) -> Unit = Thread::sleep
) : ManagedStore {
    private class Remote(val ids: List<String>, val size: Long)

    private var folderId: String? = null
    private var index: HashMap<String, Remote>? = null
    private val open = Properties().also { if (sessions.isFile) sessions.inputStream().use(it::load) }
    private val arrived = HashMap<String, Long>()
    private var room: Long? = null
    private var roomAt = 0L

    private fun encode(text: String) = URLEncoder.encode(text, "UTF-8").replace("+", "%20")

    /** One request with a valid permission, tried again when Google asks for patience. */
    private fun call(method: String, url: String, headers: Map<String, String> = emptyMap(), body: ByteArray? = null): HttpReply {
        var renewed = false
        var waits = 0
        while (true) {
            val reply = online { http.send(method, url, headers + ("Authorization" to "Bearer " + account.accessToken()), body) }
            val reason = if (reply.code == 403) reason(reply) else null
            when {
                reply.code == 401 && !renewed -> {
                    renewed = true
                    account.accessToken(fresh = true)
                }
                reply.code == 401 -> throw PlaceException(PlaceProblem.SIGN_IN, "Google Drive has to be connected again")
                reason == "storageQuotaExceeded" -> throw PlaceException(PlaceProblem.FULL, "Google Drive is full")
                reply.code == 429 || reply.code >= 500 || reason in BUSY -> {
                    if (waits == 4) throw PlaceException(PlaceProblem.OFFLINE, "Google Drive is busy, try again later")
                    pause(1000L shl waits++)
                }
                else -> return reply
            }
        }
    }

    private fun reason(reply: HttpReply): String? {
        val error = Json.fields(reply.body)["error"] as? Map<*, *> ?: return null
        return ((error["errors"] as? List<*>)?.firstOrNull() as? Map<*, *>)?.get("reason") as? String
    }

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
            val url = "${hosts.api}/drive/v3/files?pageSize=1000&spaces=drive&fields=" +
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
            val reply = call("POST", "${hosts.api}/drive/v3/files?fields=id", JSON, body)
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
        index = null
        return index().mapValues { it.value.size }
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
        arrived.remove(name)
        progress(name, call("PUT", address, mapOf("Content-Range" to range), bytes), total)
    }

    private fun begin(name: String, total: Long): String {
        val body = """{"name":${Json.quote(name)},"parents":[${Json.quote(folderId(create = true)!!)}]}""".toByteArray()
        val headers = JSON + mapOf("X-Upload-Content-Type" to "application/octet-stream", "X-Upload-Content-Length" to total.toString())
        val reply = call("POST", "${hosts.api}/upload/drive/v3/files?uploadType=resumable&fields=id", headers, body)
        if (reply.code != 200) throw refused(reply, name)
        // The permission is sent along with every piece, so it must not go anywhere else.
        return reply.headers["location"]?.takeIf { it.startsWith(hosts.api + "/") }
            ?: throw IOException("Google Drive gave no usable upload address")
    }

    @Synchronized
    override fun read(name: String, offset: Long, length: Int): ByteArray {
        requireObjectName(name)
        if (length == 0) return ByteArray(0)
        val remote = index()[name] ?: throw PlaceException(PlaceProblem.INCOMPLETE, "$name is not in Google Drive").also { index = null }
        val reply = call(
            "GET", "${hosts.api}/drive/v3/files/${encode(remote.ids[0])}?alt=media",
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
        val reply = call("DELETE", "${hosts.api}/drive/v3/files/${encode(id)}")
        if (reply.code != 204 && reply.code != 200 && reply.code != 404) throw refused(reply, what)
    }

    @Synchronized
    override fun freeBytes(): Long? {
        // Asked before every piece of an upload, so the answer is used for a minute.
        if (room == null || System.nanoTime() - roomAt > 60_000_000_000) {
            val reply = call("GET", "${hosts.api}/drive/v3/about?fields=storageQuota")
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

    private companion object {
        const val FOLDER_TYPE = "application/vnd.google-apps.folder"
        const val UNIT = 256 shl 10
        val JSON = mapOf("Content-Type" to "application/json; charset=UTF-8")
        val BUSY = setOf("rateLimitExceeded", "userRateLimitExceeded", "backendError")
    }
}
