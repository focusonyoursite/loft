package app.loft.android.core

import android.content.Context
import android.net.Uri
import java.io.ByteArrayOutputStream
import java.net.HttpURLConnection
import java.net.URL
import java.net.URLEncoder
import java.util.Base64
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/**
 * Pluggable non-LAN transports sharing the exact `loft-sync-envelope-v1` E2E format
 * as Desktop (`sync-file.js`, `sync-webdav.js`, `sync-gdrive.js`).
 */
object CloudSyncSecrets {
    const val KEY_PASSPHRASE = "sync_e2e_passphrase"
    const val KEY_WEBDAV_PASS = "sync_webdav_password"
    const val KEY_GDRIVE_TOKEN = "sync_gdrive_access_token"
}

fun normalizeWebDavEndpoint(raw: String): String {
    val clean = raw.trim()
    require(clean.isNotEmpty()) { "Vul een WebDAV-URL in." }
    val url = URL(clean)
    val proto = url.protocol.lowercase()
    require(proto == "https" || (proto == "http" && MemorySyncCrypto.isPrivateLanAddress(url.host))) {
        "WebDAV vereist https:// buiten je lokale netwerk."
    }
    val base = clean.trimEnd('/')
    return if (base.endsWith(".json")) base else "$base/loft-memory-sync.json"
}

class WebDavMemoryTransport(
    private val store: LoftMemoryStore,
    private val urlProvider: () -> String,
    private val usernameProvider: () -> String,
    private val passwordProvider: () -> String,
    private val passphraseProvider: () -> String,
    private val allowedProvider: () -> Boolean,
) {
    suspend fun syncNow(): SyncStatus = withContext(Dispatchers.IO) {
        if (!allowedProvider()) {
            return@withContext SyncStatus(SyncState.BLOCKED, "Sync geblokkeerd door Privacy-pauze of lokaal-modus")
        }
        try {
            val targetUrl = normalizeWebDavEndpoint(urlProvider())
            val user = usernameProvider()
            val pass = passwordProvider()
            val authHeader = if (user.isNotEmpty() || pass.isNotEmpty()) {
                val raw = "$user:$pass".toByteArray(Charsets.UTF_8)
                "Basic ${Base64.getEncoder().encodeToString(raw)}"
            } else {
                null
            }
            val passphrase = passphraseProvider()
            val (getCode, getBody) = httpRequest("GET", targetUrl, authHeader, null)
            if (getCode == 200 && getBody.isNotBlank()) {
                store.importJson(SyncCryptoEnvelope.decodePayload(getBody, passphrase))
            } else if (getCode != 404 && getCode != 200) {
                return@withContext SyncStatus(SyncState.ERROR, "WebDAV GET mislukt ($getCode)")
            }
            val payload = SyncCryptoEnvelope.encodePayload(store.exportJson(), passphrase)
            val (putCode, _) = httpRequest("PUT", targetUrl, authHeader, payload)
            if (putCode !in 200..299) {
                return@withContext SyncStatus(SyncState.ERROR, "WebDAV PUT mislukt ($putCode)")
            }
            SyncStatus(
                SyncState.IDLE,
                if (passphrase.isNotBlank()) "WebDAV gesynchroniseerd (E2E)" else "WebDAV gesynchroniseerd",
                lastSyncAt = System.currentTimeMillis(),
            )
        } catch (t: Throwable) {
            SyncStatus(SyncState.ERROR, LoftLog.sanitize(t.message ?: t.javaClass.simpleName))
        }
    }

    private fun httpRequest(method: String, target: String, auth: String?, body: String?): Pair<Int, String> {
        val conn = (URL(target).openConnection() as HttpURLConnection).apply {
            requestMethod = method
            connectTimeout = 10_000
            readTimeout = 12_000
            instanceFollowRedirects = false
            if (auth != null) setRequestProperty("Authorization", auth)
            if (body != null) {
                doOutput = true
                setRequestProperty("Content-Type", "application/json")
            }
        }
        return try {
            if (body != null) {
                conn.outputStream.use { it.write(body.toByteArray(Charsets.UTF_8)) }
            }
            val code = conn.responseCode
            val stream = if (code in 200..299) conn.inputStream else conn.errorStream
            val out = ByteArrayOutputStream()
            stream?.use { input ->
                val buf = ByteArray(4096)
                var total = 0
                while (true) {
                    val n = input.read(buf)
                    if (n < 0) break
                    total += n
                    require(total <= SyncCryptoEnvelope.MAX_ENVELOPE_BYTES) { "WebDAV-bestand te groot (>512 KB)." }
                    out.write(buf, 0, n)
                }
            }
            code to out.toString(Charsets.UTF_8.name())
        } finally {
            conn.disconnect()
        }
    }
}

class GoogleDriveMemoryTransport(
    private val store: LoftMemoryStore,
    private val tokenProvider: () -> String,
    private val passphraseProvider: () -> String,
    private val allowedProvider: () -> Boolean,
) {
    private var cachedFileId: String? = null

    suspend fun syncNow(): SyncStatus = withContext(Dispatchers.IO) {
        if (!allowedProvider()) {
            return@withContext SyncStatus(SyncState.BLOCKED, "Sync geblokkeerd door Privacy-pauze of lokaal-modus")
        }
        val token = tokenProvider().trim()
        if (token.isEmpty()) {
            return@withContext SyncStatus(SyncState.UNPAIRED, "Vul eerst een Google Drive OAuth-token in.")
        }
        try {
            val passphrase = passphraseProvider()
            val fileId = findFileId(token)
            if (fileId != null) {
                val (code, body) = driveRequest("GET", "https://www.googleapis.com/drive/v3/files/$fileId?alt=media", token, null, null)
                if (code == 200 && body.isNotBlank()) {
                    store.importJson(SyncCryptoEnvelope.decodePayload(body, passphrase))
                }
            }
            val payload = SyncCryptoEnvelope.encodePayload(store.exportJson(), passphrase)
            if (fileId != null) {
                val (code, _) = driveRequest(
                    "PATCH",
                    "https://www.googleapis.com/upload/drive/v3/files/$fileId?uploadType=media",
                    token,
                    "application/json",
                    payload,
                )
                if (code !in 200..299) {
                    return@withContext SyncStatus(SyncState.ERROR, "Google Drive upload mislukt ($code)")
                }
            } else {
                val boundary = "loft-drive-${System.currentTimeMillis()}"
                val meta = """{"name":"loft-memory-sync.json","parents":["appDataFolder"]}"""
                val multipart = buildString {
                    append("--$boundary\r\nContent-Type: application/json; charset=UTF-8\r\n\r\n$meta\r\n")
                    append("--$boundary\r\nContent-Type: application/json\r\n\r\n$payload\r\n")
                    append("--$boundary--\r\n")
                }
                val (code, res) = driveRequest(
                    "POST",
                    "https://www.googleapis.com/upload/drive/v3/files?uploadType=multipart&fields=id",
                    token,
                    "multipart/related; boundary=$boundary",
                    multipart,
                )
                if (code !in 200..299) {
                    return@withContext SyncStatus(SyncState.ERROR, "Google Drive aanmaken mislukt ($code)")
                }
                cachedFileId = Regex(""""id"\s*:\s*"([^"]+)"""").find(res)?.groupValues?.get(1)
            }
            SyncStatus(
                SyncState.IDLE,
                if (passphrase.isNotBlank()) "Google Drive gesynchroniseerd (E2E)" else "Google Drive gesynchroniseerd",
                lastSyncAt = System.currentTimeMillis(),
            )
        } catch (t: Throwable) {
            SyncStatus(SyncState.ERROR, LoftLog.sanitize(t.message ?: t.javaClass.simpleName))
        }
    }

    private fun findFileId(token: String): String? {
        cachedFileId?.let { return it }
        val q = URLEncoder.encode("name='loft-memory-sync.json'", "UTF-8")
        val url = "https://www.googleapis.com/drive/v3/files?spaces=appDataFolder&fields=files(id,name)&q=$q"
        val (code, body) = driveRequest("GET", url, token, null, null)
        if (code !in 200..299) error("Google Drive zoeken mislukt ($code)")
        return Regex(""""id"\s*:\s*"([^"]+)"""").find(body)?.groupValues?.get(1)?.also { cachedFileId = it }
    }

    private fun driveRequest(method: String, target: String, token: String, contentType: String?, body: String?): Pair<Int, String> {
        val conn = (URL(target).openConnection() as HttpURLConnection).apply {
            requestMethod = method
            connectTimeout = 10_000
            readTimeout = 12_000
            setRequestProperty("Authorization", "Bearer $token")
            if (body != null && contentType != null) {
                doOutput = true
                setRequestProperty("Content-Type", contentType)
            }
        }
        return try {
            if (body != null) conn.outputStream.use { it.write(body.toByteArray(Charsets.UTF_8)) }
            val code = conn.responseCode
            val stream = if (code in 200..299) conn.inputStream else conn.errorStream
            val out = stream?.use { it.readBytes().toString(Charsets.UTF_8) }.orEmpty()
            code to out
        } finally {
            conn.disconnect()
        }
    }
}

class FileMemoryTransport(
    private val context: Context,
    private val store: LoftMemoryStore,
    private val uriProvider: () -> String,
    private val passphraseProvider: () -> String,
    private val allowedProvider: () -> Boolean,
) {
    suspend fun syncNow(): SyncStatus = withContext(Dispatchers.IO) {
        if (!allowedProvider()) {
            return@withContext SyncStatus(SyncState.BLOCKED, "Sync geblokkeerd door Privacy-pauze of lokaal-modus")
        }
        val rawUri = uriProvider().trim()
        if (rawUri.isEmpty()) {
            return@withContext SyncStatus(SyncState.UNPAIRED, "Kies eerst een gedeeld sync-bestand (OneDrive, Dropbox, Syncthing).")
        }
        try {
            val uri = Uri.parse(rawUri)
            val passphrase = passphraseProvider()
            context.contentResolver.openInputStream(uri)?.use { stream ->
                val text = stream.readBytes().toString(Charsets.UTF_8)
                if (text.isNotBlank()) {
                    store.importJson(SyncCryptoEnvelope.decodePayload(text, passphrase))
                }
            }
            val payload = SyncCryptoEnvelope.encodePayload(store.exportJson(), passphrase)
            context.contentResolver.openOutputStream(uri, "wt")?.use { stream ->
                stream.write(payload.toByteArray(Charsets.UTF_8))
                stream.flush()
            } ?: return@withContext SyncStatus(SyncState.ERROR, "Geen schrijftoegang tot gekozen sync-bestand.")
            SyncStatus(
                SyncState.IDLE,
                if (passphrase.isNotBlank()) "Bestand gesynchroniseerd (E2E)" else "Bestand gesynchroniseerd",
                lastSyncAt = System.currentTimeMillis(),
            )
        } catch (t: Throwable) {
            SyncStatus(SyncState.ERROR, LoftLog.sanitize(t.message ?: t.javaClass.simpleName))
        }
    }
}
