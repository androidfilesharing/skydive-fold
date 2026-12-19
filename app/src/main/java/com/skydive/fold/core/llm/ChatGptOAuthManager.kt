package com.skydive.fold.core.llm

import android.content.Context
import android.content.Intent
import android.content.SharedPreferences
import android.net.Uri
import android.util.Log
import com.skydive.fold.MainActivity
import com.skydive.fold.core.config.KeystoreSecretBox
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.longOrNull
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import java.io.IOException
import java.math.BigInteger
import java.net.InetAddress
import java.net.ServerSocket
import java.net.SocketTimeoutException
import java.net.URLDecoder
import java.net.URLEncoder
import java.security.KeyFactory
import java.security.MessageDigest
import java.security.SecureRandom
import java.security.Signature
import java.security.spec.RSAPublicKeySpec
import java.util.Base64
import java.util.UUID
import java.util.concurrent.TimeUnit

@Serializable
data class ChatGptCatalogModel(
    val id: String,
    val displayName: String,
    val supportedEfforts: List<String> = emptyList()
) {
    val isRealtimeModel: Boolean
        get() = id.startsWith("realtime/", ignoreCase = true) || id.contains("realtime", ignoreCase = true)

    fun preferredFastEffort(): String? {
        // Match Freedive's ultra-fast priority: `none` -> `minimal` -> `low` (~1.2s-2.8s per turn!)
        for (candidate in listOf("none", "minimal", "low")) {
            if (candidate in supportedEfforts) return candidate
        }
        return ChatGptOAuthManager.defaultFastEffortForSlug(id)
    }

    fun preferredDeepEffort(): String? {
        for (candidate in listOf("medium", "low", "high")) {
            if (candidate in supportedEfforts) return candidate
        }
        return if (ChatGptOAuthManager.defaultFastEffortForSlug(id) != null) "medium" else null
    }
}

data class ChatGptAccountState(
    val isSignedIn: Boolean = false,
    val isSigningIn: Boolean = false,
    val selectedModel: String = ChatGptOAuthManager.DEFAULT_CHATGPT_MODEL,
    val availableModels: List<ChatGptCatalogModel> = emptyList(),
    val statusMessage: String = "Belum terhubung ke akun ChatGPT",
    val isError: Boolean = false
)

data class LoopbackOAuthCode(
    val code: String,
    val issuedClientId: String?
)

/**
 * Official OpenAI Dynamic Agent OAuth 2.0 PKCE Manager (`chatgpt.tokens.use.direct`).
 * Lets users sign in directly with their existing ChatGPT Plus / Pro subscription in the browser
 * without separate OpenAI API billing, hardware-encrypting OAuth tokens via KeystoreSecretBox.
 */
class ChatGptOAuthManager(private val appContext: Context) {

    private val prefs: SharedPreferences =
        appContext.getSharedPreferences("skydive_chatgpt_oauth", Context.MODE_PRIVATE)
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val tokenMutex = Mutex()

    @Volatile
    private var activeSignInJob: Job? = null
    @Volatile
    private var activeLoopbackSocket: ServerSocket? = null

    private val _state = MutableStateFlow(loadInitialState())
    val state: StateFlow<ChatGptAccountState> = _state.asStateFlow()

    val hasValidAccountConfigured: Boolean
        get() = _state.value.isSignedIn

    private fun loadInitialState(): ChatGptAccountState {
        val rawAccess = prefs.getString(KEY_ACCESS_ENC, "").orEmpty()
        val rawRefresh = prefs.getString(KEY_REFRESH_ENC, "").orEmpty()
        val clientId = prefs.getString(KEY_CLIENT_ID, "").orEmpty()
        val access = KeystoreSecretBox.decryptOrNull(rawAccess).orEmpty()
        val refresh = KeystoreSecretBox.decryptOrNull(rawRefresh).orEmpty()
        val signedIn = clientId.isNotBlank() && (access.isNotBlank() || refresh.isNotBlank())
        val cachedModels = runCatching {
            val raw = prefs.getString(KEY_CACHED_MODELS, "").orEmpty()
            if (raw.isBlank()) emptyList()
            else LlmJsonParser.json.decodeFromString<List<ChatGptCatalogModel>>(raw)
        }.getOrDefault(emptyList())
        val savedModel = prefs.getString(KEY_SELECTED_MODEL, "").orEmpty()
            .ifBlank { selectBestDefaultChatGptModel(cachedModels) }

        return ChatGptAccountState(
            isSignedIn = signedIn,
            isSigningIn = false,
            selectedModel = savedModel,
            availableModels = cachedModels,
            statusMessage = if (signedIn) "Terhubung ke Akun ChatGPT · Siap digunakan" else "Masuk dengan akun langganan ChatGPT tanpa biaya API terpisah"
        )
    }

    fun startBrowserSignIn(
        activityOrContext: Context,
        forceNewAccount: Boolean = false,
        onAuthenticated: ((String) -> Unit)? = null
    ) {
        cancelPendingSignIn()
        activeSignInJob = scope.launch {
            var server: ServerSocket? = null
            try {
                server = ServerSocket(0, 4, InetAddress.getByName("127.0.0.1"))
                activeLoopbackSocket = server
                val callbackUrl = "http://127.0.0.1:${server.localPort}$CALLBACK_PATH"

                val verifier = randomBase64Url()
                val challenge = sha256Base64Url(verifier)
                val oauthState = randomBase64Url()
                val nonce = randomBase64Url()

                val knownClient = prefs.getString(KEY_CLIENT_ID, null)?.takeIf { it.isNotBlank() }
                val pendingClient = prefs.getString(KEY_PENDING_CLIENT_ID, null)?.takeIf { it.isNotBlank() }
                val existingClient = if (forceNewAccount) null else (pendingClient ?: knownClient)

                val hostUrn = prefs.getString(KEY_HOST_URN, null)?.takeIf { it.isNotBlank() }
                    ?: "urn:uuid:${UUID.randomUUID()}".also { prefs.edit().putString(KEY_HOST_URN, it).commit() }

                val authUrl = buildAuthorizeUrl(
                    callbackUrl = callbackUrl,
                    state = oauthState,
                    codeChallenge = challenge,
                    nonce = nonce,
                    existingClientId = existingClient,
                    hostUrn = hostUrn
                )

                _state.update {
                    it.copy(
                        isSigningIn = true,
                        isError = false,
                        statusMessage = "Menunggu login ChatGPT di browser..."
                    )
                }

                withContext(Dispatchers.Main) {
                    val browserIntent = Intent(Intent.ACTION_VIEW, Uri.parse(authUrl)).apply {
                        addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                    }
                    activityOrContext.startActivity(browserIntent)
                }

                val codeResult = awaitLoopbackCallback(server, oauthState)
                if (codeResult == null) {
                    _state.update {
                        it.copy(
                            isSigningIn = false,
                            isError = true,
                            statusMessage = "Login ChatGPT dibatalkan atau tidak selesai."
                        )
                    }
                    return@launch
                }

                _state.update {
                    it.copy(statusMessage = "Memverifikasi token keamanan OpenAI...")
                }

                val resolvedClient = codeResult.issuedClientId?.takeIf { it.isNotBlank() } ?: existingClient
                require(!resolvedClient.isNullOrBlank() && resolvedClient != DYNAMIC_CLIENT_ID) {
                    "Client ID agen tidak valid dari OpenAI"
                }
                if (existingClient == null) {
                    prefs.edit().putString(KEY_PENDING_CLIENT_ID, resolvedClient).commit()
                }

                val tokenForm = encodeForm(
                    "grant_type" to "authorization_code",
                    "code" to codeResult.code,
                    "code_verifier" to verifier,
                    "client_id" to resolvedClient,
                    "redirect_uri" to callbackUrl,
                    "resource" to RESOURCE
                )
                val tokenReplyJson = postFormUrlEncoded(TOKEN_URL, tokenForm)
                val jwksJson = getJsonString(JWKS_URL)

                val idToken = tokenReplyJson["id_token"]?.jsonPrimitive?.contentOrNull.orEmpty()
                val subjectHash = verifyOpenAiIdTokenRs256(
                    jwt = idToken,
                    jwksRoot = jwksJson,
                    expectedClientId = resolvedClient,
                    expectedNonce = nonce
                )
                val prevSubject = prefs.getString(KEY_SUBJECT_HASH, null)
                if (knownClient == resolvedClient && !prevSubject.isNullOrBlank()) {
                    require(prevSubject == subjectHash) { "Identitas akun berubah; silakan login ulang." }
                }

                saveTokenReply(
                    clientId = resolvedClient,
                    subjectHash = subjectHash,
                    reply = tokenReplyJson,
                    previousRefresh = ""
                )

                // Immediately bring Skydive Fold back to focus for a magical 1-tap return!
                runCatching {
                    val returnIntent = Intent(appContext, MainActivity::class.java).apply {
                        addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_CLEAR_TOP)
                    }
                    appContext.startActivity(returnIntent)
                }

                // Fetch available models from ChatGPT plan catalog!
                val models = runCatching { fetchAvailableModels() }.getOrDefault(emptyList())
                val bestModel = selectBestDefaultChatGptModel(models)
                prefs.edit().putString(KEY_SELECTED_MODEL, bestModel).apply()

                _state.update {
                    it.copy(
                        isSignedIn = true,
                        isSigningIn = false,
                        isError = false,
                        selectedModel = bestModel,
                        availableModels = models,
                        statusMessage = "Terhubung ke ChatGPT ($bestModel)!"
                    )
                }
                onAuthenticated?.invoke(bestModel)
            } catch (e: PlanScopeMissingException) {
                Log.w(TAG, "ChatGPT plan scope missing: ${e.message}")
                _state.update {
                    it.copy(
                        isSigningIn = false,
                        isError = true,
                        statusMessage = "Akun ChatGPT ini belum mengizinkan akses langsung agen (butuh paket ChatGPT yang mendukung)."
                    )
                }
            } catch (e: SocketTimeoutException) {
                _state.update {
                    it.copy(
                        isSigningIn = false,
                        isError = true,
                        statusMessage = "Waktu tunggu login habis (2,5 menit). Ketuk untuk coba lagi."
                    )
                }
            } catch (t: Throwable) {
                Log.e(TAG, "ChatGPT OAuth sign-in error: ${t.message}", t)
                _state.update {
                    it.copy(
                        isSigningIn = false,
                        isError = true,
                        statusMessage = "Gagal login ChatGPT: ${t.message?.take(110) ?: "Kesalahan jaringan"}"
                    )
                }
            } finally {
                runCatching { server?.close() }
                if (activeLoopbackSocket === server) activeLoopbackSocket = null
            }
        }
    }

    fun cancelPendingSignIn() {
        runCatching { activeLoopbackSocket?.close() }
        activeLoopbackSocket = null
        activeSignInJob?.cancel()
        activeSignInJob = null
        if (_state.value.isSigningIn) {
            _state.update {
                it.copy(
                    isSigningIn = false,
                    statusMessage = if (it.isSignedIn) "Terhubung ke Akun ChatGPT" else "Login dibatalkan"
                )
            }
        }
    }

    fun setSelectedModel(modelSlug: String) {
        val clean = modelSlug.trim()
        if (clean.isBlank()) return
        prefs.edit().putString(KEY_SELECTED_MODEL, clean).apply()
        _state.update { it.copy(selectedModel = clean) }
    }

    fun findCatalogModel(slug: String): ChatGptCatalogModel? {
        return _state.value.availableModels.firstOrNull { it.id.equals(slug.trim(), ignoreCase = true) }
    }

    /**
     * Returns a valid OAuth Bearer access token, transparently refreshing via refresh_token when within 45s of expiry.
     */
    suspend fun getValidBearerToken(): String = tokenMutex.withLock {
        val clientId = prefs.getString(KEY_CLIENT_ID, "").orEmpty()
        val rawAccess = prefs.getString(KEY_ACCESS_ENC, "").orEmpty()
        val rawRefresh = prefs.getString(KEY_REFRESH_ENC, "").orEmpty()
        val expiresAt = prefs.getLong(KEY_EXPIRES_EPOCH_SEC, 0L)

        val currentAccess = KeystoreSecretBox.decryptOrNull(rawAccess).orEmpty()
        val currentRefresh = KeystoreSecretBox.decryptOrNull(rawRefresh).orEmpty()
        if (clientId.isBlank() || (currentAccess.isBlank() && currentRefresh.isBlank())) {
            throw IOException("Belum login ke Akun ChatGPT. Buka tab Setelan -> Login dengan ChatGPT.")
        }

        val nowSec = System.currentTimeMillis() / 1000L
        if (currentAccess.isNotBlank() && nowSec + 45L < expiresAt) {
            return@withLock currentAccess
        }

        if (currentRefresh.isBlank()) {
            clearStoredTokensOnly()
            throw IOException("Sesi ChatGPT kedaluwarsa. Silakan login ulang di tab Setelan.")
        }

        val form = encodeForm(
            "grant_type" to "refresh_token",
            "refresh_token" to currentRefresh,
            "client_id" to clientId,
            "resource" to RESOURCE
        )
        val refreshedJson = try {
            postFormUrlEncoded(TOKEN_URL, form)
        } catch (e: IOException) {
            val msg = e.message.orEmpty()
            if (msg.contains("invalid_grant") || msg.contains("refresh_token_expired") || msg.contains("HTTP 401")) {
                clearStoredTokensOnly()
            }
            throw e
        }
        val subjectHash = prefs.getString(KEY_SUBJECT_HASH, "").orEmpty()
        val newAccess = saveTokenReply(
            clientId = clientId,
            subjectHash = subjectHash,
            reply = refreshedJson,
            previousRefresh = currentRefresh
        )
        return@withLock newAccess
    }

    suspend fun fetchAvailableModels(): List<ChatGptCatalogModel> = withContext(Dispatchers.IO) {
        val bearer = getValidBearerToken()
        val req = Request.Builder()
            .url("$RESOURCE/models")
            .get()
            .header("Accept", "application/json")
            .header("Authorization", "Bearer $bearer")
            .build()
        SkydiveHttpClient.shared.newCall(req).awaitResponse().use { resp ->
            val raw = resp.body?.string().orEmpty()
            if (!resp.isSuccessful) {
                throw IOException("Gagal memuat daftar model ChatGPT (${resp.code})")
            }
            val parsed = parseChatGptModelCatalog(raw)
            if (parsed.isNotEmpty()) {
                runCatching {
                    prefs.edit().putString(KEY_CACHED_MODELS, LlmJsonParser.json.encodeToString(parsed)).apply()
                }
                _state.update { cur ->
                    val chosen = if (cur.selectedModel.isBlank() || parsed.none { it.id == cur.selectedModel }) {
                        selectBestDefaultChatGptModel(parsed).also {
                            prefs.edit().putString(KEY_SELECTED_MODEL, it).apply()
                        }
                    } else cur.selectedModel
                    cur.copy(availableModels = parsed, selectedModel = chosen)
                }
            }
            parsed
        }
    }

    fun signOut() {
        cancelPendingSignIn()
        val clientId = prefs.getString(KEY_CLIENT_ID, "").orEmpty()
        val rawRefresh = prefs.getString(KEY_REFRESH_ENC, "").orEmpty()
        val refresh = KeystoreSecretBox.decryptOrNull(rawRefresh).orEmpty()
        clearStoredTokensOnly()
        if (clientId.isNotBlank() && refresh.isNotBlank()) {
            scope.launch {
                runCatching {
                    postFormUrlEncoded(
                        REVOKE_URL,
                        encodeForm(
                            "token" to refresh,
                            "token_type_hint" to "refresh_token",
                            "client_id" to clientId
                        )
                    )
                }
            }
        }
    }

    private fun clearStoredTokensOnly() {
        prefs.edit()
            .remove(KEY_ACCESS_ENC)
            .remove(KEY_REFRESH_ENC)
            .remove(KEY_EXPIRES_EPOCH_SEC)
            .apply()
        _state.update {
            it.copy(
                isSignedIn = false,
                isSigningIn = false,
                isError = false,
                statusMessage = "Telah keluar dari akun ChatGPT"
            )
        }
    }

    private fun saveTokenReply(
        clientId: String,
        subjectHash: String,
        reply: JsonObject,
        previousRefresh: String
    ): String {
        val scopeStr = reply["scope"]?.jsonPrimitive?.contentOrNull.orEmpty()
        if (PLAN_SCOPE !in scopeStr.split(' ')) {
            throw PlanScopeMissingException("Scope $PLAN_SCOPE tidak diberikan")
        }
        val tokenType = reply["token_type"]?.jsonPrimitive?.contentOrNull.orEmpty()
        require(tokenType.equals("Bearer", ignoreCase = true)) { "Tipe token bukan Bearer" }
        val access = reply["access_token"]?.jsonPrimitive?.contentOrNull.orEmpty()
        require(access.isNotBlank()) { "access_token kosong" }
        val refresh = reply["refresh_token"]?.jsonPrimitive?.contentOrNull?.takeIf { it.isNotBlank() } ?: previousRefresh
        val lifetimeSec = (reply["expires_in"]?.jsonPrimitive?.longOrNull ?: 3600L).coerceIn(60L, 86400L)
        val expiresEpoch = (System.currentTimeMillis() / 1000L) + lifetimeSec

        val encAccess = KeystoreSecretBox.encrypt(access)
        val encRefresh = if (refresh.isNotBlank()) KeystoreSecretBox.encrypt(refresh) else ""

        prefs.edit()
            .remove(KEY_PENDING_CLIENT_ID)
            .putString(KEY_CLIENT_ID, clientId)
            .putString(KEY_SUBJECT_HASH, subjectHash)
            .putString(KEY_ACCESS_ENC, encAccess)
            .putString(KEY_REFRESH_ENC, encRefresh)
            .putLong(KEY_EXPIRES_EPOCH_SEC, expiresEpoch)
            .commit()

        return access
    }

    private fun awaitLoopbackCallback(server: ServerSocket, expectedState: String): LoopbackOAuthCode? {
        val deadlineNs = System.nanoTime() + TimeUnit.SECONDS.toNanos(150)
        while (!server.isClosed) {
            val remainingMs = TimeUnit.NANOSECONDS.toMillis(deadlineNs - System.nanoTime())
            if (remainingMs <= 0L) throw SocketTimeoutException()
            server.soTimeout = remainingMs.toInt()
            server.accept().use { peer ->
                peer.soTimeout = 2000
                val firstLine = try {
                    val input = peer.getInputStream().buffered()
                    val sb = StringBuilder()
                    while (sb.length < 8192) {
                        if (System.nanoTime() >= deadlineNs) throw SocketTimeoutException()
                        val b = input.read()
                        if (b == 13 || b == 10 || b == -1) break
                        if (b !in 32..126) return@use
                        sb.append(b.toChar())
                    }
                    sb.toString()
                } catch (_: IOException) {
                    return@use
                }

                val parsed = try {
                    parseLoopbackCallbackRequest(firstLine, expectedState)
                } catch (_: IllegalArgumentException) {
                    return@use
                }

                val htmlBody = buildSuccessHtmlPage(parsed != null).toByteArray(Charsets.UTF_8)
                val headers = "HTTP/1.1 200 OK\r\n" +
                    "Content-Type: text/html; charset=utf-8\r\n" +
                    "Cache-Control: no-store\r\n" +
                    "Referrer-Policy: no-referrer\r\n" +
                    "Connection: close\r\n" +
                    "Content-Length: ${htmlBody.size}\r\n\r\n"
                runCatching {
                    peer.getOutputStream().write(headers.toByteArray(Charsets.US_ASCII) + htmlBody)
                    peer.getOutputStream().flush()
                }
                return parsed
            }
        }
        return null
    }

    private suspend fun postFormUrlEncoded(url: String, encodedForm: String): JsonObject = withContext(Dispatchers.IO) {
        val req = Request.Builder()
            .url(url)
            .header("Accept", "application/json")
            .post(encodedForm.toRequestBody("application/x-www-form-urlencoded".toMediaType()))
            .build()
        val strictHttp = SkydiveHttpClient.shared.newBuilder()
            .followRedirects(false)
            .followSslRedirects(false)
            .connectTimeout(10, TimeUnit.SECONDS)
            .readTimeout(15, TimeUnit.SECONDS)
            .build()
        strictHttp.newCall(req).awaitResponse().use { resp ->
            val raw = resp.body?.string().orEmpty()
            if (!resp.isSuccessful) {
                throw IOException("OAuth HTTP ${resp.code}: ${raw.take(220)}")
            }
            LlmJsonParser.json.parseToJsonElement(raw).jsonObject
        }
    }

    private suspend fun getJsonString(url: String): JsonObject = withContext(Dispatchers.IO) {
        val req = Request.Builder()
            .url(url)
            .header("Accept", "application/json")
            .get()
            .build()
        SkydiveHttpClient.shared.newCall(req).awaitResponse().use { resp ->
            val raw = resp.body?.string().orEmpty()
            if (!resp.isSuccessful) throw IOException("JWKS HTTP ${resp.code}")
            LlmJsonParser.json.parseToJsonElement(raw).jsonObject
        }
    }

    class PlanScopeMissingException(msg: String) : RuntimeException(msg)

    companion object {
        private const val TAG = "SkydiveChatGptOAuth"
        const val ISSUER = "https://auth.openai.com"
        const val AUTHORIZE_URL = "$ISSUER/api/accounts/authorize"
        const val TOKEN_URL = "$ISSUER/api/accounts/oauth/token"
        const val REVOKE_URL = "$ISSUER/api/accounts/oauth/revoke"
        const val JWKS_URL = "$ISSUER/.well-known/jwks.json"
        const val RESOURCE = "https://api.openai.com/v1"
        const val PLAN_SCOPE = "chatgpt.tokens.use.direct"
        const val DYNAMIC_CLIENT_ID = "dynamic_agent_client"
        const val CALLBACK_PATH = "/auth/callback"
        const val DEFAULT_CHATGPT_MODEL = "gpt-6.2-sol"

        private const val KEY_CLIENT_ID = "client_id"
        private const val KEY_PENDING_CLIENT_ID = "pending_client_id"
        private const val KEY_SUBJECT_HASH = "subject_hash"
        private const val KEY_HOST_URN = "host_urn"
        private const val KEY_ACCESS_ENC = "access_token_enc"
        private const val KEY_REFRESH_ENC = "refresh_token_enc"
        private const val KEY_EXPIRES_EPOCH_SEC = "expires_epoch_sec"
        private const val KEY_SELECTED_MODEL = "selected_model"
        private const val KEY_CACHED_MODELS = "cached_models_json"

        fun base64UrlNoPad(bytes: ByteArray): String =
            Base64.getUrlEncoder().withoutPadding().encodeToString(bytes)

        fun randomBase64Url(): String =
            base64UrlNoPad(ByteArray(32).also { SecureRandom().nextBytes(it) })

        fun sha256Base64Url(value: String): String =
            base64UrlNoPad(MessageDigest.getInstance("SHA-256").digest(value.toByteArray(Charsets.UTF_8)))

        fun encodeForm(vararg params: Pair<String, String>): String =
            params.joinToString("&") { (k, v) -> "$k=${URLEncoder.encode(v, "UTF-8")}" }

        fun buildAuthorizeUrl(
            callbackUrl: String,
            state: String,
            codeChallenge: String,
            nonce: String,
            existingClientId: String?,
            hostUrn: String
        ): String {
            val baseParams = encodeForm(
                "state" to state,
                "code_challenge" to codeChallenge,
                "code_challenge_method" to "S256",
                "response_type" to "code",
                "redirect_uri" to callbackUrl,
                "nonce" to nonce,
                "scope" to "openid profile email offline_access resource.invoke $PLAN_SCOPE",
                "client_id" to (existingClientId ?: DYNAMIC_CLIENT_ID),
                "resource" to RESOURCE,
                "ext_agent_host_id" to hostUrn
            )
            val hint = if (existingClientId == null) "&agent_name_hint=Skydive%20Fold" else ""
            return "$AUTHORIZE_URL?$baseParams$hint"
        }

        /**
         * Strictly validates the loopback GET request line (`GET /auth/callback?code=...&state=... HTTP/1.1`),
         * ensuring exact state match, no duplicate parameters, no fragments, and safe character ranges.
         */
        fun parseLoopbackCallbackRequest(requestLine: String, expectedState: String): LoopbackOAuthCode? {
            val path = requestLine.removePrefix("GET ").substringBefore(' ')
            require(
                requestLine == "GET $path HTTP/1.1" &&
                    path.substringBefore('?') == CALLBACK_PATH &&
                    '#' !in path &&
                    '?' in path
            ) { "Invalid OAuth callback HTTP request line" }

            val params = mutableMapOf<String, String>()
            for (pair in path.substringAfter('?').split('&')) {
                if (pair.isBlank()) continue
                val name = URLDecoder.decode(pair.substringBefore('='), "UTF-8")
                val value = URLDecoder.decode(pair.substringAfter('=', ""), "UTF-8")
                require(params.put(name, value) == null) { "Duplicate query param: $name" }
            }
            require(params["state"] == expectedState) { "OAuth state mismatch" }
            if ("error" in params) return null
            val code = requireNotNull(params["code"]) { "Missing authorization code" }
            require(code.length in 1..4096 && code.all { it in '!'..'~' }) { "Malformed code" }
            val issuedClient = params["client_id"]
            if (issuedClient != null) {
                require(issuedClient.matches(Regex("[A-Za-z0-9_-]{1,256}"))) { "Malformed client_id" }
            }
            return LoopbackOAuthCode(code = code, issuedClientId = issuedClient)
        }

        fun verifyOpenAiIdTokenRs256(
            jwt: String,
            jwksRoot: JsonObject,
            expectedClientId: String,
            expectedNonce: String,
            nowEpochSec: Long = System.currentTimeMillis() / 1000L
        ): String {
            val parts = jwt.split('.')
            require(parts.size == 3) { "Invalid JWT format" }
            val decoder = Base64.getUrlDecoder()
            val header = LlmJsonParser.json.parseToJsonElement(String(decoder.decode(parts[0]), Charsets.UTF_8)).jsonObject
            require(header["alg"]?.jsonPrimitive?.contentOrNull == "RS256") { "JWT alg must be RS256" }
            val kid = header["kid"]?.jsonPrimitive?.contentOrNull.orEmpty()
            require(kid.isNotBlank()) { "JWT missing kid" }

            val keys = jwksRoot["keys"]?.jsonArray ?: error("JWKS missing keys")
            val jwk = keys.map { it.jsonObject }.single { it["kid"]?.jsonPrimitive?.contentOrNull == kid }
            require(
                jwk["kty"]?.jsonPrimitive?.contentOrNull == "RSA" &&
                    (jwk["use"]?.jsonPrimitive?.contentOrNull ?: "sig") == "sig"
            ) { "Invalid JWK key type" }

            val modulus = BigInteger(1, decoder.decode(jwk["n"]!!.jsonPrimitive.content))
            val exponent = BigInteger(1, decoder.decode(jwk["e"]!!.jsonPrimitive.content))
            val pubKey = KeyFactory.getInstance("RSA").generatePublic(RSAPublicKeySpec(modulus, exponent))
            val sig = Signature.getInstance("SHA256withRSA")
            sig.initVerify(pubKey)
            sig.update("${parts[0]}.${parts[1]}".toByteArray(Charsets.US_ASCII))
            require(sig.verify(decoder.decode(parts[2]))) { "Invalid JWT RSA signature" }

            val claims = LlmJsonParser.json.parseToJsonElement(String(decoder.decode(parts[1]), Charsets.UTF_8)).jsonObject
            require(claims["iss"]?.jsonPrimitive?.contentOrNull == ISSUER) { "JWT issuer mismatch" }
            require(claims["nonce"]?.jsonPrimitive?.contentOrNull == expectedNonce) { "JWT nonce mismatch" }

            val audElement = claims["aud"] ?: error("JWT missing aud")
            if (audElement is JsonArray) {
                val audList = audElement.mapNotNull { it.jsonPrimitive.contentOrNull }
                require(expectedClientId in audList) { "JWT aud array mismatch" }
                if (audList.size > 1) {
                    require(claims["azp"]?.jsonPrimitive?.contentOrNull == expectedClientId) { "JWT azp mismatch" }
                }
            } else {
                require(audElement.jsonPrimitive.contentOrNull == expectedClientId) { "JWT aud mismatch" }
            }
            val azp = claims["azp"]?.jsonPrimitive?.contentOrNull
            require(azp == null || azp == expectedClientId) { "JWT azp invalid" }

            val exp = claims["exp"]?.jsonPrimitive?.longOrNull ?: 0L
            val nbf = claims["nbf"]?.jsonPrimitive?.longOrNull ?: 0L
            require(exp > nowEpochSec && nbf <= nowEpochSec + 30L) { "JWT expired or not yet valid" }

            val sub = claims["sub"]?.jsonPrimitive?.contentOrNull.orEmpty()
            require(sub.isNotBlank()) { "JWT missing sub" }
            return sha256Base64Url(sub)
        }

        fun parseChatGptModelCatalog(rawJson: String): List<ChatGptCatalogModel> {
            val root = LlmJsonParser.json.parseToJsonElement(rawJson).jsonObject
            val arr = (root["models"] ?: root["data"])?.jsonArray ?: return emptyList()
            return arr.take(512).mapNotNull { el ->
                val obj = el as? JsonObject ?: return@mapNotNull null
                val visibility = obj["visibility"]?.jsonPrimitive?.contentOrNull
                if (visibility != null && visibility != "list") return@mapNotNull null
                val slug = (obj["slug"] ?: obj["id"])?.jsonPrimitive?.contentOrNull?.trim().orEmpty()
                if (slug.isBlank()) return@mapNotNull null
                val display = obj["display_name"]?.jsonPrimitive?.contentOrNull?.trim()?.takeIf { it.isNotBlank() } ?: slug
                val efforts = obj["supported_reasoning_efforts"]?.jsonArray?.mapNotNull { item ->
                    if (item is JsonObject) item["effort"]?.jsonPrimitive?.contentOrNull
                    else item.jsonPrimitive.contentOrNull
                }.orEmpty()
                ChatGptCatalogModel(
                    id = slug,
                    displayName = display,
                    supportedEfforts = efforts
                )
            }.distinctBy { it.id }
        }

        fun selectBestDefaultChatGptModel(models: List<ChatGptCatalogModel>): String {
            if (models.isEmpty()) return DEFAULT_CHATGPT_MODEL
            val priorityPrefixes = listOf(
                "gpt-6.2-sol",
                "gpt-6.1-sol",
                "gpt-6.3-astra",
                "gpt-6.2-astra",
                "gpt-5.4",
                "gpt-5.2",
                "gpt-5.1",
                "gpt-5"
            )
            for (prefix in priorityPrefixes) {
                models.firstOrNull { it.id.equals(prefix, ignoreCase = true) || it.id.startsWith(prefix, ignoreCase = true) }
                    ?.let { return it.id }
            }
            return models.first().id
        }

        fun defaultFastEffortForSlug(model: String): String? {
            val clean = model.lowercase().trim()
                .removePrefix("realtime/")
                .replace(Regex("""-\d{4}-\d{2}-\d{2}$"""), "")
            return when (clean) {
                "gpt-5", "gpt-5-mini", "gpt-5-nano" -> "minimal"
                "gpt-5.1", "gpt-5.2", "gpt-5.4", "gpt-5.4-mini", "gpt-5.4-nano" -> "none"
                "gpt-6.1-sol", "gpt-6.2-sol", "gpt-6.2-astra", "gpt-6.3-astra" -> "low"
                else -> null
            }
        }

        private fun buildSuccessHtmlPage(ok: Boolean): String {
            val title = if (ok) "Sky Terhubung ke ChatGPT!" else "Login Dibatalkan"
            val subtitle = if (ok) {
                "Otak ChatGPT kamu sudah aktif di Skydive Fold. Kamu bisa kembali ke aplikasi sekarang."
            } else {
                "Tidak ada perubahan akun yang disimpan. Kamu bisa menutup halaman ini."
            }
            return """
                <!doctype html>
                <html><head><meta charset="utf-8"><meta name="viewport" content="width=device-width,initial-scale=1">
                <title>$title</title>
                <style>
                body{margin:0;min-height:100vh;display:flex;align-items:center;justify-content:center;background:#222136;color:#FFFDF9;font-family:system-ui,-apple-system,sans-serif;padding:24px;box-sizing:border-box}
                .card{max-width:380px;background:#32304A;border:1px solid #575474;border-radius:28px;padding:28px;text-align:center;box-shadow:0 16px 40px rgba(0,0,0,.28)}
                .orb{font-size:46px;margin-bottom:12px}
                h1{font-size:21px;margin:0 0 10px;color:#E9E2FF}
                p{font-size:15px;line-height:1.5;margin:0;color:#CFCDDF}
                </style></head>
                <body><div class="card"><div class="orb">${if (ok) "☁️✨" else "☁️"}</div><h1>$title</h1><p>$subtitle</p></div></body></html>
            """.trimIndent()
        }
    }
}
