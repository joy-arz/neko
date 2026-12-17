package dev.localreels.app

import androidx.core.content.edit

import androidx.core.net.toUri

import android.app.Application
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import android.provider.Settings
import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.core.content.FileProvider
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import kotlinx.coroutines.*
import okhttp3.OkHttpClient
import okhttp3.Request
import org.json.JSONObject
import java.io.File
import java.security.MessageDigest
import java.util.concurrent.TimeUnit

private const val repo = "joy-arz/neko"
private const val maxBytes = 60L * 1024 * 1024

internal data class Upgrade(val version: String, val apk: File)

internal class Updates(private val app: Application) : AndroidViewModel(app) {
    private val prefs = app.getSharedPreferences("updates", 0)
    private val client by lazy { OkHttpClient.Builder().followSslRedirects(false)
        .callTimeout(3, TimeUnit.MINUTES).build() }
    var enabled by mutableStateOf(prefs.getBoolean("auto", true))
        private set
    var message by mutableStateOf("")
        private set
    var running by mutableStateOf(false)
        private set
    var ready by mutableStateOf<Upgrade?>(null)
        private set
    var prompt by mutableStateOf(false)

    fun enable(value: Boolean) {
        enabled = value
        prefs.edit { putBoolean("auto", value) }
        if (value) automatic()
    }

    private val cachedApk get() = File(app.cacheDir, "updates/Neko.apk")

    fun automatic() {
        if (running || ready != null) return
        val version = prefs.getString("pendingVersion", null)
        val digest = prefs.getString("pendingDigest", null)
        val due = System.currentTimeMillis() - prefs.getLong("last", 0) !in 0L..86400000L
        if (version == null || digest == null) {
            if (enabled && due) checkNow()
            return
        }
        running = true
        viewModelScope.launch {
            val restored = withContext(Dispatchers.IO) {
                try {
                    require(cachedApk.length() in 1..maxBytes)
                    val sha = MessageDigest.getInstance("SHA-256")
                    cachedApk.inputStream().use { input ->
                        val buffer = ByteArray(65536)
                        while (true) {
                            val count = input.read(buffer)
                            if (count < 0) break
                            sha.update(buffer, 0, count)
                        }
                    }
                    require(sha.digest().joinToString("") { "%02x".format(it) } == digest)
                    verifyArchive(cachedApk, version)
                    Upgrade(version, cachedApk)
                } catch (_: Exception) {
                    cachedApk.delete()
                    prefs.edit { remove("pendingVersion").remove("pendingDigest") }
                    null
                }
            }
            running = false
            if (restored != null) {
                ready = restored
                message = "Nekö ${restored.version} is ready."
                prompt = prefs.getBoolean("installRequested", false)
            }
            if (!prompt && enabled && due) checkNow()
        }
    }

    fun requestInstall(value: Boolean) {
        prefs.edit { putBoolean("installRequested", value) }
        prompt = value
    }

    fun checkNow() {
        if (running) return
        running = true
        message = "Checking GitHub…"
        viewModelScope.launch {
            try {
                val upgrade = withContext(Dispatchers.IO) { fetch() }
                ready = upgrade
                prompt = upgrade != null
                message = if (upgrade == null) "You have the latest version." else "Nekö ${upgrade.version} is ready."
                prefs.edit { putLong("last", System.currentTimeMillis()) }
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                message = "Couldn’t check or verify the update. Try again later."
            } finally { running = false }
        }
    }

    @Suppress("DEPRECATION")
    private fun fetch(): Upgrade? {
        val request = Request.Builder().url("https://api.github.com/repos/$repo/releases/latest")
            .header("Accept", "application/vnd.github+json").build()
        val release = client.newCall(request).execute().use {
            check(it.isSuccessful)
            JSONObject(it.body!!.string())
        }
        val tag = release.getString("tag_name")
        require(Regex("""v[0-9]+\.[0-9]+\.[0-9]+""").matches(tag))
        val version = tag.drop(1)
        fun number(s: String) = s.split('.').fold(0L) { acc, v -> acc * 1000 + v.toInt().also { require(it in 0..999) } }
        if (number(version) <= number(BuildConfig.VERSION_NAME)) return null
        val abi = Build.SUPPORTED_ABIS.first { it == "arm64-v8a" || it == "armeabi-v7a" }
        val name = "Neko-$abi.apk"
        val assets = release.getJSONArray("assets")
        val asset = (0 until assets.length()).map { assets.getJSONObject(it) }.single { it.getString("name") == name }
        val size = asset.getLong("size")
        require(size in 1..maxBytes)
        val directory = File(app.cacheDir, "updates").apply { mkdirs() }
        val temp = File(directory, "pending.apk")
        val sha = MessageDigest.getInstance("SHA-256")
        try {
            val url = "https://github.com/$repo/releases/download/$tag/$name"
            client.newCall(Request.Builder().url(url).build()).execute().use { response ->
                check(response.isSuccessful)
                response.body!!.byteStream().use { input ->
                    temp.outputStream().use { output ->
                        val buffer = ByteArray(65536)
                        var total = 0L
                        while (true) {
                            val count = input.read(buffer)
                            if (count < 0) break
                            total += count
                            require(total <= size)
                            sha.update(buffer, 0, count)
                            output.write(buffer, 0, count)
                        }
                        require(total == size)
                    }
                }
            }
            val digest = sha.digest().joinToString("") { "%02x".format(it) }
            require(asset.getString("digest") == "sha256:$digest")
            verifyArchive(temp, version)
            val file = File(directory, "Neko.apk")
            check(temp.renameTo(file))
            prefs.edit { putString("pendingVersion", version).putString("pendingDigest", digest)
                .putBoolean("installRequested", false) }
            return Upgrade(version, file)
        } finally { temp.delete() }
    }

    @Suppress("DEPRECATION")
    private fun verifyArchive(temp: File, version: String) {
        val pm = app.packageManager
        val installed = pm.getPackageInfo(app.packageName, PackageManager.GET_SIGNATURES)
        val next = requireNotNull(pm.getPackageArchiveInfo(temp.path, PackageManager.GET_SIGNATURES))
        require(next.packageName == app.packageName && next.versionName == version &&
            next.versionCode > installed.versionCode)
        val signatures = requireNotNull(installed.signatures)
        require(signatures.isNotEmpty() && signatures.contentEquals(next.signatures))
    }

    fun failedInstall() { message = "Couldn’t open the Android installer. Check your install permissions." }
}

@Composable
internal fun UpdateSettings(updates: Updates) {
    val context = LocalContext.current
    Text("Nekö ${BuildConfig.VERSION_NAME}", style = MaterialTheme.typography.titleMedium)
    Row(verticalAlignment = Alignment.CenterVertically) {
        Text("Check GitHub automatically", Modifier.weight(1f))
        Switch(updates.enabled, onCheckedChange = updates::enable)
    }
    Text("Checks once a day when you open the app. New versions download automatically. Android asks before installing.")
    if (updates.message.isNotEmpty()) Text(updates.message, color = MaterialTheme.colorScheme.secondary)
    OutlinedButton(enabled = !updates.running, onClick = {
        if (updates.ready != null) install(context, updates) else updates.checkNow()
    }) { Text(if (updates.ready == null) "Check for updates" else "Install update") }
}

private fun install(context: android.content.Context, updates: Updates) {
    val apk = updates.ready?.apk ?: return
    try {
        if (!context.packageManager.canRequestPackageInstalls()) {
            updates.requestInstall(true)
            context.startActivity(Intent(Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES, "package:${context.packageName}".toUri()))
            return
        }
        val uri = FileProvider.getUriForFile(context, "${context.packageName}.updates", apk)
        context.startActivity(Intent(Intent.ACTION_VIEW).setDataAndType(uri, "application/vnd.android.package-archive")
            .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION))
        updates.requestInstall(false)
    } catch (_: RuntimeException) { updates.failedInstall() }
}

@Composable
internal fun UpdatePrompt(updates: Updates) {
    val upgrade = updates.ready ?: return
    val context = LocalContext.current
    if (updates.prompt) AlertDialog(onDismissRequest = { updates.requestInstall(false) },
        title = { Text("Update to Nekö ${upgrade.version}?") },
        text = { Text("The download is verified. If Android asks for permission, allow installation from Nekö and tap Install again.") },
        confirmButton = { TextButton(onClick = { install(context, updates) }) { Text("Install") } },
        dismissButton = { TextButton(onClick = { updates.requestInstall(false) }) { Text("Later") } })
}
