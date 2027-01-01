package io.frigview.app

import android.annotation.SuppressLint
import android.content.Context
import coil.ImageLoader
import coil.disk.DiskCache
import coil.memory.MemoryCache
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.*
import okhttp3.*
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.RequestBody.Companion.toRequestBody
import okio.BufferedSink
import java.io.File
import java.io.FileInputStream
import java.io.IOException
import java.net.InetSocketAddress
import java.net.Socket
import java.net.URLEncoder
import java.security.GeneralSecurityException
import java.security.KeyStore
import java.security.MessageDigest
import java.security.SecureRandom
import java.security.cert.CertificateException
import java.security.cert.X509Certificate
import java.text.SimpleDateFormat
import java.util.Locale
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.TimeUnit
import javax.net.ssl.KeyManager
import javax.net.ssl.KeyManagerFactory
import javax.net.ssl.SSLContext
import javax.net.ssl.SSLEngine
import javax.net.ssl.SSLPeerUnverifiedException
import javax.net.ssl.SSLSocket
import javax.net.ssl.TrustManager
import javax.net.ssl.TrustManagerFactory
import javax.net.ssl.X509ExtendedTrustManager
import javax.net.ssl.X509TrustManager

private const val BAD_CERT = "This server's certificate isn't one this phone knows. Press Test in Settings to look at it"

/** The certificate a server showed, for the user to compare and accept. [endpoint] is "host:port". */
data class ServerCert(val endpoint: String, val fingerprint: String, val subject: String, val expires: String)

/** The server's certificate isn't one this phone trusts. The user can look at it and accept it. */
class CertificateNotTrusted(val url: String) : Exception(BAD_CERT)

private fun JsonElement?.obj(): JsonObject? = this as? JsonObject
private fun JsonElement?.arr(): JsonArray? = this as? JsonArray
private fun JsonElement?.prim(): JsonPrimitive? = this as? JsonPrimitive
private fun JsonElement?.text(): String? = prim()?.contentOrNull
private fun JsonArray?.texts(): List<String> = orEmpty().mapNotNull { it.text() }

/** The request went out but no answer came back, so it may or may not have worked. */
class OutcomeUnknown : Exception("No answer from Home Assistant. It may still have happened, so check before trying again")

private const val NEEDS_HTTPS = "Use https:// for this address, so your login can't be read on the way"

private const val HTTP_NOT_ALLOWED = "This server only answers without encryption (http). To send your login that way inside your home network, turn on Allow unencrypted logins"

fun certFingerprint(cert: X509Certificate): String =
    MessageDigest.getInstance("SHA-256").digest(cert.encoded).joinToString(":") { "%02X".format(it) }

fun isCertificateProblem(e: Throwable): Boolean =
    generateSequence(e) { it.cause }.take(8).any { it is GeneralSecurityException || it is SSLPeerUnverifiedException }

/** The address behind a certificate problem. A host can run several things, so its usual [port] comes first. */
private fun likeliest(urls: List<String>, port: Int): String? = urls.firstOrNull { it.toHttpUrlOrNull()?.port == port } ?: urls.firstOrNull()

/** OkHttp answers a header it can't send with an exception that crashes the app and quotes the value. */
private fun Request.Builder.addHeaders(headers: List<CustomHeader>) {
    for (h in headers) {
        headerProblem(h)?.let { throw IOException(it) }
        if (h.key.isNotBlank() && h.value.isNotBlank()) header(h.key.trim(), h.value.trim())
    }
}

object NetworkClients {
    /** What a login belongs to. Change any of it and the old cookies no longer count. */
    private data class SessionKey(val siteId: String, val baseUrl: String, val externalUrl: String, val username: String, val password: String)

    private data class ClientKey(val site: SiteConfig, val kind: String)

    /** One site's cookies, kept by the usual rules on domain, path, expiry and https. */
    internal class SiteCookies : CookieJar {
        private val cookies = mutableListOf<Cookie>()

        @Synchronized
        override fun saveFromResponse(url: HttpUrl, cookies: List<Cookie>) {
            for (c in cookies) {
                this.cookies.removeAll { it.name == c.name && it.domain == c.domain && it.path == c.path }
                this.cookies += c
            }
        }

        @Synchronized
        override fun loadForRequest(url: HttpUrl): List<Cookie> {
            cookies.removeAll { it.expiresAt < System.currentTimeMillis() }
            return cookies.filter { it.matches(url) }
        }
    }

    /** Trusts what the phone trusts, plus the exact certificates the user accepted for this site. */
    @SuppressLint("CustomX509TrustManager")
    private class PinnedTrust(private val system: X509TrustManager, private val accepted: Set<String>) : X509ExtendedTrustManager() {
        /** Certificates that passed the phone's own checks. These still need the right host name. */
        val passedSystem: MutableSet<String> = ConcurrentHashMap.newKeySet()

        private fun check(chain: Array<out X509Certificate>, bySystem: () -> Unit) {
            val print = certFingerprint(chain[0])
            try {
                bySystem()
                passedSystem += print
            } catch (e: CertificateException) {
                if (print !in accepted) throw e
            }
        }

        private val extended get() = system as? X509ExtendedTrustManager
        override fun checkServerTrusted(chain: Array<out X509Certificate>, authType: String) =
            check(chain) { system.checkServerTrusted(chain, authType) }
        override fun checkServerTrusted(chain: Array<out X509Certificate>, authType: String, socket: Socket) =
            check(chain) { extended?.checkServerTrusted(chain, authType, socket) ?: system.checkServerTrusted(chain, authType) }
        override fun checkServerTrusted(chain: Array<out X509Certificate>, authType: String, engine: SSLEngine) =
            check(chain) { extended?.checkServerTrusted(chain, authType, engine) ?: system.checkServerTrusted(chain, authType) }
        override fun checkClientTrusted(chain: Array<out X509Certificate>, authType: String) = system.checkClientTrusted(chain, authType)
        override fun checkClientTrusted(chain: Array<out X509Certificate>, authType: String, socket: Socket) = system.checkClientTrusted(chain, authType)
        override fun checkClientTrusted(chain: Array<out X509Certificate>, authType: String, engine: SSLEngine) = system.checkClientTrusted(chain, authType)
        override fun getAcceptedIssuers(): Array<X509Certificate> = system.acceptedIssuers
    }

    private val sitesById = ConcurrentHashMap<String, SiteConfig>()
    private val sessions = ConcurrentHashMap<SessionKey, SiteCookies>()
    private val clientCache = ConcurrentHashMap<ClientKey, OkHttpClient>()

    private fun sessionKey(site: SiteConfig) = SessionKey(site.id, site.baseUrl, site.externalUrl, site.username, site.password)

    internal fun cookiesFor(site: SiteConfig): SiteCookies = sessions.getOrPut(sessionKey(site)) { SiteCookies() }

    private val defaultTrustManager: X509TrustManager by lazy {
        val tmf = TrustManagerFactory.getInstance(TrustManagerFactory.getDefaultAlgorithm()).apply {
            init(null as KeyStore?)
        }
        tmf.trustManagers.filterIsInstance<X509TrustManager>().first()
    }

    fun syncSiteConfigs(sites: List<SiteConfig>) {
        sitesById.clear()
        sites.associateByTo(sitesById) { it.id }
        sessions.keys.retainAll(sites.map(::sessionKey).toSet())
        clientCache.clear()
        FrigateApi.clearResolvedHosts()
        HomeAssistantApi.clearResolvedHosts()
    }

    private fun loadKeyManagers(certPath: String, password: String): Array<KeyManager>? {
        if (certPath.isBlank()) return null
        val file = File(certPath)
        if (!file.exists()) return null
        return runCatching {
            val ks = KeyStore.getInstance("PKCS12")
            FileInputStream(file).use { fis ->
                ks.load(fis, password.toCharArray())
            }
            val kmf = KeyManagerFactory.getInstance(KeyManagerFactory.getDefaultAlgorithm())
            kmf.init(ks, password.toCharArray())
            kmf.keyManagers
        }.getOrNull()
    }

    fun inspectClientCert(certPath: String, password: String): Result<String> = runCatching {
        val file = File(certPath)
        if (!file.exists()) error("Certificate file not found")
        val ks = KeyStore.getInstance("PKCS12")
        FileInputStream(file).use { fis -> ks.load(fis, password.toCharArray()) }
        val alias = ks.aliases().toList().firstOrNull { ks.isKeyEntry(it) }
            ?: ks.aliases().toList().firstOrNull()
            ?: error("No certificate entry in PKCS#12 file")
        val cert = ks.getCertificate(alias) as? X509Certificate ?: error("Not an X.509 certificate")
        val subject = cert.subjectX500Principal.name
        val cn = subject.split(',').firstOrNull { it.trim().startsWith("CN=", ignoreCase = true) }?.trim() ?: alias
        val exp = SimpleDateFormat("yyyy-MM-dd", Locale.US).format(cert.notAfter)
        "✓ $cn · exp $exp"
    }

    /**
     * Single shared OkHttp core (shared Dispatcher thread pool + shared ConnectionPool)
     * so per-site mTLS/header clients multiplex sockets & reuse threads instead of spawning
     * a brand-new thread pool and connection pool per Frigate/HA site.
     */
    private val sharedDispatcher = Dispatcher().apply {
        maxRequests = 96
        maxRequestsPerHost = 32
    }
    private val sharedConnectionPool = ConnectionPool(16, 2, TimeUnit.MINUTES)
    private val baseOkHttp: OkHttpClient by lazy {
        OkHttpClient.Builder()
            .dispatcher(sharedDispatcher)
            .connectionPool(sharedConnectionPool)
            // Followed by hand in [Logins], which knows which addresses may see a login.
            .followRedirects(false)
            .followSslRedirects(false)
            .connectTimeout(6, TimeUnit.SECONDS)
            .writeTimeout(6, TimeUnit.SECONDS)
            .build()
    }

    /**
     * Adds a site's logins, but only on requests to the site's own addresses. Redirects are followed
     * between those addresses and nowhere else, so no other server ever gets to see a login.
     */
    private class Logins(private val site: SiteConfig, private val origins: List<HttpUrl>, private val cookies: SiteCookies?) : Interceptor {
        override fun intercept(chain: Interceptor.Chain): Response {
            var request = chain.request()
            repeat(5) {
                if (origins.none { it.sameOrigin(request.url) } || !allowed(request.url)) {
                    throw IOException("Not one of ${site.name}'s addresses")
                }
                val response = chain.proceed(if (cookies == null) request else withFrigateLogin(request, cookies))
                val next = nextStop(request, response) ?: return response
                response.close()
                request = request.newBuilder().url(next).build()
            }
            throw IOException("Redirected too many times")
        }

        private fun allowed(url: HttpUrl) = (cookies != null && !site.hasFrigateLogin()) || site.mayLogInTo(url)

        private fun nextStop(request: Request, response: Response): HttpUrl? {
            if (response.code !in setOf(301, 302, 303, 307, 308) || request.method !in setOf("GET", "HEAD")) return null
            val next = response.header("Location")?.let(request.url::resolve) ?: return null
            if (request.isHttps && !next.isHttps) return null
            return next.takeIf { origins.any { o -> o.sameOrigin(it) } }
        }

        private fun withFrigateLogin(orig: Request, cookies: SiteCookies): Request {
            val rb = orig.newBuilder()
            rb.addHeaders(site.customHeaders)
            var hasExplicitAuth = rb.build().header("Authorization") != null
            if (!hasExplicitAuth && site.proxyBasicUser.isNotBlank()) {
                rb.header("Authorization", Credentials.basic(site.proxyBasicUser.trim(), site.proxyBasicPass))
                hasExplicitAuth = true
            }
            if (!hasExplicitAuth) {
                cookies.loadForRequest(orig.url).firstOrNull { it.name == "frigate_token" && it.value.isNotBlank() }
                    ?.let { rb.header("Authorization", "Bearer ${it.value}") }
            }
            return rb.build()
        }
    }

    private fun OkHttpClient.Builder.trustFor(site: SiteConfig?): OkHttpClient.Builder {
        val keyManagers = site?.let { loadKeyManagers(it.clientCertPath, it.clientCertPassword) }
        val pins = site?.trustedCerts.orEmpty()
        val pinned = if (pins.isEmpty()) null else PinnedTrust(defaultTrustManager, pins.values.toSet())
        val tm: X509TrustManager = pinned ?: defaultTrustManager
        val ssl = SSLContext.getInstance("TLS").apply {
            init(keyManagers, arrayOf<TrustManager>(tm), SecureRandom())
        }
        sslSocketFactory(ssl.socketFactory, tm)
        if (pinned != null) {
            val byName = baseOkHttp.hostnameVerifier
            // An accepted certificate counts for the one address it was accepted for.
            hostnameVerifier { host, session ->
                val print = (session.peerCertificates.firstOrNull() as? X509Certificate)?.let(::certFingerprint)
                print != null && (pins["$host:${session.peerPort}"] == print || (print in pinned.passedSystem && byName.verify(host, session)))
            }
        }
        return this
    }

    private fun buildClient(site: SiteConfig, streaming: Boolean, origins: List<String>, cookies: SiteCookies?): OkHttpClient =
        baseOkHttp.newBuilder()
            .trustFor(site)
            .cookieJar(cookies ?: CookieJar.NO_COOKIES)
            .addInterceptor(Logins(site, origins.mapNotNull { it.toHttpUrlOrNull() }, cookies))
            // Zero ping overhead on REST clients; 45s keepalive on streaming/WS clients (3x fewer radio wakeups than 15s).
            .pingInterval(if (streaming) 45L else 0L, TimeUnit.SECONDS)
            .readTimeout(if (streaming) 0L else 12L, TimeUnit.SECONDS)
            .build()

    fun clientFor(site: SiteConfig, streaming: Boolean = false): OkHttpClient =
        clientCache.getOrPut(ClientKey(site, if (streaming) "stream" else "rest")) {
            buildClient(site, streaming, FrigateApi.candidates(site), cookiesFor(site))
        }

    /** Home Assistant gets its own client. It must never see Frigate's proxy headers, cookies or login. */
    fun haClientFor(site: SiteConfig): OkHttpClient =
        clientCache.getOrPut(ClientKey(site, "ha")) {
            buildClient(site, streaming = false, HomeAssistantApi.candidates(site), cookies = null)
        }

    /**
     * For finding out which address answers. It carries no login, cookie or header, whatever the site
     * has. A client certificate is shown if there is one: that proves who we are without giving
     * anything away that could be used again, and such servers don't answer without it.
     */
    fun probeClientFor(site: SiteConfig): OkHttpClient =
        clientCache.getOrPut(ClientKey(site, "probe")) {
            baseOkHttp.newBuilder()
                .trustFor(site)
                .connectTimeout(2200, TimeUnit.MILLISECONDS)
                .readTimeout(2500, TimeUnit.MILLISECONDS)
                .build()
        }

    /** True if something that could be the server answers at [url]. */
    fun answers(client: OkHttpClient, url: String): Boolean =
        client.newCall(Request.Builder().url(url).build()).execute().use {
            // Sign-in pages in front of a server redirect elsewhere. Over http it only means "use https".
            it.isSuccessful || it.code in setOf(401, 403, 407, 429) || (it.isRedirect && it.request.isHttps)
        }

    /** Reads the certificate at [url] without trusting it: the handshake is broken off before anything is sent. */
    suspend fun serverCertificate(url: String): Result<ServerCert> = withContext(Dispatchers.IO) {
        runCatching {
            val u = url.toHttpUrlOrNull()?.takeIf { it.isHttps } ?: error("Not an https address")
            var seen: X509Certificate? = null
            @SuppressLint("CustomX509TrustManager")
            val look = object : X509TrustManager {
                override fun checkClientTrusted(chain: Array<out X509Certificate>?, authType: String?) = throw CertificateException()
                override fun checkServerTrusted(chain: Array<out X509Certificate>?, authType: String?) {
                    seen = chain?.firstOrNull()
                    throw CertificateException("Only looking")
                }
                override fun getAcceptedIssuers(): Array<X509Certificate> = emptyArray()
            }
            val ssl = SSLContext.getInstance("TLS").apply { init(null, arrayOf<TrustManager>(look), SecureRandom()) }
            Socket().use { raw ->
                raw.connect(InetSocketAddress(u.host, u.port), 5000)
                raw.soTimeout = 5000
                runCatching { (ssl.socketFactory.createSocket(raw, u.host, u.port, true) as SSLSocket).startHandshake() }
            }
            val cert = seen ?: error("The server didn't show a certificate")
            ServerCert(
                endpoint = "${u.host}:${u.port}",
                fingerprint = certFingerprint(cert),
                subject = cert.subjectX500Principal.name,
                expires = SimpleDateFormat("yyyy-MM-dd", Locale.US).format(cert.notAfter),
            )
        }
    }

    /** Picture addresses name their site after a #, which is never sent. Two sites can share an address. */
    internal fun clientForImage(url: HttpUrl): OkHttpClient =
        url.fragment?.let { sitesById[it] }?.let { clientFor(it) } ?: baseOkHttp

    fun forImage(url: String, site: SiteConfig): String = "$url#${URLEncoder.encode(site.id, "UTF-8").replace("+", "%20")}"

    fun buildImageLoader(context: Context): ImageLoader =
        ImageLoader.Builder(context)
            .callFactory(Call.Factory { req -> clientForImage(req.url).newCall(req) })
            .memoryCache {
                MemoryCache.Builder(context)
                    .maxSizePercent(0.20)
                    .build()
            }
            .diskCache {
                DiskCache.Builder()
                    .directory(File(context.cacheDir, "coil_image_cache"))
                    .maxSizeBytes(64L * 1024L * 1024L)
                    .build()
            }
            .respectCacheHeaders(false)
            .crossfade(false)
            .build()
}

object FrigateApi {
    private val json = Json { ignoreUnknownKeys = true }
    private val jsonMedia = "application/json; charset=utf-8".toMediaType()
    // By site as well as address: two sites can use one server with different users.
    private val loggedInHosts = ConcurrentHashMap<Pair<Any, String>, Long>()
    private val resolvedBases = TtlCache<String, String>(ttlMs = 5 * 60_000L)
    private val refusedLogins = ConcurrentHashMap<Pair<Any, String>, Long>()
    private val problems = ConcurrentHashMap<String, SiteProblem>()
    private val badCerts = ConcurrentHashMap<String, String>()

    enum class SiteProblem { LOGIN, CERTIFICATE, UNENCRYPTED, NEEDS_HTTPS, ADDRESS }

    /** Why the last request failed, when it was something other than not getting through. */
    fun problemWith(siteId: String): SiteProblem? = problems[siteId]

    fun clearResolvedHosts() {
        resolvedBases.clear()
        loggedInHosts.clear()
        refusedLogins.clear()
        problems.clear()
        badCerts.clear()
        outdoorIds.clear()
    }

    private fun usable(site: SiteConfig, raw: String): List<String> =
        expandFrigateCandidates(raw).filter { !site.hasFrigateLogin() || it.toHttpUrlOrNull()?.let(site::mayLogInTo) == true }

    private fun localCandidates(site: SiteConfig): List<String> = usable(site, site.baseUrl)

    private fun externalCandidates(site: SiteConfig): List<String> = usable(site, site.externalUrl)

    /** Every address Frigate may be asked at, best first. */
    fun candidates(site: SiteConfig): List<String> = (localCandidates(site) + externalCandidates(site)).distinct()

    fun effectiveBase(site: SiteConfig): String {
        val candidates = candidates(site)
        val cached = resolvedBases.getEvenStale(site.id)
        if (cached != null && cached in candidates) return cached
        return candidates.firstOrNull().orEmpty()
    }

    fun isUsingExternalProxy(site: SiteConfig): Boolean {
        val ext = externalCandidates(site)
        return ext.isNotEmpty() && effectiveBase(site) in ext
    }

    /** Probes a list of candidate URLs in parallel, without any login, and returns the highest-priority reachable one. */
    private suspend fun probeFirstReachable(site: SiteConfig, candidates: List<String>): String? = coroutineScope {
        val client = NetworkClients.probeClientFor(site)
        val results = candidates.map { async(Dispatchers.IO) { runCatching { NetworkClients.answers(client, "$it/api/version") } } }.awaitAll()
        likeliest(candidates.filterIndexed { i, _ -> results[i].exceptionOrNull()?.let(::isCertificateProblem) == true }, 8971)
            ?.let { badCerts.putIfAbsent(site.id, it) }
        results.indexOfFirst { it.getOrDefault(false) }.let(candidates::getOrNull)
    }

    /** Says why none of a site's addresses can be used, when that is something the user can put right. */
    private suspend fun explainFailure(site: SiteConfig) {
        val typed = listOf(site.baseUrl, site.externalUrl)
        val blocked = typed.flatMap(::expandFrigateCandidates) - candidates(site).toSet()
        when {
            typed.any { addressProblem(it) != null } -> problems[site.id] = SiteProblem.ADDRESS
            badCerts.containsKey(site.id) -> problems[site.id] = SiteProblem.CERTIFICATE
            blocked.isEmpty() -> forgetHttpProblem(site.id)
            // Allowing http only ever helps inside the home network.
            blocked.none { isLanHost(it.toHttpUrlOrNull()?.host) } -> problems[site.id] = SiteProblem.NEEDS_HTTPS
            probeFirstReachable(site, blocked.filter { isLanHost(it.toHttpUrlOrNull()?.host) }) != null -> problems[site.id] = SiteProblem.UNENCRYPTED
            else -> forgetHttpProblem(site.id)
        }
    }

    private fun forgetHttpProblem(siteId: String) {
        problems.computeIfPresent(siteId) { _, p -> p.takeIf { it != SiteProblem.UNENCRYPTED && it != SiteProblem.NEEDS_HTTPS } }
    }

    /**
     * Automatically selects the fastest reachable base URL for a site and caches the decision
     * for 5 minutes (invalidated immediately on network transition or failover).
     * Supports full URLs (skips guessing) AND bare hostnames like `frigate.home` (probes usual
     * protocol/port suspects in parallel).
     */
    suspend fun resolveActiveBase(site: SiteConfig, force: Boolean = false): String = withContext(Dispatchers.IO) {
        val local = localCandidates(site)
        val ext = externalCandidates(site)
        val all = (local + ext).distinct()
        if (all.isEmpty()) {
            explainFailure(site)
            return@withContext ""
        }
        // Single explicit URL configured: skip all guessing! Unless http was ruled out: then it may be the one that works.
        if (all.size == 1 && listOf(site.baseUrl, site.externalUrl).flatMap(::expandFrigateCandidates).distinct().size == 1) {
            resolvedBases.put(site.id, all.first())
            return@withContext all.first()
        }
        if (!force) {
            val cached = resolvedBases.getIfFresh(site.id)
            if (cached != null && cached in all) return@withContext cached
        }
        badCerts.remove(site.id)
        val found = probeFirstReachable(site, local) ?: probeFirstReachable(site, ext)
        if (found == null) explainFailure(site)
        val chosen = found ?: all.first()
        resolvedBases.put(site.id, chosen)
        chosen
    }

    private fun base(site: SiteConfig): String = effectiveBase(site)

    suspend fun testConnection(site: SiteConfig): Result<String> = withContext(Dispatchers.IO) {
        if (!site.hasAnyUrl()) return@withContext Result.failure(IllegalStateException("Enter a Frigate hostname or URL first"))
        (listOf(site.baseUrl, site.externalUrl).firstNotNullOfOrNull(::addressProblem) ?: site.customHeaders.firstNotNullOfOrNull(::headerProblem))?.let {
            return@withContext Result.failure(IllegalStateException(it))
        }
        if (site.clientCertPath.isNotBlank()) {
            NetworkClients.inspectClientCert(site.clientCertPath, site.clientCertPassword).onFailure {
                return@withContext Result.failure(IllegalStateException("mTLS cert error: ${it.message}"))
            }
        }
        problems.remove(site.id)
        badCerts.remove(site.id)
        val activeUrl = resolveActiveBase(site, force = true)
        when (problems[site.id]) {
            SiteProblem.UNENCRYPTED -> return@withContext Result.failure(IllegalStateException(HTTP_NOT_ALLOWED))
            SiteProblem.CERTIFICATE -> return@withContext Result.failure(CertificateNotTrusted(badCerts[site.id] ?: activeUrl))
            else -> if (activeUrl.isBlank()) return@withContext Result.failure(IllegalStateException(NEEDS_HTTPS))
        }
        refusedLogins.clear()
        ensureLogin(site, force = true)
        val client = NetworkClients.clientFor(site)
        runCatching {
            val req = Request.Builder().url("$activeUrl/api/config").get().build()
            client.newCall(req).execute().use { resp ->
                if (!resp.isSuccessful) {
                    val hint = when (resp.code) {
                        401, 403 -> " (check custom headers / proxy auth / Frigate credentials)"
                        404 -> " (check reverse proxy base path)"
                        in 300..399 -> " (this address sends you somewhere else. Use the one it ends up at)"
                        else -> ""
                    }
                    error("HTTP ${resp.code}$hint")
                }
                val text = resp.body?.string().orEmpty()
                val root = runCatching { json.parseToJsonElement(text) }.getOrNull().obj() ?: error("That isn't a Frigate server")
                val camCount = root["cameras"].obj()?.size ?: 0
                val via = if (isUsingExternalProxy(site)) "External Proxy" else "Direct"
                val mtlsTag = if (site.clientCertPath.isNotBlank()) " + mTLS" else ""
                "Connected ($via$mtlsTag) at $activeUrl — $camCount cameras"
            }
        }.recoverCatching { throw if (isCertificateProblem(it)) CertificateNotTrusted(activeUrl) else it }
    }

    suspend fun ensureLogin(site: SiteConfig, force: Boolean = false): Boolean =
        withContext(Dispatchers.IO) {
            val b = base(site)
            if (b.isBlank() || site.username.isBlank()) return@withContext true
            val url = "$b/api/login"
            val login = NetworkClients.cookiesFor(site) to url
            val last = loggedInHosts[login] ?: 0L
            if (!force && System.currentTimeMillis() - last < 30 * 60_000L) return@withContext true
            // Repeating a wrong password every second can get the phone locked out.
            if (System.currentTimeMillis() - (refusedLogins[login] ?: 0L) < 30_000L) return@withContext false
            val payload = buildJsonObject {
                put("user", site.username)
                put("password", site.password)
            }.toString()
            runCatching {
                val req = Request.Builder().url(url).post(payload.toRequestBody(jsonMedia)).build()
                NetworkClients.clientFor(site).newCall(req).execute().use { resp ->
                    if (resp.isSuccessful) {
                        loggedInHosts[login] = System.currentTimeMillis()
                        refusedLogins.remove(login)
                        true
                    } else {
                        if (resp.code == 401) refusedLogins[login] = System.currentTimeMillis()
                        false
                    }
                }
            }.getOrDefault(false)
        }

    private suspend fun getText(site: SiteConfig, path: String): String? =
        get(site, path, NetworkClients.clientFor(site)) { it.string() }

    /** Accepts a path or a full URL on either of the site's addresses. */
    suspend fun fetchBytes(site: SiteConfig, path: String): ByteArray? =
        get(site, relativePath(site, path), NetworkClients.clientFor(site)) { it.bytes() }

    /** Streams a file to disk. Frigate can take a while to put a long clip together before it answers. */
    suspend fun download(site: SiteConfig, path: String, dest: File): Boolean {
        val client = NetworkClients.clientFor(site).newBuilder().readTimeout(3, TimeUnit.MINUTES).build()
        return get(site, relativePath(site, path), client) { body ->
            dest.outputStream().use { out -> body.byteStream().copyTo(out) }
            true
        } ?: false
    }

    private fun relativePath(site: SiteConfig, url: String): String =
        candidates(site)
            .firstOrNull { it.isNotBlank() && url.startsWith("$it/") }
            ?.let { url.removePrefix(it) } ?: url

    private suspend fun <T : Any> get(site: SiteConfig, path: String, client: OkHttpClient, read: (ResponseBody) -> T): T? =
        withContext(Dispatchers.IO) {
            if (!site.hasAnyUrl()) return@withContext null
            ensureLogin(site)
            fun callOn(baseUrl: String): Pair<Int, T?> {
                val req = Request.Builder().url("$baseUrl$path").get().build()
                return client.newCall(req).execute().use { r ->
                    if (r.code == 401) problems[site.id] = SiteProblem.LOGIN else problems.remove(site.id)
                    r.code to if (r.isSuccessful) r.body?.let(read) else null
                }
            }
            val currentBase = base(site)
            if (currentBase.isBlank()) {
                explainFailure(site)
                return@withContext null
            }
            val (code, body) = runCatching { callOn(currentBase) }.getOrElse {
                if (isCertificateProblem(it)) {
                    badCerts[site.id] = currentBase
                    problems[site.id] = SiteProblem.CERTIFICATE
                } else if (problems[site.id].let { p -> p != SiteProblem.UNENCRYPTED && p != SiteProblem.NEEDS_HTTPS }) problems.remove(site.id)
                0 to null
            }
            if (body != null) return@withContext body
            if (code == 401 && site.username.isNotBlank()) {
                ensureLogin(site, force = true)
                return@withContext runCatching { callOn(currentBase).second }.getOrNull()
            }
            // Try another address/candidate only when this one can't be reached. A 404 is a real answer.
            if (code != 0 && code !in 502..504) return@withContext null
            val remaining = candidates(site).filterNot { it == currentBase }
            if (remaining.isEmpty()) return@withContext null
            val alt = probeFirstReachable(site, remaining) ?: remaining.first()
            resolvedBases.put(site.id, alt)
            ensureLogin(site, force = true)
            runCatching { callOn(alt).second }.getOrNull()
        }

    /** Frigate's config with camera logins in it. Only Frigate admins get it. */
    suspend fun rawConfig(site: SiteConfig): String? = getText(site, "/api/config/raw")?.let { text ->
        // Newer versions wrap the file in a JSON string.
        runCatching { json.parseToJsonElement(text).jsonPrimitive.content }.getOrDefault(text)
    }

    suspend fun fetchCameras(site: SiteConfig): List<CameraInfo> {
        val text = getText(site, "/api/config") ?: return emptyList()
        val root = runCatching { json.parseToJsonElement(text).jsonObject }.getOrNull() ?: return emptyList()

        val camGroups = mutableMapOf<String, MutableList<String>>()
        val outsideFromFrigate = mutableSetOf<String>()
        root["camera_groups"].obj()?.forEach { (gName, gVal) ->
            val cams = gVal.obj()?.get("cameras").arr().texts()
            for (c in cams) {
                camGroups.getOrPut(c) { mutableListOf() }.add(gName)
                if (gName.contains("out", ignoreCase = true) || gName.contains("ext", ignoreCase = true)) {
                    outsideFromFrigate.add(c)
                }
            }
        }
        val outdoorSet = if (site.outdoorCameras.isNotEmpty()) site.outdoorCameras.toSet() else outsideFromFrigate

        val camerasObj = root["cameras"].obj() ?: return emptyList()
        val go2rtcNames = ((root["go2rtc"] as? JsonObject)?.get("streams") as? JsonObject)?.keys?.takeIf { it.isNotEmpty() }
            ?: getText(site, "/api/go2rtc/streams")?.let { t -> runCatching { json.parseToJsonElement(t).jsonObject.keys }.getOrNull() }
            ?: emptySet()
        val sources = ((root["go2rtc"] as? JsonObject)?.get("streams") as? JsonObject).orEmpty().mapValues { (_, v) ->
            (if (v is JsonArray) v else listOf(v)).mapNotNull { (it as? JsonPrimitive)?.contentOrNull }
        }
        val list = mutableListOf<CameraInfo>()
        for ((camId, camVal) in camerasObj) {
            val obj = camVal.obj() ?: continue
            val enabled = obj["enabled"].prim()?.booleanOrNull ?: true
            if (!enabled) continue
            val live = (obj["live"] as? JsonObject)?.get("streams") as? JsonObject
            val liveNames = live?.mapNotNull { (k, v) -> (v as? JsonPrimitive)?.contentOrNull?.let { k to it } }?.toMap().orEmpty()
            val (sub, main) = pickStreams(camId, liveNames, go2rtcNames)
            fun on(section: String) = ((obj[section] as? JsonObject)?.get("enabled") as? JsonPrimitive)?.booleanOrNull
            val features = buildMap {
                on("detect")?.let { put("detect", it) }
                on("record")?.let { put("recordings", it) }
                on("snapshots")?.let { put("snapshots", it) }
            }
            val hasPtz = obj["onvif"].obj()?.get("host").text()?.isNotBlank() == true ||
                camId.contains("ptz", ignoreCase = true)
            val zones = (obj["zones"] as? JsonObject)?.keys?.sorted() ?: emptyList()
            list.add(
                CameraInfo(
                    id = camId,
                    label = friendlyCameraName(camId),
                    subStream = sub,
                    mainStream = main,
                    isOutdoor = outdoorSet.contains(camId),
                    groups = camGroups[camId] ?: emptyList(),
                    zones = zones,
                    hasPtz = hasPtz,
                    features = features,
                    address = cameraAddress(main, sources),
                )
            )
        }
        val orderMap = site.outdoorCameras.withIndex().associate { it.value to it.index }
        return list.sortedWith(
            compareBy<CameraInfo> { if (it.isOutdoor) 0 else 1 }
                .thenBy { orderMap[it.id] ?: 999 }
                .thenBy { it.label }
        )
    }

    private val outdoorIds = TtlCache<String, List<String>>(ttlMs = 10 * 60_000L)

    /** The cameras chosen in Settings, or else those in an outdoor group in Frigate. Null if Frigate didn't answer. */
    suspend fun outdoorCameras(site: SiteConfig): List<String>? {
        if (site.outdoorCameras.isNotEmpty()) return site.outdoorCameras
        outdoorIds.getIfFresh(site.id)?.let { return it }
        val all = fetchCameras(site).ifEmpty { return null }
        return all.filter { it.isOutdoor }.map { it.id }.also { outdoorIds.put(site.id, it) }
    }

    suspend fun fetchRecentEvents(
        site: SiteConfig,
        cameras: List<String> = emptyList(),
        limit: Int = 35,
    ): List<FrigateEvent> = searchEvents(site = site, cameras = cameras, limit = limit)

    suspend fun searchEvents(
        site: SiteConfig,
        cameras: List<String> = emptyList(),
        labels: List<String> = emptyList(),
        zones: List<String> = emptyList(),
        subLabels: List<String> = emptyList(),
        afterSec: Long? = null,
        beforeSec: Long? = null,
        limit: Int = 60,
    ): List<FrigateEvent> = searchEventsOrNull(site, cameras, labels, zones, subLabels, afterSec, beforeSec, limit).orEmpty()

    /** Null when Frigate didn't answer, which is not the same as nothing having happened. */
    suspend fun searchEventsOrNull(
        site: SiteConfig,
        cameras: List<String> = emptyList(),
        labels: List<String> = emptyList(),
        zones: List<String> = emptyList(),
        subLabels: List<String> = emptyList(),
        afterSec: Long? = null,
        beforeSec: Long? = null,
        limit: Int = 60,
    ): List<FrigateEvent>? {
        val params = buildList {
            add("limit=$limit")
            // Older versions of Frigate otherwise put every picture in the list.
            add("include_thumbnails=0")
            if (cameras.isNotEmpty()) add("cameras=${cameras.joinToString(",")}")
            if (labels.isNotEmpty()) add("labels=${labels.joinToString(",")}")
            if (zones.isNotEmpty()) add("zones=${zones.joinToString(",")}")
            if (subLabels.isNotEmpty()) add("sub_labels=${subLabels.joinToString(",")}")
            if (afterSec != null) add("after=$afterSec")
            if (beforeSec != null) add("before=$beforeSec")
        }.joinToString("&")
        val text = getText(site, "/api/events?$params") ?: return null
        val arr = runCatching { json.parseToJsonElement(text).jsonArray }.getOrNull() ?: return null
        return arr.mapNotNull { el ->
            val o = el.obj() ?: return@mapNotNull null
            val id = o["id"].text() ?: return@mapNotNull null
            val cam = o["camera"].text() ?: return@mapNotNull null
            val label = o["label"].text() ?: return@mapNotNull null
            val start = o["start_time"].prim()?.doubleOrNull ?: return@mapNotNull null
            val end = o["end_time"].prim()?.doubleOrNull
            val data = o["data"].obj()
            val subLabel = when (val s = o["sub_label"]) {
                is JsonPrimitive -> s.contentOrNull
                is JsonArray -> s.firstOrNull().text()
                else -> null
            }?.takeIf { it.isNotBlank() }
            val plate = when (val p = data?.get("recognized_license_plate")) {
                is JsonPrimitive -> p.contentOrNull
                is JsonArray -> p.firstOrNull().text()
                else -> null
            }?.takeIf { it.isNotBlank() }
            val boxNorm = data?.get("box").arr()?.mapNotNull { it.prim()?.floatOrNull }?.takeIf { it.size == 4 }
            val desc = data?.get("description").text()?.takeIf { it.isNotBlank() }
            val evZones = o["zones"].arr().texts()
            FrigateEvent(
                id = id,
                siteId = site.id,
                camera = cam,
                label = label,
                subLabel = subLabel,
                plate = plate,
                boxNorm = boxNorm,
                startTime = start,
                endTime = end,
                description = desc,
                hasClip = o["has_clip"].prim()?.booleanOrNull ?: true,
                hasSnapshot = o["has_snapshot"].prim()?.booleanOrNull ?: true,
                retainIndefinitely = o["retain_indefinitely"].prim()?.booleanOrNull ?: false,
                zones = evZones,
            )
        }
    }

    suspend fun setEventRetain(site: SiteConfig, eventId: String, retain: Boolean): Boolean =
        withContext(Dispatchers.IO) {
            if (base(site).isBlank()) return@withContext false
            ensureLogin(site)
            val rb = Request.Builder().url("${base(site)}/api/events/$eventId/retain")
            val req = if (retain) rb.post("".toRequestBody(jsonMedia)).build() else rb.delete().build()
            runCatching { NetworkClients.clientFor(site).newCall(req).execute().use { it.isSuccessful } }.getOrDefault(false)
        }

    suspend fun deleteEvent(site: SiteConfig, eventId: String): Boolean =
        withContext(Dispatchers.IO) {
            if (base(site).isBlank()) return@withContext false
            ensureLogin(site)
            val url = "${base(site)}/api/events/$eventId"
            val req = Request.Builder().url(url).delete().build()
            runCatching { NetworkClients.clientFor(site).newCall(req).execute().use { it.isSuccessful } }.getOrDefault(false)
        }

    suspend fun setEventSubLabel(site: SiteConfig, eventId: String, subLabel: String): Boolean =
        withContext(Dispatchers.IO) {
            if (base(site).isBlank() || subLabel.isBlank()) return@withContext false
            ensureLogin(site)
            val url = "${base(site)}/api/events/$eventId/sub_label"
            val body = buildJsonObject { put("subLabel", subLabel.trim()) }.toString()
            val req = Request.Builder().url(url).post(body.toRequestBody(jsonMedia)).build()
            runCatching { NetworkClients.clientFor(site).newCall(req).execute().use { it.isSuccessful } }.getOrDefault(false)
        }

    /**
     * Turns a camera feature (`detect`, `recordings`, `snapshots`) on or off.
     * True: Frigate accepted it. False: it failed. Null: sent over the live socket, because Frigate
     * before 0.18 has no web address for this. The socket then reports the new state.
     */
    suspend fun setCameraToggle(site: SiteConfig, camera: String, feature: String, enabled: Boolean): Boolean? =
        withContext(Dispatchers.IO) {
            if (base(site).isBlank()) return@withContext false
            ensureLogin(site)
            val state = if (enabled) "ON" else "OFF"
            val body = buildJsonObject { put("value", state) }.toString().toRequestBody(jsonMedia)
            val req = Request.Builder().url("${base(site)}/api/camera/$camera/set/$feature").put(body).build()
            val code = runCatching { NetworkClients.clientFor(site).newCall(req).execute().use { it.code } }.getOrDefault(0)
            when {
                code in 200..299 -> true
                code == 404 || code == 405 -> if (publish(site, "$camera/$feature/set", state)) null else false
                else -> false
            }
        }

    suspend fun fetchStats(site: SiteConfig): FrigateStats? {
        val text = getText(site, "/api/stats") ?: return null
        val root = runCatching { json.parseToJsonElement(text).jsonObject }.getOrNull() ?: return null
        val detectors = mutableMapOf<String, Double>()
        root["detectors"].obj()?.forEach { (name, v) ->
            v.obj()?.get("inference_speed").prim()?.doubleOrNull?.let { detectors[name] = it }
        }
        val storageObj = root["service"].obj()?.get("storage").obj()
        val recStorage = storageObj?.entries?.firstOrNull { it.key.contains("recordings") || it.key.contains("frigate") }?.value.obj()
            ?: storageObj?.values?.firstOrNull().obj()
        val usedMb = recStorage?.get("used").prim()?.doubleOrNull
        val freeMb = recStorage?.get("free").prim()?.doubleOrNull
        val totalMb = recStorage?.get("total").prim()?.doubleOrNull

        val camFps = mutableMapOf<String, Double>()
        val offline = mutableListOf<String>()
        root["cameras"].obj()?.forEach { (cam, v) ->
            val fps = v.obj()?.get("camera_fps").prim()?.doubleOrNull ?: 0.0
            camFps[cam] = fps
            if (fps <= 0.01) offline.add(cam)
        }
        return FrigateStats(
            detectorInferenceMs = detectors,
            storageUsedGb = usedMb?.div(1024.0),
            storageFreeGb = freeMb?.div(1024.0),
            storageTotalGb = totalMb?.div(1024.0),
            cameraFps = camFps,
            offlineCameras = offline,
        )
    }

    fun mseWsUrl(site: SiteConfig, streamName: String): String {
        val b = base(site)
        val wsBase = when {
            b.startsWith("https://") -> "wss://" + b.removePrefix("https://")
            b.startsWith("http://") -> "ws://" + b.removePrefix("http://")
            else -> "ws://$b"
        }
        return "$wsBase/live/mse/api/ws?src=$streamName"
    }

    fun vodHlsUrl(site: SiteConfig, camera: String, startSec: Long, endSec: Long): String =
        "${base(site)}/vod/$camera/start/$startSec/end/$endSec/master.m3u8"

    fun clipMp4Url(site: SiteConfig, camera: String, startSec: Long, endSec: Long): String =
        "${base(site)}/api/$camera/start/$startSec/end/$endSec/clip.mp4"

    fun thumbnailUrl(site: SiteConfig, eventId: String): String =
        NetworkClients.forImage("${base(site)}/api/events/$eventId/thumbnail.jpg", site)

    fun objectSnapshotUrl(site: SiteConfig, eventId: String): String =
        "${base(site)}/api/events/$eventId/snapshot.jpg?crop=1&bbox=0&height=600"

    fun recordedFrameUrl(site: SiteConfig, camera: String, atSec: Double): String =
        "${base(site)}/api/$camera/recordings/${"%.1f".format(Locale.US, atSec)}/snapshot.jpg?height=360"

    fun previewGifUrl(site: SiteConfig, camera: String, startSec: Long, endSec: Long): String =
        "${base(site)}/api/$camera/start/$startSec/end/$endSec/preview.gif"

    /** Pass a [stamp] that changes to get past the picture cache. */
    fun latestSnapshotUrl(site: SiteConfig, camera: String, height: Int? = null, stamp: Long? = null): String {
        val query = listOfNotNull(height?.let { "h=$it" }, stamp?.let { "t=$it" }).joinToString("&")
        return NetworkClients.forImage("${base(site)}/api/$camera/latest.jpg" + if (query.isEmpty()) "" else "?$query", site)
    }

    suspend fun fetchSegments(
        site: SiteConfig,
        camera: String,
        afterSec: Long,
        beforeSec: Long,
    ): List<RecordingSegment> = fetchSegmentsOrNull(site, camera, afterSec, beforeSec).orEmpty()

    /** Null when Frigate didn't answer, which is not the same as nothing being recorded. */
    suspend fun fetchSegmentsOrNull(
        site: SiteConfig,
        camera: String,
        afterSec: Long,
        beforeSec: Long,
    ): List<RecordingSegment>? {
        val text = getText(site, "/api/$camera/recordings?after=$afterSec&before=$beforeSec") ?: return null
        val arr = runCatching { json.parseToJsonElement(text).jsonArray }.getOrNull() ?: return null
        val raw = arr.mapNotNull { el ->
            val o = el.obj() ?: return@mapNotNull null
            val s = o["start_time"].prim()?.doubleOrNull ?: return@mapNotNull null
            val e = o["end_time"].prim()?.doubleOrNull ?: return@mapNotNull null
            s to e
        }
        return clipSegments(raw, afterSec, beforeSec)
    }

    suspend fun fetchEventsInRange(
        site: SiteConfig,
        camera: String,
        afterSec: Long,
        beforeSec: Long,
    ): List<FrigateEvent> {
        val text = getText(site, "/api/events?cameras=$camera&after=$afterSec&before=$beforeSec&limit=100") ?: return emptyList()
        val arr = runCatching { json.parseToJsonElement(text).jsonArray }.getOrNull() ?: return emptyList()
        return arr.mapNotNull { el ->
            val o = el.obj() ?: return@mapNotNull null
            val id = o["id"].text() ?: return@mapNotNull null
            val cam = o["camera"].text() ?: return@mapNotNull null
            val label = o["label"].text() ?: return@mapNotNull null
            val start = o["start_time"].prim()?.doubleOrNull ?: return@mapNotNull null
            val end = o["end_time"].prim()?.doubleOrNull
            FrigateEvent(id = id, siteId = site.id, camera = cam, label = label, startTime = start, endTime = end)
        }
    }

    suspend fun fetchPtzPresets(site: SiteConfig, camera: String): List<String> {
        val text = getText(site, "/api/$camera/ptz/info") ?: return emptyList()
        val obj = runCatching { json.parseToJsonElement(text).jsonObject }.getOrNull() ?: return emptyList()
        return obj["presets"].arr().texts()
    }

    /** Frigate only takes camera movement over its live socket. A move runs until `STOP` is sent. */
    fun sendPtz(site: SiteConfig, camera: String, command: String): Boolean = publish(site, "$camera/ptz", command)

    private val liveSockets = ConcurrentHashMap<String, WebSocket>()

    private fun publish(site: SiteConfig, topic: String, payload: String): Boolean {
        val msg = buildJsonObject {
            put("topic", topic)
            put("payload", payload)
            put("retain", false)
        }
        return liveSockets[site.id]?.send(msg.toString()) ?: false
    }

    /**
     * Opens Frigate's live socket. It reports moving objects, feature switches, and real-time events,
     * and carries camera movement commands. [onClosed] fires once if the connection drops by itself.
     */
    fun openLiveSocket(
        site: SiteConfig,
        onActivity: (Map<String, List<String>>) -> Unit,
        onFeature: (camera: String, feature: String, on: Boolean) -> Unit,
        onClosed: () -> Unit,
        onEvent: ((eventId: String) -> Unit)? = null,
        registerForPtz: Boolean = true,
        onOpened: () -> Unit = {},
    ): WebSocket? {
        val b = base(site)
        if (b.isBlank()) return null
        val wsUrl = when {
            b.startsWith("https://") -> "wss://" + b.removePrefix("https://") + "/ws"
            b.startsWith("http://") -> "ws://" + b.removePrefix("http://") + "/ws"
            else -> "ws://$b/ws"
        }
        val tracker = ActivityTracker()
        return NetworkClients.clientFor(site, streaming = true).newWebSocket(Request.Builder().url(wsUrl).build(), object : WebSocketListener() {
            override fun onOpen(webSocket: WebSocket, response: Response) {
                if (registerForPtz) liveSockets[site.id] = webSocket
                onOpened()
                // Frigate stays quiet about current activity until it is asked.
                webSocket.send("""{"topic":"onConnect","payload":"","retain":false}""")
            }

            override fun onMessage(webSocket: WebSocket, text: String) {
                runCatching { handleLiveMessage(text, tracker, onActivity, onFeature, onEvent) }
            }

            override fun onClosing(webSocket: WebSocket, code: Int, reason: String) {
                webSocket.close(1000, null)
            }

            override fun onClosed(webSocket: WebSocket, code: Int, reason: String) = dropped(webSocket)

            override fun onFailure(webSocket: WebSocket, t: Throwable, response: Response?) = dropped(webSocket)

            private fun dropped(webSocket: WebSocket) {
                if (registerForPtz) liveSockets.remove(site.id, webSocket)
                onClosed()
            }
        })
    }

    internal fun handleLiveMessage(
        text: String,
        tracker: ActivityTracker,
        onActivity: (Map<String, List<String>>) -> Unit,
        onFeature: (camera: String, feature: String, on: Boolean) -> Unit,
        onEvent: ((eventId: String) -> Unit)? = null,
    ) {
        val root = json.parseToJsonElement(text).jsonObject
        val topic = root["topic"].text() ?: return
        val payload = (root["payload"] as? JsonPrimitive)?.contentOrNull ?: return
        val parts = topic.split('/')
        when {
            topic == "camera_activity" -> {
                val cams = json.parseToJsonElement(payload).jsonObject
                tracker.snapshot(cams.mapValues { (_, v) ->
                    (v.obj()?.get("objects") as? JsonArray).orEmpty().mapIndexedNotNull { i, el ->
                        val o = el.obj() ?: return@mapIndexedNotNull null
                        val label = o["label"].text() ?: return@mapIndexedNotNull null
                        val id = o["id"].text() ?: "$label-$i"
                        Triple(id, label, o["stationary"].prim()?.booleanOrNull ?: false)
                    }
                })
                for ((cam, v) in cams) {
                    val cfg = v.obj()?.get("config") as? JsonObject ?: continue
                    for ((key, feature) in listOf("detect" to "detect", "record" to "recordings", "snapshots" to "snapshots")) {
                        cfg[key].prim()?.booleanOrNull?.let { onFeature(cam, feature, it) }
                    }
                }
                onActivity(tracker.moving())
            }
            topic == "events" -> {
                val ev = json.parseToJsonElement(payload).jsonObject
                val after = ev["after"].obj() ?: return
                val id = after["id"].text() ?: return
                tracker.event(
                    type = ev["type"].text() ?: return,
                    camera = after["camera"].text() ?: return,
                    id = id,
                    label = after["label"].text() ?: return,
                    stationary = after["stationary"].prim()?.booleanOrNull ?: false,
                )
                onActivity(tracker.moving())
                onEvent?.invoke(id)
            }
            parts.size == 3 && parts[2] == "state" && (payload == "ON" || payload == "OFF") ->
                onFeature(parts[0], parts[1], payload == "ON")
        }
    }
}

object HomeAssistantApi {
    private val json = Json { ignoreUnknownKeys = true }
    private val jsonMedia = "application/json; charset=utf-8".toMediaType()
    private val resolvedHaBases = TtlCache<String, String>(ttlMs = 5 * 60_000L)
    private val problems = ConcurrentHashMap<String, String>()
    private val badCerts = ConcurrentHashMap<String, String>()

    fun clearResolvedHosts() {
        resolvedHaBases.clear()
        problems.clear()
        badCerts.clear()
    }

    /** Why Home Assistant can't be used, when it's something to put right in Settings. */
    fun problemWith(siteId: String): String? = problems[siteId]

    private fun usable(site: SiteConfig, raw: String): List<String> =
        expandHomeAssistantCandidates(raw).filter { it.toHttpUrlOrNull()?.let(site::mayLogInTo) == true }

    private fun localHaCandidates(site: SiteConfig): List<String> = usable(site, site.haUrl)

    private fun externalHaCandidates(site: SiteConfig): List<String> = usable(site, site.haExternalUrl)

    /** Every address Home Assistant may be asked at, best first. */
    fun candidates(site: SiteConfig): List<String> = (localHaCandidates(site) + externalHaCandidates(site)).distinct()

    fun effectiveHaBase(site: SiteConfig): String {
        val all = candidates(site)
        val cached = resolvedHaBases.getEvenStale(site.id)
        if (cached != null && cached in all) return cached
        return all.firstOrNull().orEmpty()
    }

    fun isUsingHaCloud(site: SiteConfig): Boolean {
        val base = effectiveHaBase(site)
        return base.lowercase().contains("nabu.casa") || base in externalHaCandidates(site)
    }

    /** Finds the first address that answers. The access token stays out of it: any device could be listening there. */
    private suspend fun probeFirstReachableHa(site: SiteConfig, candidates: List<String>): String? = coroutineScope {
        val client = NetworkClients.probeClientFor(site)
        val results = candidates.map { async(Dispatchers.IO) { runCatching { NetworkClients.answers(client, "$it/api/") } } }.awaitAll()
        likeliest(candidates.filterIndexed { i, _ -> results[i].exceptionOrNull()?.let(::isCertificateProblem) == true }, 8123)
            ?.let { badCerts.putIfAbsent(site.id, it) }
        results.indexOfFirst { it.getOrDefault(false) }.let(candidates::getOrNull)
    }

    private suspend fun explainFailure(site: SiteConfig) {
        val typed = listOf(site.haUrl, site.haExternalUrl)
        val blocked = typed.flatMap(::expandHomeAssistantCandidates) - candidates(site).toSet()
        val bad = typed.firstNotNullOfOrNull(::addressProblem)
        when {
            bad != null -> problems[site.id] = bad
            badCerts.containsKey(site.id) -> problems[site.id] = BAD_CERT
            blocked.isEmpty() -> {}
            blocked.none { isLanHost(it.toHttpUrlOrNull()?.host) } -> problems[site.id] = NEEDS_HTTPS
            probeFirstReachableHa(site, blocked.filter { isLanHost(it.toHttpUrlOrNull()?.host) }) != null -> problems[site.id] = HTTP_NOT_ALLOWED
        }
    }

    /**
     * Resolves the fastest reachable Home Assistant URL with a 5-minute TTL cache.
     * Supports explicit URLs (skips guessing) AND bare hostnames like `homeassistant.local` or `xyz.ui.nabu.casa`.
     */
    suspend fun resolveActiveHaBase(site: SiteConfig, force: Boolean = false): String = withContext(Dispatchers.IO) {
        val local = localHaCandidates(site)
        val ext = externalHaCandidates(site)
        val all = (local + ext).distinct()
        if (all.isEmpty()) {
            explainFailure(site)
            return@withContext ""
        }
        if (all.size == 1 && listOf(site.haUrl, site.haExternalUrl).flatMap(::expandHomeAssistantCandidates).distinct().size == 1) {
            resolvedHaBases.put(site.id, all.first())
            return@withContext all.first()
        }
        if (!force) {
            val cached = resolvedHaBases.getIfFresh(site.id)
            if (cached != null && cached in all) return@withContext cached
        }
        problems.remove(site.id)
        badCerts.remove(site.id)
        val found = probeFirstReachableHa(site, local) ?: probeFirstReachableHa(site, ext)
        if (found == null) explainFailure(site) else problems.remove(site.id)
        val chosen = found ?: all.first()
        resolvedHaBases.put(site.id, chosen)
        chosen
    }

    /** Fetches all configured HA security entities concurrently (~5x faster than sequential calls). */
    suspend fun fetchSecuritySnapshot(site: SiteConfig, previous: HaSecuritySnapshot = HaSecuritySnapshot()): HaSecuritySnapshot =
        coroutineScope {
            if (!site.hasHaConfigured()) return@coroutineScope previous
            resolveActiveHaBase(site)
            val alarmsDef = async { if (site.alarmsEntity.isNotBlank()) getBoolean(site, site.alarmsEntity) else null }
            val floodDef = async { if (site.floodlightsEntity.isNotBlank()) getBoolean(site, site.floodlightsEntity) else null }
            val indoorDef = async { if (site.indoorLightsEntity.isNotBlank()) getBoolean(site, site.indoorLightsEntity) else null }
            val lockDef = async { if (site.lockEntity.isNotBlank()) lockStateOf(getState(site, site.lockEntity)) else null }
            val secondLockDef = async { if (site.secondLockEntity.isNotBlank()) lockStateOf(getState(site, site.secondLockEntity)) else null }
            val panelDef = async { if (site.alarmPanelEntity.isNotBlank()) getState(site, site.alarmPanelEntity) else null }
            val camLightDefs = site.cameraLightEntities.filterValues { it.isNotBlank() }.mapValues { (_, ent) ->
                async { getBoolean(site, ent) }
            }
            val camSirenDefs = site.cameraSirenEntities.filterValues { it.isNotBlank() }.mapValues { (_, ent) ->
                async { getBoolean(site, ent) }
            }
            val alarms = alarmsDef.await()
            val flood = floodDef.await()
            val indoor = indoorDef.await()
            val lock = lockDef.await()
            val secondLock = secondLockDef.await()
            val panel = panelDef.await()
            val camLights = camLightDefs.mapNotNull { (camId, d) -> d.await()?.let { camId to it } }.toMap()
            val camSirens = camSirenDefs.mapNotNull { (camId, d) -> d.await()?.let { camId to it } }.toMap()
            previous.copy(
                connected = alarms != null || flood != null || indoor != null || lock != null || secondLock != null || panel != null || camLights.isNotEmpty() || camSirens.isNotEmpty(),
                alarmsOn = alarms,
                floodlightsOn = flood,
                indoorLightsOn = indoor,
                lockLocked = lock,
                secondLockLocked = secondLock,
                cameraLightsOn = camLights,
                cameraSirensOn = camSirens,
                alarmPanelState = panel,
            )
        }

    private fun buildHaReqBuilder(site: SiteConfig, url: String): Request.Builder {
        val rb = Request.Builder().url(url)
        rb.addHeaders(site.haCustomHeaders + CustomHeader("Authorization", "Bearer ${site.haToken.trim()}"))
        return rb
    }

    private fun altHaBase(site: SiteConfig, current: String): String {
        val local = localHaCandidates(site)
        val ext = externalHaCandidates(site)
        return if (current in local) ext.firstOrNull().orEmpty() else local.firstOrNull().orEmpty()
    }

    suspend fun testHaConnection(site: SiteConfig): Result<String> = withContext(Dispatchers.IO) {
        if (!site.hasHaConfigured()) {
            return@withContext Result.failure(IllegalStateException("Enter Home Assistant hostname/URL & Long-Lived Token"))
        }
        (site.haCustomHeaders + CustomHeader("Authorization", site.haToken)).firstNotNullOfOrNull(::headerProblem)?.let {
            return@withContext Result.failure(IllegalStateException(it))
        }
        // The Home screen may have noted a problem that has just been put right.
        problems.remove(site.id)
        badCerts.remove(site.id)
        val active = resolveActiveHaBase(site, force = true)
        problems[site.id]?.let {
            return@withContext Result.failure(if (it == BAD_CERT) CertificateNotTrusted(badCerts[site.id] ?: active) else IllegalStateException(it))
        }
        if (active.isBlank()) return@withContext Result.failure(IllegalStateException(NEEDS_HTTPS))
        runCatching {
            val req = buildHaReqBuilder(site, "$active/api/").get().build()
            NetworkClients.haClientFor(site).newCall(req).execute().use { resp ->
                if (!resp.isSuccessful) {
                    val hint = when (resp.code) {
                        401 -> " (check Long-Lived Access Token)"
                        403 -> " (check proxy headers / Nabu Casa remote access)"
                        else -> ""
                    }
                    error("HTTP ${resp.code}$hint")
                }
                val via = when {
                    active.lowercase().contains("nabu.casa") -> "Home Assistant Link (Nabu Casa)"
                    active in externalHaCandidates(site) -> "External Home Assistant Proxy"
                    else -> "Local Home Assistant"
                }
                "Connected via $via ($active)"
            }
        }.recoverCatching { throw if (isCertificateProblem(it)) CertificateNotTrusted(active) else it }
    }

    suspend fun getState(site: SiteConfig, entityId: String): String? =
        withContext(Dispatchers.IO) {
            if (!site.hasHaConfigured() || entityId.isBlank()) return@withContext null
            fun callOn(baseUrl: String): String? {
                val url = "$baseUrl/api/states/${entityId.trim()}"
                val req = buildHaReqBuilder(site, url).get().build()
                return NetworkClients.haClientFor(site).newCall(req).execute().use { resp ->
                    if (!resp.isSuccessful) return@use null
                    val body = resp.body?.string() ?: return@use null
                    json.parseToJsonElement(body).jsonObject["state"].text()
                }
            }
            val cur = effectiveHaBase(site)
            val primary = runCatching { callOn(cur) }.onFailure { if (isCertificateProblem(it)) problems[site.id] = BAD_CERT }.getOrNull()
            if (primary != null) {
                problems.remove(site.id)
                return@withContext primary
            }
            val alt = altHaBase(site, cur)
            if (alt.isNotBlank() && alt != cur) {
                val fallback = runCatching { callOn(alt) }.getOrNull()
                if (fallback != null) {
                    resolvedHaBases.put(site.id, alt)
                    return@withContext fallback
                }
            }
            null
        }

    /** Null when it isn't known. A siren that Home Assistant has lost touch with is not "off". */
    suspend fun getBoolean(site: SiteConfig, entityId: String): Boolean? =
        getState(site, entityId)?.takeIf { it != "unavailable" && it != "unknown" }?.let { it == "on" }

    /** Notes when it starts to go out, and won't be sent twice: OkHttp repeats an ordinary body on a new connection. */
    private class CommandBody(private val text: String) : RequestBody() {
        @Volatile var sent = false
        override fun contentType() = jsonMedia
        override fun contentLength() = text.encodeToByteArray().size.toLong()
        override fun isOneShot() = true
        override fun writeTo(sink: BufferedSink) {
            sent = true
            sink.writeUtf8(text)
        }
    }

    /**
     * Runs a Home Assistant service. These move doors and sound sirens, so a command that may have
     * arrived is never sent again: that would open a garage door that has just closed. The other
     * address is only tried when nothing was sent to the first.
     */
    suspend fun callService(
        site: SiteConfig,
        domain: String,
        service: String,
        data: JsonObject,
    ): Result<Unit> = withContext(Dispatchers.IO) {
        if (!site.hasHaConfigured()) {
            return@withContext Result.failure(IllegalStateException("Home Assistant not configured"))
        }
        val first = resolveActiveHaBase(site)
        var failure: Throwable = IllegalStateException(problems[site.id] ?: "Can't reach Home Assistant")
        for (baseUrl in listOf(first, altHaBase(site, first)).filter { it.isNotBlank() }.distinct()) {
            val body = CommandBody(data.toString())
            val result = runCatching {
                val req = buildHaReqBuilder(site, "$baseUrl/api/services/$domain/$service").post(body).build()
                NetworkClients.haClientFor(site).newCall(req).execute().use { resp ->
                    // A proxy gave up waiting. Home Assistant may still be at it.
                    if (resp.code in setOf(502, 504)) throw OutcomeUnknown()
                    if (!resp.isSuccessful) error("Home Assistant answered ${resp.code}")
                }
            }
            if (result.isSuccess) {
                resolvedHaBases.put(site.id, baseUrl)
                return@withContext result
            }
            failure = result.exceptionOrNull()!!
            if (body.sent) return@withContext Result.failure(if (failure is IOException) OutcomeUnknown() else failure)
        }
        Result.failure(failure)
    }

    suspend fun setToggleEntity(site: SiteConfig, entityId: String, on: Boolean): Result<Unit> {
        val trimmed = entityId.trim()
        val domain = trimmed.substringBefore('.', "homeassistant")
        return callService(
            site,
            domain,
            if (on) "turn_on" else "turn_off",
            buildJsonObject { put("entity_id", trimmed) },
        )
    }

    suspend fun setLock(site: SiteConfig, entityId: String, lock: Boolean): Result<Unit> {
        val trimmed = entityId.trim()
        if (trimmed.isBlank()) return Result.failure(IllegalStateException("Door entity not set"))
        val (domain, service) = doorServiceFor(trimmed, lock)
        val payload = if (domain == "script") buildJsonObject { } else buildJsonObject { put("entity_id", trimmed) }
        return callService(site, domain, service, payload)
    }

    suspend fun speakCameraTts(site: SiteConfig, scriptEntity: String, message: String): Result<Unit> {
        val scriptName = scriptEntity.trim().removePrefix("script.")
        if (scriptName.isBlank()) return Result.failure(IllegalStateException("TTS script not set"))
        return callService(site, "script", scriptName, buildJsonObject { put("message", message) })
    }
}
