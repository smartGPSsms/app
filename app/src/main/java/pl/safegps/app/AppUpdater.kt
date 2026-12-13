package pl.safegps.app

import android.app.Activity
import android.content.Intent
import android.content.pm.PackageInfo
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.provider.Settings
import android.widget.ImageButton
import android.widget.LinearLayout
import android.widget.TextView
import androidx.core.content.FileProvider
import org.json.JSONObject
import java.io.ByteArrayOutputStream
import java.io.File
import java.net.HttpURLConnection
import java.net.URL
import java.security.MessageDigest
import java.util.Locale

/** Checks public release metadata only. Download/install requires a local user action. */
class AppUpdater(private val activity: Activity) {
    private companion object {
        const val API = "https://api.github.com/repos/smartGPSsms/app/releases/latest"
        const val MAX_APK = 100L * 1024 * 1024
        const val MAX_JSON = 1024L * 1024
        val TAG = Regex("v[0-9]{1,9}\\.[0-9]{1,9}\\.[0-9]{1,9}")
    }
    private data class Release(val tag: String, val size: Long, val digest: String?)
    private var release: Release? = null
    private var busy = false
    private var status = "Sprawdzanie aktualizacji…"
    private var label: TextView? = null
    private var checkButton: ImageButton? = null
    private var installButton: ImageButton? = null
    private var pending: File? = null
    private var waitingForPermission = false
    private val dir get() = File(activity.cacheDir, "updates")
    @Suppress("DEPRECATION")
    private val current: PackageInfo get() = activity.packageManager.getPackageInfo(activity.packageName, 0)
    val version: String get() = current.versionName ?: "?"

    fun bind(root: LinearLayout) {
        label = TextView(activity).apply { textSize = 16f; root.addView(this) }
        val row = LinearLayout(activity).apply { orientation = LinearLayout.HORIZONTAL }
        root.addView(row, LinearLayout.LayoutParams(-1, -2))
        fun action(icon: Int, description: String, click: () -> Unit): ImageButton {
            val size = (48 * activity.resources.displayMetrics.density + .5f).toInt()
            return ImageButton(activity).apply {
                setImageResource(icon); contentDescription = description; tooltipText = description
                setOnClickListener { click() }
                row.addView(this, LinearLayout.LayoutParams(size, size))
            }
        }
        checkButton = action(R.drawable.ic_sg_refresh, "Sprawdź aktualizacje") { check() }
        installButton = action(R.drawable.ic_sg_download, "Zainstaluj aktualizację") { download() }
        paint()
    }
    private fun paint() {
        label?.text = status
        checkButton?.isEnabled = !busy && !waitingForPermission
        installButton?.visibility = if (release != null) android.view.View.VISIBLE else android.view.View.GONE
        installButton?.contentDescription = "Zainstaluj aktualizację ${release?.tag.orEmpty()}"
        installButton?.tooltipText = installButton?.contentDescription
        installButton?.isEnabled = !busy && !waitingForPermission
    }
    private fun alive() = !activity.isFinishing && !activity.isDestroyed
    private fun ui(action: () -> Unit) = activity.runOnUiThread { if (alive()) action() }
    private fun fail(e: Exception) { busy = false; status = "Aktualizacja: ${e.message ?: "nieznany błąd"}"; paint() }
    private fun versionParts(s: String): List<Int>? {
        val v = if (s.startsWith("v")) s else "v$s"
        return if (TAG.matches(v)) v.drop(1).split('.').map { it.toInt() } else null
    }
    private fun newer(a: String, b: String): Boolean {
        val x = versionParts(a) ?: return false; val y = versionParts(b) ?: return false
        for (i in 0..2) if (x[i] != y[i]) return x[i] > y[i]
        return false
    }
    // Follow HTTPS redirects explicitly, rejecting downgrade to HTTP.
    private fun connect(url: String): HttpURLConnection {
        var next = URL(url)
        repeat(6) {
            require(next.protocol == "https") { "Odrzucono niezabezpieczony adres" }
            val c = next.openConnection() as HttpURLConnection
            try {
                c.instanceFollowRedirects = false
                c.connectTimeout = 15000; c.readTimeout = 30000
                c.setRequestProperty("User-Agent", "smartGPSsms-updater")
                val code = c.responseCode
                if (code in listOf(301, 302, 303, 307, 308)) {
                    val location = c.getHeaderField("Location") ?: error("Brak adresu przekierowania")
                    next = URL(next, location); c.disconnect()
                } else return c
            } catch (e: Exception) { c.disconnect(); throw e }
        }
        error("Za dużo przekierowań")
    }
    private fun read(url: String, max: Long, allow404: Boolean = false): ByteArray? {
        val c = connect(url)
        try {
            if (allow404 && c.responseCode == 404) return null
            require(c.responseCode == 200) { "GitHub HTTP ${c.responseCode}" }
            return c.inputStream.use { input ->
                val out = ByteArrayOutputStream(); val buf = ByteArray(8192); var total = 0L
                while (true) { val n = input.read(buf); if (n < 0) break; total += n; require(total <= max) { "Plik zbyt duży" }; out.write(buf, 0, n) }
                out.toByteArray()
            }
        } finally { c.disconnect() }
    }
    fun check() {
        if (busy || waitingForPermission) return
        busy = true; release = null; status = "Sprawdzanie aktualizacji…"; paint()
        val installed = version
        Thread {
            try {
                val data = read(API, MAX_JSON, true)
                if (data == null) { ui { busy = false; status = "Brak opublikowanego wydania APK"; paint() }; return@Thread }
                val json = JSONObject(data.toString(Charsets.UTF_8)); val tag = json.getString("tag_name")
                require(TAG.matches(tag) && !json.optBoolean("draft") && !json.optBoolean("prerelease")) { "Nieprawidłowe wydanie" }
                var found: Release? = null
                if (newer(tag, installed)) {
                    val assets = json.getJSONArray("assets")
                    for (i in 0 until assets.length()) {
                        val a = assets.getJSONObject(i)
                        if (a.optString("name") == "smartGPSsms.apk" && a.optString("state") == "uploaded") {
                            val size = a.getLong("size"); require(size in 1..MAX_APK) { "Nieprawidłowy rozmiar APK" }
                            val digest = a.optString("digest").takeIf { it.matches(Regex("sha256:[0-9a-fA-F]{64}")) }?.substringAfter(':')
                            found = Release(tag, size, digest); break
                        }
                    }
                    require(found != null) { "Nowsze wydanie nie zawiera APK" }
                }
                ui { busy = false; release = found; status = if (found != null) "Dostępna aktualizacja $tag" else "Zainstalowana wersja: $installed — aktualna"; paint() }
            } catch (e: Exception) { ui { fail(e) } }
        }.start()
    }
    private fun download() {
        val r = release ?: return
        if (busy || waitingForPermission) return
        busy = true; status = "Pobieranie ${r.tag}…"; paint()
        Thread {
            val file = File(dir, "smartGPSsms-${r.tag}.apk")
            try {
                require(dir.isDirectory || dir.mkdirs()) { "Nie można utworzyć katalogu aktualizacji" }
                val base = "https://github.com/smartGPSsms/app/releases/download/${r.tag}/"
                val expected = r.digest ?: run {
                    val sums = read(base + "SHA256SUMS.txt", 8192L) ?: error("Brak sumy kontrolnej")
                    val line = sums.toString(Charsets.UTF_8).lineSequence().map { it.trim() }.firstOrNull { it.matches(Regex("[0-9a-fA-F]{64}\\s+\\*?smartGPSsms\\.apk")) } ?: error("Brak sumy APK")
                    line.take(64)
                }
                val md = MessageDigest.getInstance("SHA-256"); var total = 0L
                val c = connect(base + "smartGPSsms.apk")
                try {
                    require(c.responseCode == 200) { "Pobieranie HTTP ${c.responseCode}" }
                    c.inputStream.use { input -> file.outputStream().use { out ->
                        val buf = ByteArray(65536)
                        while (true) {
                            val n = input.read(buf); if (n < 0) break
                            total += n; require(total <= r.size && total <= MAX_APK) { "Przekroczono rozmiar APK" }
                            md.update(buf, 0, n); out.write(buf, 0, n)
                        }
                    } }
                } finally { c.disconnect() }
                require(total == r.size && hex(md.digest()).equals(expected, true)) { "Niezgodna suma SHA-256 lub rozmiar APK" }
                verify(file, r)
                ui { busy = false; status = "APK zweryfikowany. Potwierdź instalację w Androidzie."; paint(); requestInstall(file) }
            } catch (e: Exception) { file.delete(); ui { fail(e) } }
        }.start()
    }
    private fun hex(bytes: ByteArray) = bytes.joinToString("") { String.format(Locale.ROOT, "%02x", it.toInt() and 255) }
    @Suppress("DEPRECATION")
    private fun code(p: PackageInfo): Long = if (Build.VERSION.SDK_INT >= 28) p.longVersionCode else p.versionCode.toLong()
    @Suppress("DEPRECATION")
    private fun signers(p: PackageInfo): Set<String> {
        val signatures = if (Build.VERSION.SDK_INT >= 28) p.signingInfo?.apkContentsSigners else p.signatures
        return signatures?.map { hex(MessageDigest.getInstance("SHA-256").digest(it.toByteArray())) }?.toSet().orEmpty()
    }
    @Suppress("DEPRECATION")
    private fun verify(file: File, r: Release) {
        val flags = if (Build.VERSION.SDK_INT >= 28) PackageManager.GET_SIGNING_CERTIFICATES else PackageManager.GET_SIGNATURES
        val pm = activity.packageManager
        val installed = pm.getPackageInfo(activity.packageName, flags)
        val candidate = pm.getPackageArchiveInfo(file.absolutePath, flags) ?: error("APK nie jest prawidłowym pakietem")
        require(candidate.packageName == installed.packageName) { "Niezgodny identyfikator aplikacji" }
        require(candidate.versionName == r.tag.drop(1) && code(candidate) > code(installed)) { "Niezgodna lub starsza wersja APK" }
        val a = signers(installed); val b = signers(candidate)
        require(a.isNotEmpty() && a == b) { "Inny podpis APK — aktualizacja odrzucona" }
    }
    private fun requestInstall(file: File) {
        try {
            if (!activity.packageManager.canRequestPackageInstalls()) {
                pending = file; waitingForPermission = true
                status = "Zezwól na instalowanie aktualizacji z SafeGPS i wróć."; paint()
                activity.startActivity(Intent(Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES, Uri.parse("package:${activity.packageName}")))
                return
            }
            openInstaller(file)
        } catch (e: Exception) { pending = null; waitingForPermission = false; fail(e) }
    }
    fun onResume() {
        if (!waitingForPermission) return
        waitingForPermission = false
        val file = pending; pending = null
        if (file != null && file.isFile && activity.packageManager.canRequestPackageInstalls()) {
            try { openInstaller(file) } catch (e: Exception) { fail(e) }
        } else { status = "Nie nadano zgody na instalację. Możesz spróbować ponownie."; paint() }
    }
    @Suppress("DEPRECATION")
    private fun openInstaller(file: File) {
        val uri = FileProvider.getUriForFile(activity, "${activity.packageName}.updates", file)
        val intent = Intent(Intent.ACTION_INSTALL_PACKAGE).apply {
            data = uri; addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
            clipData = android.content.ClipData.newRawUri("APK", uri)
        }
        activity.startActivity(intent)
        status = "Instalator uruchomiony — zatwierdź aktualizację."; paint()
    }
}
