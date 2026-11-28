package com.picoflasher.app

import android.util.Base64
import org.json.JSONObject
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URL
import java.util.UUID

/**
 * Compiles Arduino code into a UF2 using the "Compile firmware" GitHub Actions workflow in the user's repo:
 * 1. saves the code to firmware/<project>/<project>.ino (and libraries.txt),
 * 2. starts the workflow for the chosen board,
 * 3. waits for the release fw-<request id> and downloads firmware.uf2 (or build.log on failure).
 * The token needs Contents (read/write) and Actions (read/write) on the repo.
 */
class GitHubBuilder(private val token: String, repo: String) {

    private val repo = repo.trim().removePrefix("https://github.com/").removeSuffix("/").removeSuffix(".git")

    class BuildFailed(message: String, val log: String) : Exception(message)

    /** Lines like `// libraries: Adafruit NeoPixel, FastLED` at the top of the sketch list libraries to install. */
    fun librariesIn(code: String): List<String> =
        code.lineSequence().take(30).mapNotNull { line ->
            Regex("""^\s*//\s*librar(y|ies)\s*:\s*(.+)$""", RegexOption.IGNORE_CASE).find(line)?.groupValues?.get(2)
        }.flatMap { it.split(',') }.map { it.trim() }.filter { it.isNotEmpty() }.toList()

    /** [sketchDir] is the sketch folder in the repo, e.g. firmware/blink (it holds blink.ino). */
    fun build(sketchDir: String, code: String, arduinoBoard: String, status: (String) -> Unit): ByteArray {
        val name = sketchDir.substringAfterLast('/')
        require(Regex("[A-Za-z0-9_]+").matches(name)) { "Project name can only use letters, numbers and _." }
        status("Saving code to $repo…")
        putFile("$sketchDir/$name.ino", code, "Update $name from Pico Flasher")
        val libs = librariesIn(code)
        if (libs.isNotEmpty()) putFile("$sketchDir/libraries.txt", libs.joinToString("\n") + "\n", "Update $name libraries")
        val project = sketchDir

        val requestId = UUID.randomUUID().toString().substring(0, 8)
        status("Starting the compile on GitHub…")
        val body = JSONObject().put("ref", defaultBranch()).put("inputs",
            JSONObject().put("project", project).put("board", arduinoBoard).put("request_id", requestId))
        try {
            request("POST", "/repos/$repo/actions/workflows/compile.yml/dispatches", body.toString())
        } catch (e: IOException) {
            if (e.message?.startsWith("Not found") == true) throw IOException(
                "$repo has no compile workflow. Copy .github/workflows/compile.yml from joeywbarker/picoflasher into it.")
            throw e
        }

        val started = System.currentTimeMillis()
        while (System.currentTimeMillis() - started < 15 * 60 * 1000L) {
            Thread.sleep(5000)
            val secs = (System.currentTimeMillis() - started) / 1000
            status("Compiling for $arduinoBoard… ${secs}s (usually about 1 minute)")
            val release = runCatching { JSONObject(request("GET", "/repos/$repo/releases/tags/fw-$requestId")) }.getOrNull()
                ?: continue
            val assets = release.getJSONArray("assets")
            var uf2: Long? = null
            var log: Long? = null
            for (i in 0 until assets.length()) {
                val a = assets.getJSONObject(i)
                when (a.getString("name")) {
                    "firmware.uf2" -> uf2 = a.getLong("id")
                    "build.log" -> log = a.getLong("id")
                }
            }
            if (uf2 != null) {
                status("Downloading firmware…")
                return downloadAsset(uf2)
            }
            if (log != null && !release.optString("body").contains("Status: success")) {
                val text = String(downloadAsset(log))
                throw BuildFailed("The code didn't compile.", text)
            }
        }
        throw IOException("Timed out waiting for GitHub. Check the Actions tab in $repo.")
    }

    /** Code files in the repo (.ino and .py), for "Open from GitHub". */
    fun listCodeFiles(): List<String> {
        val tree = JSONObject(request("GET", "/repos/$repo/git/trees/${defaultBranch()}?recursive=1")).getJSONArray("tree")
        return (0 until tree.length()).map { tree.getJSONObject(it) }
            .filter { it.getString("type") == "blob" }
            .map { it.getString("path") }
            .filter { it.endsWith(".ino") || it.endsWith(".py") }
    }

    fun readFile(path: String): String {
        val json = JSONObject(request("GET", "/repos/$repo/contents/$path"))
        return String(Base64.decode(json.getString("content"), Base64.DEFAULT))
    }

    /** Saves [content] to [path] in the repo (creates or updates it). */
    fun writeFile(path: String, content: String, message: String) = putFile(path, content, message)

    private fun defaultBranch(): String =
        JSONObject(request("GET", "/repos/$repo")).optString("default_branch", "main")

    private fun putFile(path: String, content: String, message: String) {
        val sha = runCatching { JSONObject(request("GET", "/repos/$repo/contents/$path")).getString("sha") }.getOrNull()
        val body = JSONObject()
            .put("message", message)
            .put("content", Base64.encodeToString(content.toByteArray(), Base64.NO_WRAP))
        sha?.let { body.put("sha", it) }
        request("PUT", "/repos/$repo/contents/$path", body.toString())
    }

    private fun downloadAsset(id: Long): ByteArray {
        // The API answers with a redirect to a signed download URL, which must be fetched without our token.
        val conn = open("https://api.github.com/repos/$repo/releases/assets/$id", "GET")
        conn.setRequestProperty("Accept", "application/octet-stream")
        conn.instanceFollowRedirects = false
        val code = conn.responseCode
        if (code in 300..399) {
            val location = conn.getHeaderField("Location") ?: throw IOException("Download redirect missing.")
            conn.disconnect()
            val dl = URL(location).openConnection() as HttpURLConnection
            dl.connectTimeout = 15000
            dl.readTimeout = 30000
            if (dl.responseCode != 200) throw IOException("Download failed (HTTP ${dl.responseCode}).")
            return dl.inputStream.use { it.readBytes() }
        }
        if (code != 200) throw IOException("Download failed (HTTP $code).")
        return conn.inputStream.use { it.readBytes() }
    }

    private fun open(url: String, method: String): HttpURLConnection =
        (URL(url).openConnection() as HttpURLConnection).apply {
            requestMethod = method
            connectTimeout = 15000
            readTimeout = 30000
            setRequestProperty("Authorization", "Bearer $token")
            setRequestProperty("Accept", "application/vnd.github+json")
            setRequestProperty("X-GitHub-Api-Version", "2022-11-28")
            setRequestProperty("User-Agent", "PicoFlasher")
        }

    private fun request(method: String, path: String, body: String? = null): String {
        val conn = open("https://api.github.com$path", method)
        if (body != null) {
            conn.doOutput = true
            conn.setRequestProperty("Content-Type", "application/json")
            conn.outputStream.use { it.write(body.toByteArray()) }
        }
        val code = conn.responseCode
        val text = (if (code < 400) conn.inputStream else conn.errorStream)?.use { String(it.readBytes()) } ?: ""
        if (code >= 400) {
            val msg = runCatching { JSONObject(text).getString("message") }.getOrDefault(text.take(200))
            throw IOException(when (code) {
                401 -> "GitHub rejected the token. Check it in Settings."
                403 -> "The token can't do this ($msg). It needs Contents and Actions read/write on $repo."
                404 -> "Not found on GitHub ($path). Check the repo name and token access."
                else -> "GitHub error $code: $msg"
            })
        }
        return text
    }
}
