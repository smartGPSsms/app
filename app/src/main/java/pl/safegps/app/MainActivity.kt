package pl.safegps.app

import android.Manifest
import android.app.Activity
import android.app.AlertDialog
import android.content.Intent
import android.content.SharedPreferences
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.provider.Settings
import android.text.InputType
import android.telephony.PhoneNumberUtils
import android.telephony.SubscriptionManager
import android.telephony.TelephonyManager
import java.util.Locale
import android.view.WindowManager
import android.widget.*
import com.google.zxing.BarcodeFormat
import com.google.zxing.integration.android.IntentIntegrator
import com.journeyapps.barcodescanner.BarcodeEncoder
import java.text.DateFormat
import java.util.Date

class MainActivity : Activity() {
    private lateinit var updater: AppUpdater
    private lateinit var store: PairStore
    private lateinit var root: LinearLayout
    private val listener = SharedPreferences.OnSharedPreferenceChangeListener { _, key -> if (key?.startsWith("p_") == true) root.post { if (!isFinishing && !isDestroyed) render() } }
    private var inviteToAccept: PairProtocol.Invite? = null
    private var showingInvite: String? = null
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        window.addFlags(WindowManager.LayoutParams.FLAG_SECURE)
        store = PairStore(this); Platform.channel(this)
        updater = AppUpdater(this)
        val restored = savedInstanceState?.getString("pending_invite")
        if (restored != null) {
            inviteToAccept = PairProtocol.parseInviteInput(restored, PairProtocol.now())?.takeIf {
                !store.revoked(it.id) && store.get(it.id) == null
            }
        }
        if (savedInstanceState == null) readIncomingInvite(intent)
        render()
        updater.check()
    }
    override fun onSaveInstanceState(outState: Bundle) {
        super.onSaveInstanceState(outState)
        inviteToAccept?.let { outState.putString("pending_invite", it.encode()) }
    }
    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        readIncomingInvite(intent)
        render()
    }
    private fun readIncomingInvite(incoming: Intent?) {
        if (incoming?.action != Intent.ACTION_VIEW) return
        val raw = incoming.dataString ?: return
        // Do not keep the incoming capability in the activity's Intent.
        setIntent(Intent(this, MainActivity::class.java))
        receiveInvite(raw)
    }
    private fun receiveInvite(raw: String) {
        val inv = PairProtocol.parseInviteInput(raw, PairProtocol.now())
        if (inv == null || store.revoked(inv.id) || store.get(inv.id) != null) {
            toast("Zaproszenie nieprawidłowe, wykorzystane lub wygasłe.")
            return
        }
        inviteToAccept = inv
    }
    override fun onResume() { super.onResume(); store.prefs.registerOnSharedPreferenceChangeListener(listener); render(); updater.onResume() }
    override fun onPause() { store.prefs.unregisterOnSharedPreferenceChangeListener(listener); super.onPause() }
    private fun dp(n: Int) = (n * resources.displayMetrics.density + .5f).toInt()
    private fun text(value: String, size: Float = 16f) = TextView(this).apply { text = value; textSize = size; setPadding(0, dp(7), 0, dp(7)); root.addView(this) }
    private val accent = android.graphics.Color.rgb(23, 107, 89)
    private fun button(label: String, action: () -> Unit) {
        root.addView(Button(this).apply {
            text = label; isAllCaps = false; setOnClickListener { action() }
        }, LinearLayout.LayoutParams(-2, -2))
    }
    private fun iconButton(parent: LinearLayout, icon: Int, label: String, primary: Boolean = false, action: (android.view.View) -> Unit): ImageButton {
        val b = ImageButton(this).apply {
            setImageResource(icon)
            setColorFilter(if (primary) android.graphics.Color.WHITE else accent)
            contentDescription = label; tooltipText = label
            scaleType = ImageView.ScaleType.CENTER
            setPadding(dp(12), dp(12), dp(12), dp(12))
            val shape = android.graphics.drawable.GradientDrawable().apply {
                cornerRadius = dp(14).toFloat()
                setColor(if (primary) accent else android.graphics.Color.rgb(232, 241, 237))
            }
            background = android.graphics.drawable.RippleDrawable(
                android.content.res.ColorStateList.valueOf(0x22000000), shape, null)
            setOnClickListener { action(it) }
        }
        parent.addView(b, LinearLayout.LayoutParams(dp(48), dp(48)).apply { marginEnd = dp(6) })
        return b
    }
    private fun actionRow(content: (LinearLayout) -> Unit) {
        val row = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = android.view.Gravity.CENTER_VERTICAL
        }
        root.addView(row, LinearLayout.LayoutParams(-1, -2).apply { topMargin = dp(5) })
        content(row)
    }
    private fun phoneIdentity(row: LinearLayout, name: String, number: String) {
        row.addView(ImageView(this).apply {
            setImageResource(R.drawable.ic_sg_phone); contentDescription = null
            setColorFilter(accent)
        }, LinearLayout.LayoutParams(dp(28), dp(28)).apply { marginEnd = dp(10) })
        row.addView(LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            addView(TextView(this@MainActivity).apply {
                text = name; textSize = 18f; setTypeface(null, android.graphics.Typeface.BOLD)
            })
            if (number.isNotBlank()) addView(TextView(this@MainActivity).apply {
                text = number; textSize = 13f; setTextColor(0xff52645c.toInt())
            })
        }, LinearLayout.LayoutParams(0, -2, 1f))
    }
    private fun header() {
        actionRow { row ->
            iconButton(row, R.drawable.ic_sg_menu, "Menu") { anchor ->
                val menu = PopupMenu(this, anchor)
                menu.menu.add(0, 1, 0, "Ustawienia")
                menu.menu.add(0, 3, 1, "Historia udostępniania")
                menu.menu.add(0, 4, 2, "Diagnostyka SMS")
                menu.menu.add(0, 5, 3, "Diagnostyka systemu")
                menu.menu.add(0, 2, 4, "Aktualizacje")
                menu.setOnMenuItemClickListener { item ->
                    when (item.itemId) {
                        1 -> openSettings()
                        2 -> updater.check()
                        3 -> openHistory()
                        4 -> openDiagnostics()
                        5 -> openSystemDiagnostics()
                    }
                    true
                }
                menu.show()
            }
            row.addView(LinearLayout(this).apply {
                orientation = LinearLayout.VERTICAL
                addView(TextView(this@MainActivity).apply {
                    text = "SafeGPS"; textSize = 27f; setTypeface(null, android.graphics.Typeface.BOLD)
                })
                addView(TextView(this@MainActivity).apply { text = "v${updater.version}"; textSize = 12f })
            }, LinearLayout.LayoutParams(0, -2, 1f))
            iconButton(row, R.drawable.ic_sg_add_phone, "Dodaj telefon", true) { openAddPhone() }
        }
    }
    private fun openSettings() {
        AlertDialog.Builder(this).setTitle("Ustawienia")
            .setItems(arrayOf("Numer do parowania")) { _, _ -> manualNumber(false) }
            .setNegativeButton("Zamknij", null).show()
    }

    private fun openSystemDiagnostics() {
        val report = SystemDiagnostics.collect(this, updater.version)
        val scroll = ScrollView(this)
        val panel = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(20), dp(12), dp(20), dp(12))
        }
        scroll.addView(panel)
        fun heading(value: String) {
            panel.addView(TextView(this).apply {
                text = value; textSize = 17f
                setTypeface(null, android.graphics.Typeface.BOLD)
                setPadding(0, dp(14), 0, dp(6))
            })
        }
        fun line(value: String, color: Int? = null) {
            panel.addView(TextView(this).apply {
                text = value; textSize = 14f
                if (color != null) setTextColor(color)
                setPadding(0, dp(4), 0, dp(4))
            })
        }
        line(report.header)
        heading("Gotowość telefonu")
        for (check in report.checks) {
            val color = when (check.level) {
                SystemDiagnostics.Level.OK -> 0xff176b59.toInt()
                SystemDiagnostics.Level.PROBLEM -> 0xffb3261e.toInt()
                SystemDiagnostics.Level.WARN -> 0xff8a5700.toInt()
                SystemDiagnostics.Level.INFO -> null
            }
            line("${check.level.symbol} ${check.label}: ${check.detail}", color)
        }
        heading("Wykryte problemy i ostrzeżenia")
        if (report.problems.isEmpty()) line("Nie wykryto problemów w sprawdzanych ustawieniach.")
        else report.problems.forEach { line("${it.level.symbol} ${it.label}: ${it.detail}") }
        heading("Ostatni pomiar")
        report.measurement.forEach { line(it) }
        heading("Zakończenia procesu przez Androida")
        report.exits.forEach { line(it) }
        heading("Ostatnie zdarzenia SMS i GPS")
        if (report.events.isEmpty()) line("Brak zapisanych zdarzeń.")
        else report.events.forEach { line(it) }
        line("Raport nie wykonuje testowej lokalizacji ani nie wysyła SMS. Nie zawiera numerów, kluczy ani współrzędnych.")
        val dialog = AlertDialog.Builder(this).setTitle("Diagnostyka systemu")
            .setView(scroll).setNegativeButton("Zamknij", null)
            .setPositiveButton("Kopiuj do schowka", null).create()
        dialog.setOnShowListener {
            dialog.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener {
                getSystemService(android.content.ClipboardManager::class.java)
                    .setPrimaryClip(android.content.ClipData.newPlainText("SafeGPS diagnostyka systemu", report.asText()))
                toast("Skopiowano cały raport")
            }
        }
        dialog.show()
    }

    private fun openDiagnostics() {
        val events = store.diagnostics()
        val report = "SafeGPS v${updater.version} · Zwykły SMS\n" +
            if (events.isEmpty()) "Brak zdarzeń diagnostycznych." else events.joinToString("\n")
        AlertDialog.Builder(this).setTitle("Diagnostyka SMS").setMessage(report)
            .setNeutralButton("Kopiuj") { _, _ ->
                getSystemService(android.content.ClipboardManager::class.java)
                    .setPrimaryClip(android.content.ClipData.newPlainText("SafeGPS diagnostyka", report))
            }.setPositiveButton("Zamknij", null).show()
    }

    private fun openHistory() {
        val history = store.activityHistory()
        AlertDialog.Builder(this).setTitle("Historia udostępniania")
            .setMessage(if (history.isEmpty()) "Brak zapisanej aktywności." else history.joinToString("\n\n"))
            .setPositiveButton("Zamknij", null).show()
    }
    private fun toast(msg: String) = Toast.makeText(this, msg, Toast.LENGTH_LONG).show()
    private fun appSettings() = startActivity(Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.parse("package:$packageName")))
    private fun confirm(title: String, msg: String, label: String, action: () -> Unit) {
        AlertDialog.Builder(this).setTitle(title).setMessage(msg).setNegativeButton("Anuluj", null).setPositiveButton(label) { _, _ -> action() }.show()
    }
    private var showPhones = true
    private val expandedPhones = mutableSetOf<String>()

    private fun card(content: () -> Unit) {
        val parent = root
        val panel = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(16), dp(12), dp(16), dp(12))
            background = android.graphics.drawable.GradientDrawable().apply {
                setColor(android.graphics.Color.WHITE)
                cornerRadius = dp(16).toFloat()
                setStroke(dp(1), android.graphics.Color.rgb(222, 230, 226))
            }
        }
        parent.addView(panel, LinearLayout.LayoutParams(-1, -2).apply { bottomMargin = dp(12) })
        root = panel
        try { content() } finally { root = parent }
    }

    private fun heading(value: String, size: Float = 20f) {
        text(value, size).setTypeface(null, android.graphics.Typeface.BOLD)
    }

    private fun openAddPhone() {
        AlertDialog.Builder(this).setTitle("Dodaj telefon")
            .setItems(arrayOf("Wygeneruj QR — chcę sprawdzać położenie", "Skanuj QR — chcę udostępnić swoje położenie")) { _, which ->
                if (which == 0) { showPhones = true; newInvite() } else scanInvite()
            }.setNegativeButton("Anuluj", null).show()
    }

    private fun scanInvite() {
        IntentIntegrator(this).setDesiredBarcodeFormats(IntentIntegrator.QR_CODE)
            .setPrompt("Zeskanuj zaproszenie SafeGPS").setBeepEnabled(false)
            .setOrientationLocked(false).initiateScan()
    }

    private fun requestMissing(permissions: Array<String>, code: Int, includeGranted: Boolean = false) {
        val missing = permissions.filterNot { Platform.has(this, it) }
        if (missing.isEmpty()) return
        val history = getPreferences(MODE_PRIVATE)
        if (missing.any { history.getBoolean("asked_$it", false) && !shouldShowRequestPermissionRationale(it) }) {
            appSettings()
            return
        }
        history.edit().apply { missing.forEach { putBoolean("asked_$it", true) } }.apply()
        requestPermissions(if (includeGranted) permissions else missing.toTypedArray(), code)
    }

    private fun renderMissingPermissions(needsSharing: Boolean) {
        val actions = mutableListOf<Pair<String, () -> Unit>>()
        if (!Platform.smsReady(this)) {
            actions.add("Zezwól na SMS" to { requestMissing(arrayOf(Manifest.permission.RECEIVE_SMS, Manifest.permission.SEND_SMS), 11) })
        }
        if (needsSharing) {
            if (!Platform.has(this, Manifest.permission.ACCESS_FINE_LOCATION)) {
                actions.add("Zezwól na dokładną lokalizację" to { requestMissing(arrayOf(Manifest.permission.ACCESS_FINE_LOCATION, Manifest.permission.ACCESS_COARSE_LOCATION), 12, true) })
            } else if (Build.VERSION.SDK_INT >= 29 && !Platform.has(this, Manifest.permission.ACCESS_BACKGROUND_LOCATION)) {
                actions.add("Zezwól na lokalizację w tle" to {
                    if (Build.VERSION.SDK_INT == 29) requestMissing(arrayOf(Manifest.permission.ACCESS_BACKGROUND_LOCATION), 13)
                    else { toast("Uprawnienia → Lokalizacja → Zezwalaj zawsze."); appSettings() }
                })
            }
            if (!Platform.locationOn(this)) {
                actions.add("Włącz lokalizację telefonu" to { startActivity(Intent(Settings.ACTION_LOCATION_SOURCE_SETTINGS)) })
            }
            if (!Platform.noticeReady(this)) {
                actions.add("Włącz powiadomienia o lokalizacji" to {
                    if (Build.VERSION.SDK_INT >= 33 && !Platform.has(this, Manifest.permission.POST_NOTIFICATIONS)) {
                        requestMissing(arrayOf(Manifest.permission.POST_NOTIFICATIONS), 14)
                    } else {
                        val manager = Platform.channel(this)
                        val intent = if (!manager.areNotificationsEnabled()) Intent(Settings.ACTION_APP_NOTIFICATION_SETTINGS).putExtra(Settings.EXTRA_APP_PACKAGE, packageName)
                        else Intent(Settings.ACTION_CHANNEL_NOTIFICATION_SETTINGS).putExtra(Settings.EXTRA_APP_PACKAGE, packageName).putExtra(Settings.EXTRA_CHANNEL_ID, Platform.CHANNEL)
                        startActivity(intent)
                    }
                })
            }
        }
        if (actions.isNotEmpty()) card {
            heading("Wymagana konfiguracja", 18f)
            text("Włącz tylko brakujące uprawnienia lub funkcje.", 14f)
            actions.forEach { (label, action) -> button(label, action) }
        }
    }

    private fun render() {
        val scroll = ScrollView(this).apply { setBackgroundColor(android.graphics.Color.rgb(245, 247, 246)); isFillViewport = true }
        root = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setPadding(dp(16), dp(12), dp(16), dp(24)) }
        scroll.addView(root); setContentView(scroll)
        if (Build.VERSION.SDK_INT >= 35) scroll.setOnApplyWindowInsetsListener { v, insets ->
            val b = insets.getInsets(android.view.WindowInsets.Type.systemBars() or android.view.WindowInsets.Type.displayCutout()); v.setPadding(b.left,b.top,b.right,b.bottom); insets
        }
        header()
        val now = PairProtocol.now()
        val pairs = store.all()
        val viewers = pairs.filter { it.role == "VIEW" }.sortedBy { it.name.lowercase() }
        val pending = pairs.filter { it.role == "PENDING" }
        val sharers = pairs.filter { it.role == "SHARE" }
        actionRow { row ->
            row.addView(TextView(this).apply {
                text = "Moje telefony (${viewers.size})"; textSize = 20f
                setTypeface(null, android.graphics.Typeface.BOLD)
            }, LinearLayout.LayoutParams(0, -2, 1f))
            iconButton(row, if (showPhones) R.drawable.ic_sg_up else R.drawable.ic_sg_down,
                if (showPhones) "Zwiń telefony" else "Pokaż telefony") { showPhones = !showPhones; render() }
        }
        if (showPhones) {
            if (viewers.isEmpty()) card { text("Nie masz jeszcze sparowanych telefonów. Użyj ikony dodawania telefonu na górze.") }
            for (p in viewers) card { renderViewer(p, now) }
            if (pending.isNotEmpty()) heading("Zaproszenia (${pending.size})", 18f)
            for (p in pending) card { renderPending(p, now) }
        }
        // Sharing is always visible when active, even if the viewer list is collapsed.
        if (sharers.isNotEmpty()) {
            heading("Udostępniam lokalizację (${sharers.size})")
            for (p in sharers) card { renderSharingPhone(p, now) }
        } else {
            text("Nie udostępniasz nikomu swojej lokalizacji.", 14f)
        }
        renderConsentMigration(sharers.filter { !it.historyConsentReviewed && !it.allowHistory })
        renderMissingPermissions(sharers.isNotEmpty() || inviteToAccept != null)
        inviteToAccept?.let { inv -> card {
            heading("Zaproszenie od ${inv.number}")
            text("Po zaakceptowaniu ten numer będzie mógł poprosić o Twoje położenie bez każdorazowego potwierdzenia i zapisywać odebrane pozycje lokalnie w historii na mapie (maks. 90 dni i 500 odczytów). Nie jest to śledzenie ciągłe. Telefon informuje o pobieraniu pozycji, a historia udostępniania jest dostępna w menu SafeGPS. Komunikacja odbywa się zwykłymi SMS-ami. Dostęp możesz cofnąć w każdej chwili. Oba telefony powinny używać aktualnej wersji SafeGPS.")
            button("Akceptuję udostępnianie") { accept(inv) }
            button("Odrzuć zaproszenie") { inviteToAccept = null; render() }
        } }
        heading("Aktualizacje", 18f)
        updater.bind(root)
        text("SMS-y nie są szyfrowane end-to-end. SafeGPS sprawdza podpis i numer telefonu; operator i aplikacja SMS mogą odczytać współrzędne. Za zgodą podczas parowania telefon A zapisuje historię odebranych pozycji do 90 dni (500 odczytów).", 13f)
    }

    private fun renderSharingPhone(p: PairStore.Pair, now: Long) {
        val row = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = android.view.Gravity.TOP
        }
        phoneIdentity(row, p.name, p.number)
        iconButton(row, R.drawable.ic_sg_more, "Opcje telefonu ${p.name}") { overflow ->
            val popup = PopupMenu(this, overflow, android.view.Gravity.END)
            popup.menu.add(0, 3, 0, "Zmień nazwę")
            if (now <= p.expires) popup.menu.add(0, 1, 1, "Ponów potwierdzenie parowania")
            popup.menu.add(0, 2, 2, "Cofnij dostęp")
            popup.setOnMenuItemClickListener { item ->
                // Re-read the current record so stale menu actions cannot affect a removed pair.
                val current = store.get(p.id)?.takeIf { it.role == "SHARE" }
                if (current != null) {
                    when (item.itemId) {
                        3 -> renamePhone(current.id)
                        1 -> sendAck(current)
                        2 -> confirm("Cofnij udostępnianie", "Dalsze zapytania tego telefonu zostaną odrzucone. Cofnięcie działa lokalnie natychmiast.", "Cofnij") {
                            store.get(current.id)?.takeIf { it.role == "SHARE" }?.let { revoke(it) }
                        }
                    }
                }
                true
            }
            popup.show()
        }
        root.addView(row)
    }

    // Show once per existing relationship until the person makes an explicit choice.
    // Previously accepted history permissions are kept, and a refusal leaves the old scope intact.
    private fun renderConsentMigration(unreviewed: List<PairStore.Pair>) {
        if (unreviewed.isEmpty()) return
        card {
            heading("Aktualizacja zakresu udostępniania", 18f)
            text("SafeGPS obsługuje teraz historię lokalizacji. Potwierdź, czy dotychczasowi opiekunowie mogą zapisywać kolejne odebrane pozycje na mapie (maks. 90 dni i 500 odczytów na telefon). Odczyty nadal są wykonywane na żądanie z powiadomieniem. Bez zgody pozostaje dotychczasowy zakres — tylko ostatnia pozycja.", 14f)
            for (p in unreviewed) {
                heading("${p.name} · ${p.number}", 15f)
                button("Potwierdź nowy zakres") { reviewExistingConsent(p.id, true) }
                button("Pozostaw dotychczasowy zakres") { reviewExistingConsent(p.id, false) }
            }
        }
    }

    private fun reviewExistingConsent(id: String, allow: Boolean) {
        val p = store.get(id)?.takeIf { it.role == "SHARE" && !it.historyConsentReviewed && !it.allowHistory } ?: return
        if (!store.save(p.copy(allowHistory = allow, historyConsentReviewed = true))) {
            toast("Nie udało się zapisać decyzji")
            return
        }
        store.audit(p, if (allow) "Potwierdzono rozszerzony zakres udostępniania z historią lokalizacji"
            else "Zachowano dotychczasowy zakres udostępniania bez historii")
        render()
    }

    private fun renderPending(p: PairStore.Pair, now: Long) {
        heading(p.name, 18f)
        text(if (now <= p.expires) "Oczekuje na potwierdzenie SMS z telefonu B" else "Zaproszenie wygasło", 14f)
        actionRow { row ->
            if (now <= p.expires) iconButton(row, R.drawable.ic_sg_qr, if (showingInvite == p.id) "Ukryj kod QR" else "Pokaż kod QR") {
                showingInvite = if (showingInvite == p.id) null else p.id; render()
            }
            iconButton(row, R.drawable.ic_sg_close, "Anuluj zaproszenie") {
                confirm("Anuluj zaproszenie", "Usunąć to zaproszenie?", "Anuluj zaproszenie") {
                    store.remove(p.id); showingInvite = null; render()
                }
            }
        }
        if (showingInvite == p.id && now <= p.expires) {
            val code = PairProtocol.inviteUrl(PairProtocol.Invite(p.id, p.key, p.ownNumber, p.expires, p.modelAck))
            try {
                val bmp = BarcodeEncoder().encodeBitmap(code, BarcodeFormat.QR_CODE, 600, 600)
                root.addView(ImageView(this).apply { setImageBitmap(bmp); adjustViewBounds = true; scaleType = ImageView.ScaleType.FIT_CENTER; layoutParams = LinearLayout.LayoutParams(-1, dp(270)); contentDescription = "Jednorazowy kod QR zaproszenia" })
                text("Skanuj zwykłym aparatem lub w SafeGPS. Jeśli aplikacji nie ma, strona umożliwi instalację. Pokaż tylko zaproszonej osobie. Ważność: do ${DateFormat.getTimeInstance().format(Date(p.expires * 1000))}.", 14f)
            } catch (_: Exception) { text("Nie udało się wygenerować kodu QR.") }
        }
    }

    private fun normalizeOwnNumber(raw: String): String? {
        val trimmed = raw.trim().replace(" ", "").replace("-", "")
        if (PairProtocol.validNumber(trimmed)) return trimmed
        val country = try {
            val tm = getSystemService(TelephonyManager::class.java)
            val sub = SubscriptionManager.getDefaultSmsSubscriptionId()
            val sim = if (SubscriptionManager.isValidSubscriptionId(sub)) tm.createForSubscriptionId(sub) else tm
            sim.simCountryIso.orEmpty().ifBlank { sim.networkCountryIso.orEmpty() }
        } catch (_: Exception) { "" }
        if (country.isBlank()) return null
        return PhoneNumberUtils.formatNumberToE164(trimmed, country.uppercase(Locale.ROOT))
            ?.takeIf { PairProtocol.validNumber(it) }
    }

    @Suppress("DEPRECATION")
    private fun simNumber(): String? {
        if (!Platform.has(this, Manifest.permission.READ_PHONE_NUMBERS)) return null
        return try {
            val sub = SubscriptionManager.getDefaultSmsSubscriptionId()
            if (!SubscriptionManager.isValidSubscriptionId(sub)) return null
            val raw = if (Build.VERSION.SDK_INT >= 33)
                getSystemService(SubscriptionManager::class.java).getPhoneNumber(sub)
            else getSystemService(TelephonyManager::class.java).createForSubscriptionId(sub).line1Number
            normalizeOwnNumber(raw.orEmpty())
        } catch (_: Exception) { null }
    }

    private fun newInvite() {
        if (!Platform.smsReady(this)) { toast("Najpierw nadaj uprawnienia SMS."); return }
        if (store.all().size >= 30) { toast("Limit 30 powiązań — usuń niepotrzebne."); return }
        val number = simNumber() ?: store.ownNumber.takeIf { PairProtocol.validNumber(it) }
        if (number != null) { generateInvite(number); return }
        if (Platform.has(this, Manifest.permission.READ_PHONE_NUMBERS)) { manualNumber(); return }
        AlertDialog.Builder(this).setTitle("Twój numer telefonu")
            .setMessage("SafeGPS może odczytać numer domyślnej karty SMS za Twoją zgodą. Numer jest potrzebny, aby drugi telefon mógł wysłać potwierdzenie parowania. Możesz też podać go ręcznie.")
            .setPositiveButton("Odczytaj automatycznie") { _, _ ->
                requestPermissions(arrayOf(Manifest.permission.READ_PHONE_NUMBERS), 15)
            }
            .setNeutralButton("Wpisz ręcznie") { _, _ -> manualNumber() }
            .setNegativeButton("Anuluj", null).show()
    }

    private fun manualNumber(create: Boolean = true) {
        val input = EditText(this).apply {
            hint = "np. +48500100200"
            inputType = InputType.TYPE_CLASS_PHONE
            setText(store.ownNumber)
        }
        val dialog = AlertDialog.Builder(this).setTitle("Numer karty używanej do SMS")
            .setMessage("Nie udało się odczytać numeru. Podaj go tylko raz. Przy dwóch kartach SIM wybierz numer domyślny do wysyłania SMS.")
            .setView(input).setNegativeButton("Anuluj", null).setPositiveButton(if (create) "Zapisz i generuj QR" else "Zapisz", null).create()
        dialog.setOnShowListener { dialog.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener {
            val number = normalizeOwnNumber(input.text.toString())
            if (number == null) { toast("Podaj poprawny numer, najlepiej z prefiksem kraju."); return@setOnClickListener }
            dialog.dismiss(); if (create) generateInvite(number) else { store.ownNumber = number; render() }
        } }
        dialog.show()
    }

    private fun generateInvite(number: String) {
        if (!Platform.smsReady(this) || !PairProtocol.validNumber(number)) return
        if (store.all().size >= 30) { toast("Limit 30 powiązań — usuń niepotrzebne."); return }
        store.ownNumber = number
        val p = PairStore.Pair(PairProtocol.randomHex(12), PairProtocol.randomHex(32), "PENDING", "", "Nowy telefon",
            expires = PairProtocol.now() + PairProtocol.INVITE_TTL, ownNumber = number, modelAck = true)
        if (!store.save(p)) { toast("Błąd zapisu"); return }
        showPhones = true; showingInvite = p.id; render()
    }

    private fun renamePhone(id: String) {
        val p = store.get(id)?.takeIf { it.role in setOf("VIEW", "SHARE") } ?: return
        val input = EditText(this).apply {
            setSingleLine(true); filters = arrayOf(android.text.InputFilter.LengthFilter(60))
            setText(p.name); selectAll()
        }
        val dialog = AlertDialog.Builder(this).setTitle("Zmień nazwę telefonu").setView(input)
            .setNegativeButton("Anuluj", null).setPositiveButton("Zapisz", null).create()
        dialog.setOnShowListener { dialog.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener {
            val name = input.text.toString().trim()
            if (name.isBlank()) { toast("Podaj nazwę."); return@setOnClickListener }
            val current = store.get(id)?.takeIf { it.role == p.role }
            if (current == null || !store.save(current.copy(name = name))) { toast("Nie udało się zapisać nazwy."); return@setOnClickListener }
            dialog.dismiss(); render()
        } }
        dialog.show()
    }

    @Deprecated("Scanner integration uses activity result") override fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {
        val result = IntentIntegrator.parseActivityResult(requestCode, resultCode, data)
        if (result == null) { super.onActivityResult(requestCode, resultCode, data); return }
        val raw = result.contents ?: return
        receiveInvite(raw); render()
    }
    private fun accept(inv: PairProtocol.Invite) {
        if (PairProtocol.parseInvite(inv.encode(), PairProtocol.now()) == null || store.revoked(inv.id) || store.get(inv.id) != null) { inviteToAccept = null; toast("Zaproszenie wygasło lub zostało wykorzystane."); render(); return }
        if (!Platform.smsReady(this) || !Platform.locationReady(this) || !Platform.noticeReady(this)) { toast("Nadaj uprawnienia SMS, dokładnej lokalizacji w tle i powiadomień. Następnie zaakceptuj ponownie."); return }
        if (store.all().size >= 30) { toast("Limit powiązań."); return }
        val p = PairStore.Pair(inv.id, inv.key, "SHARE", inv.number, "Opiekun", expires = inv.expires, event = "Zaakceptowano udostępnianie z historią", modelAck = inv.modelAck, allowHistory = true, historyConsentReviewed = true)
        if (!store.save(p)) { toast("Błąd zapisu zgody"); return }
        store.audit(p, "Udzielono zgody na udostępnianie lokalizacji wraz z historią")
        inviteToAccept = null; sendAck(p); render()
    }
    private fun sendAck(p: PairStore.Pair) {
        if (p.role != "SHARE" || PairProtocol.now() > p.expires) { toast("Czas zaproszenia upłynął. W razie braku pary wygeneruj nowe QR."); return }
        val model = Build.MODEL.orEmpty().ifBlank { "Telefon" }
        val maker = Build.MANUFACTURER.orEmpty()
        val label = if (maker.isBlank() || model.startsWith(maker, ignoreCase = true)) model else "$maker $model"
        val payload = if (p.modelAck) PairProtocol.modelPayload(label) else "-"
        val ack = PairProtocol.packet("ACK", p.id, PairProtocol.randomHex(12), PairProtocol.now(), payload, p.key)
        toast(if (Platform.send(this, p.number, -1, ack.encode())) "Potwierdzenie przekazane do wysłania SMS. Sprawdź telefon A." else "Nie udało się wysłać potwierdzenia. Spróbuj ponownie.")
    }
    private fun renderViewer(p: PairStore.Pair, now: Long) {
        val fix = PairProtocol.fix(p.result)
        val expanded = p.id in expandedPhones
        actionRow { row ->
            row.addView(TextView(this).apply {
                text = p.name
                textSize = 17f
                setTypeface(null, android.graphics.Typeface.BOLD)
                maxLines = 2
                ellipsize = android.text.TextUtils.TruncateAt.END
            }, LinearLayout.LayoutParams(0, -2, 1f).apply { marginEnd = dp(6) })
            fun compact(icon: Int, label: String, primary: Boolean = false, action: (android.view.View) -> Unit): ImageButton {
                return iconButton(row, icon, label, primary, action).apply {
                    // Preserve 48dp touch targets, reduce spacing between actions.
                    layoutParams = (layoutParams as LinearLayout.LayoutParams).apply { marginEnd = dp(2) }
                }
            }
            compact(R.drawable.ic_sg_locate, "Zlokalizuj ${p.name}", true) { requestFix(p.id) }
            compact(R.drawable.ic_sg_map, "Pokaż na mapie") {
                if (fix != null) startActivity(Intent(Intent.ACTION_VIEW, Uri.parse("https://maps.google.com/?q=${fix.latitude},${fix.longitude}")))
            }.apply {
                isEnabled = fix != null
                alpha = if (fix != null) 1f else 0.4f
                if (fix == null) contentDescription = "Mapa — brak zapisanej pozycji"
            }
            compact(R.drawable.ic_sg_history, "Historia lokalizacji ${p.name}") {
                startActivity(Intent(this, LocationHistoryActivity::class.java).putExtra("pair_id", p.id))
            }
            compact(if (expanded) R.drawable.ic_sg_up else R.drawable.ic_sg_down,
                if (expanded) "Ukryj szczegóły" else "Szczegóły telefonu") {
                if (expanded) expandedPhones.remove(p.id) else expandedPhones.add(p.id)
                render()
            }
        }
        if (expanded) {
            actionRow { row ->
                row.addView(TextView(this).apply {
                    text = p.number
                    textSize = 14f
                    setTextColor(0xff52645c.toInt())
                }, LinearLayout.LayoutParams(0, -2, 1f))
                iconButton(row, R.drawable.ic_sg_more, "Opcje telefonu ${p.name}") { anchor ->
                    val popup = PopupMenu(this, anchor, android.view.Gravity.END)
                    popup.menu.add(0, 1, 0, "Zmień nazwę")
                    popup.menu.add(0, 2, 1, "Usuń powiązanie")
                    popup.setOnMenuItemClickListener { item ->
                        val current = store.get(p.id)?.takeIf { it.role == "VIEW" }
                        if (current != null) when (item.itemId) {
                            1 -> renamePhone(current.id)
                            2 -> confirm("Usuń powiązanie", "Usunąć dostęp, ostatnią pozycję i historię? Drugi telefon otrzyma podpisane powiadomienie SMS.", "Usuń") {
                                store.get(current.id)?.takeIf { it.role == "VIEW" }?.let { revoke(it) }
                            }
                        }
                        true
                    }
                    popup.show()
                }
            }
            if (fix != null) {
                val age = (now - p.resultTime).coerceAtLeast(0) + fix.age
                val ageText = when { age < 60 -> "${age}s temu"; age < 3600 -> "${age / 60} min temu"; age < 86400 -> "${age / 3600} godz. temu"; else -> "${age / 86400} dni temu" }
                text("Ostatnia pozycja: $ageText · Bateria: ${if (fix.battery >= 0) "${fix.battery}%" else "?"}", 14f)
            } else text("Brak zapisanej pozycji", 14f)
            if (p.event.isNotBlank()) text(p.event, 14f)
            if (p.outstanding.isNotEmpty()) text(if (now - p.requested <= 300) "Oczekiwanie na odpowiedź SMS" else "Możesz ponowić zapytanie — brak odpowiedzi", 14f)
            text("Kanał: zwykły SMS", 14f)
            if (fix != null) text("Współrzędne: ${fix.latitude}, ${fix.longitude}\nDokładność: ${if (fix.accuracy >= 0) "${fix.accuracy} m" else "?"}", 14f)
        }
    }
    private fun requestFix(id: String) {
        val p = store.get(id)?.takeIf { it.role == "VIEW" } ?: return
        val now = PairProtocol.now()
        if (!Platform.smsReady(this)) { toast("Brak uprawnień SMS"); return }
        if (p.requested != 0L && now - p.requested < 60) { toast("Limit: jedno zapytanie na minutę."); return }
        val nonce = PairProtocol.randomHex(12)
        val packet = PairProtocol.packet("GPS", p.id, nonce, now, "-", p.key)
        if (!store.save(p.copy(outstanding = nonce, requested = now, event = "Wysłano zapytanie SMS"))) { toast("Błąd zapisu"); return }
        val ok = Platform.send(this, p.number, -1, packet.encode())
        store.diagnostic("TX GPS: " + if (ok) "przekazano do API" else "błąd API")
        if (!ok) { store.get(p.id)?.let { store.save(it.copy(outstanding = "", event = "Nie udało się wysłać SMS")) }; toast("Błąd SMS") }
        render()
    }
    private fun revoke(p: PairStore.Pair) {
        if (!store.remove(p.id)) { toast("Błąd zapisu — spróbuj ponownie"); return }
        val packet = PairProtocol.packet("STOP", p.id, PairProtocol.randomHex(12), PairProtocol.now(), "-", p.key)
        if (p.role == "SHARE") store.audit(p, "Cofnięto zgodę na udostępnianie")
        val ok = Platform.send(this, p.number, -1, packet.encode())
        toast(if (ok) "Dostęp cofnięty lokalnie; SMS przekazany do wysłania." else "Dostęp cofnięty lokalnie; druga strona może nie otrzymać informacji.")
        render()
    }
    override fun onRequestPermissionsResult(requestCode: Int, permissions: Array<out String>, grantResults: IntArray) { super.onRequestPermissionsResult(requestCode, permissions, grantResults); render()
        if (requestCode == 15) { val number = simNumber(); if (number != null) generateInvite(number) else manualNumber() }
    }
}

