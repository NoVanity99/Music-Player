package com.novanity.musicserver

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import java.io.File
import java.net.DatagramSocket
import java.net.InetSocketAddress
import java.net.URI
import java.net.http.HttpClient
import java.net.http.HttpRequest
import java.net.http.HttpResponse
import java.security.KeyFactory
import java.security.KeyPair
import java.security.KeyPairGenerator
import java.security.Signature
import java.security.spec.PKCS8EncodedKeySpec
import java.security.spec.X509EncodedKeySpec
import java.time.Duration
import java.time.LocalDateTime
import java.util.Base64
import java.util.Properties

/**
 * Vanity Music Server: streams the owner's music folder to every Vanity Player, with nothing to
 * set up. It runs in the background from login (launchd), and:
 *
 *  - serves the folder (by default ~/Music) on port 8787, rescanning it every minute;
 *  - asks the home router to open that port (UPnP), so devices outside can reach it;
 *  - tells the account server where it is, every few minutes (home addresses change), signing
 *    each message with a key made on first run, so no other computer can take its place;
 *  - keeps the Mac awake.
 *
 * Settings that can be changed (none are needed): a different folder in `folder.txt` in the
 * settings folder (or VANITY_MUSIC_FOLDER), another port in VANITY_MUSIC_PORT.
 */
fun main() {
    val config = Config.load()
    // Only one copy shares the music. Another one (started twice by launchd, or by hand) waits
    // quietly and takes over if the first one stops.
    val lock = java.io.RandomAccessFile(File(config.dataDir, "server.lock"), "rw").channel
    if (lock.tryLock() == null) {
        MusicHostService.log("Another copy of Vanity Music Server is already running; this one is waiting")
        lock.lock()
    }
    MusicHostService(config).run()
}

object Config {
    data class Values(
        val accountServer: String,
        val appKey: String,
        val version: String,
        val dataDir: File,
        val folder: File,
        val port: Int,
    )

    private val home = File(System.getProperty("user.home"))
    private val isMac = System.getProperty("os.name").lowercase().contains("mac")

    fun load(): Values {
        val props = Properties()
        Config::class.java.getResourceAsStream("/com/novanity/musicserver/server.properties")?.use(props::load)
        val dataDir = (if (isMac) File(home, "Library/Application Support/Vanity Music Server") else File(home, ".vanity-music-server")).apply { mkdirs() }
        val chosen = System.getenv("VANITY_MUSIC_FOLDER")?.takeIf { it.isNotBlank() }
            ?: File(dataDir, "folder.txt").takeIf { it.isFile }?.readText()?.trim()?.takeIf { it.isNotBlank() }
        val folder = chosen?.let { File(it.replaceFirst(Regex("^~(?=/|$)"), home.path)) } ?: File(home, "Music")
        return Values(
            accountServer = (System.getenv("VANITY_ACCOUNT_SERVER")?.takeIf { it.isNotBlank() } ?: props.getProperty("accountServer").orEmpty()).trimEnd('/'),
            appKey = props.getProperty("appKey").orEmpty(),
            version = props.getProperty("version").orEmpty(),
            dataDir = dataDir,
            folder = folder,
            port = System.getenv("VANITY_MUSIC_PORT")?.toIntOrNull() ?: 8787,
        )
    }

    val logFile: File = if (isMac) File(home, "Library/Logs/Vanity Music Server.log") else File(home, ".vanity-music-server/server.log")
    val mac get() = isMac
}

class MusicHostService(private val config: Config.Values) {
    private val http = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(15)).build()
    private val years = AlbumYears(File(config.dataDir, "album-years.json"), ::fetchText)
    private val library = FolderLibrary(
        indexFile = File(config.dataDir, "index.json"),
        coversDir = File(config.dataDir, "covers"),
        readTags = TagReader::read,
        albumYear = years::yearOf,
    )
    private val keys = Keys(File(config.dataDir, "server-key"))

    fun run() {
        log("Vanity Music Server ${config.version} starting. Folder: ${config.folder}, port ${config.port}")
        keepAwake()
        val server = startServer()
        log("Listening on port ${server.port}")
        var minute = 0
        while (true) {
            scan()
            // Album years from the web, a few dozen albums a minute; share what's found right away.
            val found = runCatching { years.lookUp(library.albumNames()) }.onFailure { log("Couldn't look up album years: ${it.message}") }.getOrDefault(false)
            if (found) scan()
            if (minute % ANNOUNCE_EVERY_MIN == 0) runCatching { announce() }.onFailure { log("Couldn't tell the account server where we are: ${it.message}") }
            Thread.sleep(60_000)
            minute++
        }
    }

    /** The port can be busy for a moment (an older copy still quitting): keep trying. */
    private fun startServer(): MusicServer {
        while (true) {
            try {
                return MusicServer(library, config.appKey, config.port).also { it.start() }
            } catch (e: Exception) {
                log("Port ${config.port} is busy (${e.message}); trying again in 30 s")
                Thread.sleep(30_000)
            }
        }
    }

    /** A web page's text, or null when it can't be fetched. */
    private fun fetchText(url: String): String? = runCatching {
        val request = java.net.http.HttpRequest.newBuilder(java.net.URI(url))
            .timeout(Duration.ofSeconds(20))
            .header("User-Agent", "VanityMusicServer/${config.version} (https://github.com/NoVanity99/Music-Player)")
            .header("Accept", "application/json")
            .build()
        val response = http.send(request, java.net.http.HttpResponse.BodyHandlers.ofString())
        response.body().takeIf { response.statusCode() == 200 }
    }.getOrNull()

    private var lastCount = -1

    private fun scan() {
        if (!config.folder.isDirectory) {
            log("The music folder ${config.folder} can't be found (is the drive connected?)")
            return
        }
        try {
            val count = library.scan(config.folder) { done, total -> if (done == total || done % 100 == 0) log("Reading new music: $done of $total") }
            if (count != lastCount) log("Sharing $count songs")
            lastCount = count
        } catch (e: Exception) {
            log("Couldn't read the folder: ${e.message}")
        }
    }

    private var lastAnnounced = ""

    /** Opens the router port and tells the account server the addresses to stream from. */
    private fun announce() {
        val router = RouterPort.open(config.port)
        val url = if (router.ok && router.externalIp != null) "http://${router.externalIp}:${config.port}" else null
        val lan = lanAddress()?.let { "http://$it:${config.port}" }
        val ts = System.currentTimeMillis()
        val message = "${url.orEmpty()}|${config.port}|${lan.orEmpty()}|$ts"
        val body = buildJsonObject {
            if (url != null) put("url", url)
            put("port", config.port)
            if (lan != null) put("lan", lan)
            put("ts", ts)
            put("key", keys.publicKeyBase64)
            put("sig", keys.sign(message.toByteArray()))
        }.toString()
        val request = HttpRequest.newBuilder(URI("${config.accountServer}/music-server/announce"))
            .timeout(Duration.ofSeconds(20))
            .header("Content-Type", "application/json")
            .header("X-App-Key", config.appKey)
            .header("User-Agent", "VanityMusicServer/${config.version}")
            .POST(HttpRequest.BodyPublishers.ofString(body))
            .build()
        val response = http.send(request, HttpResponse.BodyHandlers.ofString())
        val reply = runCatching { Json.parseToJsonElement(response.body()) as JsonObject }.getOrNull()
        if (response.statusCode() !in 200..299) {
            val why = (reply?.get("message") as? JsonPrimitive)?.content ?: "HTTP ${response.statusCode()}"
            log("The account server refused the address: $why")
            return
        }
        val saved = (reply?.get("musicServer") as? JsonPrimitive)?.content.orEmpty()
        val summary = "$saved (home network: ${lan ?: "?"}). ${router.message}"
        if (summary != lastAnnounced) log("Everyone streams from $summary")
        lastAnnounced = summary
    }

    /** This computer's address on the home network (no packets are sent). */
    private fun lanAddress(): String? = runCatching {
        DatagramSocket().use { s ->
            s.connect(InetSocketAddress("192.0.2.1", 9))
            s.localAddress.hostAddress.takeIf { RouterPort.isPrivate(it) && !it.startsWith("127.") && !it.startsWith("0.") }
        }
    }.getOrNull()

    /** `caffeinate` keeps the Mac from sleeping for as long as this program runs. */
    private fun keepAwake() {
        if (!Config.mac) return
        runCatching { ProcessBuilder("caffeinate", "-i", "-s", "-w", ProcessHandle.current().pid().toString()).start() }
    }

    companion object {
        /** How often (in minutes) the router port and the addresses are checked again. */
        private const val ANNOUNCE_EVERY_MIN = 5

        @Synchronized
        fun log(message: String) {
            val line = "${LocalDateTime.now().withNano(0)}  $message"
            println(line)
            runCatching {
                val f = Config.logFile
                f.parentFile?.mkdirs()
                if (f.length() > 5_000_000) f.renameTo(File(f.path + ".old"))
                f.appendText(line + "\n")
            }
        }
    }
}

/** The server's own Ed25519 key, made on first run. The account server only accepts addresses signed with it. */
class Keys(private val file: File) {
    private val pair: KeyPair = load() ?: create()

    val publicKeyBase64: String get() = Base64.getEncoder().encodeToString(pair.public.encoded.takeLast(32).toByteArray())

    fun sign(data: ByteArray): String = Signature.getInstance("Ed25519").run {
        initSign(pair.private)
        update(data)
        Base64.getEncoder().encodeToString(sign())
    }

    private fun load(): KeyPair? = runCatching {
        val (priv, pub) = file.readLines().map { Base64.getDecoder().decode(it.trim()) }
        val kf = KeyFactory.getInstance("Ed25519")
        KeyPair(kf.generatePublic(X509EncodedKeySpec(pub)), kf.generatePrivate(PKCS8EncodedKeySpec(priv)))
    }.getOrNull()

    private fun create(): KeyPair {
        val pair = KeyPairGenerator.getInstance("Ed25519").generateKeyPair()
        file.parentFile?.mkdirs()
        file.writeText(Base64.getEncoder().encodeToString(pair.private.encoded) + "\n" + Base64.getEncoder().encodeToString(pair.public.encoded) + "\n")
        runCatching {
            file.setReadable(false, false); file.setWritable(false, false)
            file.setReadable(true, true); file.setWritable(true, true)
        }
        return pair
    }
}
