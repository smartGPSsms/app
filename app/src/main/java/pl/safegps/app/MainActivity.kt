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
        render()
        updater.check()
    }
    override fun onResume() { super.onResume(); store.prefs.registerOnSharedPreferenceChangeListener(listener); render(); updater.onResume() }
    override fun onPause() { store.prefs.unregisterOnSharedPreferenceChangeListener(listener); super.onPause() }
    private fun dp(n: Int) = (n * resources.displayMetrics.density + .5f).toInt()
    private fun text(value: String, size: Float = 16f) = TextView(this).apply { text = value; textSize = size; setPadding(0, dp(7), 0, dp(7)); root.addView(this) }
    private fun button(label: String, action: () -> Unit) { root.addView(Button(this).apply { text = label; isAllCaps = false; setOnClickListener { action() } }) }
    private fun toast(msg: String) = Toast.makeText(this, msg, Toast.LENGTH_LONG).show()
    private fun yes(v: Boolean) = if (v) "OK" else "BRAK"
    private fun appSettings() = startActivity(Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.parse("package:$packageName")))
    private fun confirm(title: String, msg: String, label: String, action: () -> Unit) {
        AlertDialog.Builder(this).setTitle(title).setMessage(msg).setNegativeButton("Anuluj", null).setPositiveButton(label) { _, _ -> action() }.show()
    }
    private fun render() {
        val scroll = ScrollView(this)
        root = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setPadding(dp(20), dp(12), dp(20), dp(24)) }
        scroll.addView(root); setContentView(scroll)
        if (Build.VERSION.SDK_INT >= 35) scroll.setOnApplyWindowInsetsListener { v, insets ->
            val b = insets.getInsets(android.view.WindowInsets.Type.systemBars() or android.view.WindowInsets.Type.displayCutout()); v.setPadding(b.left,b.top,b.right,b.bottom); insets
        }
        text("SafeGPS ${updater.version}", 30f)
        updater.bind(root)
        text("Jednostronne udostępnianie położenia na żądanie. Połączenie działa przez SMS. Brak serwera.")
        val now = PairProtocol.now()
        val pairs = store.all()
        text("Sprawdzam lokalizację", 22f)
        val viewers = pairs.filter { it.role == "VIEW" }
        if (viewers.isEmpty()) text("Nie masz jeszcze sparowanych telefonów.")
        for (p in viewers) renderViewer(p, now)
        for (p in pairs.filter { it.role == "PENDING" }) {
            text("Zaproszenie: ${p.name}\n${if (now <= p.expires) "Oczekuje na potwierdzenie SMS z telefonu B" else "Wygasło"}")
            if (now <= p.expires) button(if (showingInvite == p.id) "Ukryj kod QR" else "Pokaż kod QR") { showingInvite = if (showingInvite == p.id) null else p.id; render() }
            if (showingInvite == p.id && now <= p.expires) {
                val code = PairProtocol.Invite(p.id, p.key, p.ownNumber, p.expires).encode()
                try {
                    val bmp = BarcodeEncoder().encodeBitmap(code, BarcodeFormat.QR_CODE, 600, 600)
                    root.addView(ImageView(this).apply { setImageBitmap(bmp); adjustViewBounds = true; scaleType = ImageView.ScaleType.FIT_CENTER; layoutParams = LinearLayout.LayoutParams(-1, dp(270)); contentDescription = "Jednorazowy kod QR zaproszenia" })
                    text("Pokaż tylko osobie, którą zapraszasz. Ważność: do ${DateFormat.getTimeInstance().format(Date(p.expires * 1000))}.", 14f)
                } catch (_: Exception) { text("Nie udało się wygenerować kodu QR.") }
            }
            button("Anuluj zaproszenie") { store.remove(p.id); showingInvite = null; render() }
        }
        button("+ Dodaj telefon — wygeneruj QR") { newInvite() }
        text("Udostępniam lokalizację", 22f)
        val sharers = pairs.filter { it.role == "SHARE" }
        if (sharers.isEmpty()) text("Nikt nie ma dostępu do Twojej lokalizacji przez SafeGPS.")
        for (p in sharers) {
            text("${p.name}\n${p.number}\nDostęp: aktywny\n${p.event}")
            button("Ponów potwierdzenie parowania") { sendAck(p) }
            button("Cofnij dostęp: ${p.name}") { confirm("Cofnij udostępnianie", "Dalsze zapytania tego telefonu zostaną odrzucone. Cofnięcie działa lokalnie natychmiast.", "Cofnij") { revoke(p) } }
        }
        button("Skanuj QR opiekuna") { IntentIntegrator(this).setDesiredBarcodeFormats(IntentIntegrator.QR_CODE).setPrompt("Zeskanuj zaproszenie SafeGPS").setBeepEnabled(false).setOrientationLocked(false).initiateScan() }
        inviteToAccept?.let { inv ->
            text("Zaproszenie od ${inv.number}", 20f)
            text("Po zaakceptowaniu ten numer będzie mógł poprosić o Twoje położenie bez każdorazowego potwierdzenia. Możesz cofnąć zgodę w każdej chwili. SMS-y pozostają w Wiadomościach, a telefon informuje o pobieraniu pozycji.")
            button("Akceptuję udostępnianie") { accept(inv) }
            button("Odrzuć zaproszenie") { inviteToAccept = null; render() }
        }
        text("Uprawnienia i diagnostyka", 22f)
        text("SMS: ${yes(Platform.smsReady(this))}\nLokalizacja dokładna i w tle: ${yes(Platform.locationReady(this))}\nGPS włączony: ${yes(Platform.locationOn(this))}\nPowiadomienia: ${yes(Platform.noticeReady(this))}")
        button("1. Nadaj uprawnienia SMS (A i B)") { requestPermissions(arrayOf(Manifest.permission.RECEIVE_SMS, Manifest.permission.SEND_SMS), 11) }
        button("2. Lokalizacja dokładna (B)") { requestPermissions(arrayOf(Manifest.permission.ACCESS_FINE_LOCATION, Manifest.permission.ACCESS_COARSE_LOCATION), 12) }
        if (Build.VERSION.SDK_INT >= 29) button("3. Lokalizacja w tle — zawsze (B)") {
            if (!Platform.has(this, Manifest.permission.ACCESS_FINE_LOCATION)) toast("Najpierw nadaj dokładną lokalizację.")
            else if (Build.VERSION.SDK_INT == 29) requestPermissions(arrayOf(Manifest.permission.ACCESS_BACKGROUND_LOCATION), 13)
            else { toast("Uprawnienia → Lokalizacja → Zezwalaj zawsze."); appSettings() }
        }
        if (Build.VERSION.SDK_INT >= 33) button("4. Zezwól na powiadomienia (B)") { requestPermissions(arrayOf(Manifest.permission.POST_NOTIFICATIONS), 14) }
        button("Ustawienia systemowe aplikacji") { appSettings() }
        button("Odśwież") { render() }
        text("SMS-y nie są szyfrowane end-to-end. SafeGPS sprawdza podpis wiadomości i numer telefonu, ale operator oraz aplikacja SMS mogą odczytać współrzędne. Zapisujemy tylko ostatnią otrzymaną pozycję na telefonie A.", 14f)
    }
    private fun newInvite() {
        if (!Platform.smsReady(this)) { toast("Najpierw nadaj uprawnienia SMS."); return }
        val fields = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setPadding(dp(20),0,dp(20),0) }
        val own = EditText(this).apply { hint = "Twój numer, np. +48500100200"; inputType = InputType.TYPE_CLASS_PHONE; setText(store.ownNumber); fields.addView(this) }
        val name = EditText(this).apply { hint = "Nazwa telefonu B, np. Dziecko"; setSingleLine(true); filters = arrayOf(android.text.InputFilter.LengthFilter(60)); fields.addView(this) }
        val dialog = AlertDialog.Builder(this).setTitle("Nowe zaproszenie A → B").setView(fields).setNegativeButton("Anuluj", null).setPositiveButton("Generuj QR", null).create()
        dialog.setOnShowListener { dialog.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener {
            val number = own.text.toString().trim().replace(" ", "")
            if (!PairProtocol.validNumber(number) || name.text.toString().isBlank()) { toast("Podaj swój numer z +48 i nazwę telefonu B."); return@setOnClickListener }
            if (store.all().size >= 30) { toast("Limit 30 powiązań — usuń niepotrzebne."); return@setOnClickListener }
            store.ownNumber = number
            val p = PairStore.Pair(PairProtocol.randomHex(12), PairProtocol.randomHex(32), "PENDING", "", name.text.toString().trim(), expires = PairProtocol.now() + PairProtocol.INVITE_TTL, ownNumber = number)
            if (!store.save(p)) { toast("Błąd zapisu"); return@setOnClickListener }
            showingInvite = p.id; dialog.dismiss(); render()
        } }; dialog.show()
    }
    @Deprecated("Scanner integration uses activity result") override fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {
        val result = IntentIntegrator.parseActivityResult(requestCode, resultCode, data)
        if (result == null) { super.onActivityResult(requestCode, resultCode, data); return }
        val raw = result.contents ?: return
        val inv = PairProtocol.parseInvite(raw, PairProtocol.now())
        if (inv == null || store.revoked(inv.id) || store.get(inv.id) != null) { toast("Kod nieprawidłowy, wykorzystany lub wygasły."); return }
        inviteToAccept = inv; render()
    }
    private fun accept(inv: PairProtocol.Invite) {
        if (PairProtocol.parseInvite(inv.encode(), PairProtocol.now()) == null || store.revoked(inv.id) || store.get(inv.id) != null) { inviteToAccept = null; toast("Zaproszenie wygasło lub zostało wykorzystane."); render(); return }
        if (!Platform.smsReady(this) || !Platform.locationReady(this) || !Platform.noticeReady(this)) { toast("Nadaj uprawnienia SMS, dokładnej lokalizacji w tle i powiadomień. Następnie zaakceptuj ponownie."); return }
        if (store.all().size >= 30) { toast("Limit powiązań."); return }
        val p = PairStore.Pair(inv.id, inv.key, "SHARE", inv.number, "Opiekun", expires = inv.expires, event = "Zaakceptowano udostępnianie")
        if (!store.save(p)) { toast("Błąd zapisu zgody"); return }
        inviteToAccept = null; sendAck(p); render()
    }
    private fun sendAck(p: PairStore.Pair) {
        if (p.role != "SHARE" || PairProtocol.now() > p.expires) { toast("Czas zaproszenia upłynął. W razie braku pary wygeneruj nowe QR."); return }
        val ack = PairProtocol.packet("ACK", p.id, PairProtocol.randomHex(12), PairProtocol.now(), "-", p.key)
        toast(if (Platform.send(this, p.number, -1, ack.encode())) "Potwierdzenie przekazane do wysłania SMS. Sprawdź telefon A." else "Nie udało się wysłać potwierdzenia. Spróbuj ponownie.")
    }
    private fun renderViewer(p: PairStore.Pair, now: Long) {
        text("${p.name}\n${p.number}\n${p.event}", 17f)
        if (p.outstanding.isNotEmpty()) text(if (now - p.requested <= 300) "Oczekiwanie na odpowiedź — odśwież po chwili" else "Brak odpowiedzi — ponów zapytanie")
        val fix = PairProtocol.fix(p.result)
        if (fix != null) {
            val age = (now - p.resultTime).coerceAtLeast(0) + fix.age
            text("Ostatnia pozycja: ${fix.latitude}, ${fix.longitude}\nWiek: ${age}s | Dokładność: ${if (fix.accuracy >= 0) "${fix.accuracy} m" else "?"} | Bateria: ${if (fix.battery >= 0) "${fix.battery}%" else "?"}")
            button("Otwórz na mapie") { startActivity(Intent(Intent.ACTION_VIEW, Uri.parse("https://maps.google.com/?q=${fix.latitude},${fix.longitude}"))) }
        }
        button("Zlokalizuj przez SMS") { requestFix(p.id) }
        button("Usuń powiązanie") { confirm("Usuń powiązanie", "Usunąć dostęp i ostatnią pozycję? Telefon B otrzyma podpisane powiadomienie SMS o zakończeniu pary.", "Usuń") { revoke(p) } }
    }
    private fun requestFix(id: String) {
        val p = store.get(id)?.takeIf { it.role == "VIEW" } ?: return
        val now = PairProtocol.now()
        if (!Platform.smsReady(this)) { toast("Brak uprawnień SMS"); return }
        if (p.requested != 0L && now - p.requested < 60) { toast("Limit: jedno zapytanie na minutę."); return }
        val nonce = PairProtocol.randomHex(12)
        val packet = PairProtocol.packet("GPS", p.id, nonce, now, "-", p.key)
        if (!store.save(p.copy(outstanding = nonce, requested = now, event = "Wysłano zapytanie SMS"))) { toast("Błąd zapisu"); return }
        if (!Platform.send(this, p.number, -1, packet.encode())) { store.save(p.copy(event = "Nie udało się wysłać SMS")); toast("Błąd SMS") }
        render()
    }
    private fun revoke(p: PairStore.Pair) {
        if (!store.remove(p.id)) { toast("Błąd zapisu — spróbuj ponownie"); return }
        val packet = PairProtocol.packet("STOP", p.id, PairProtocol.randomHex(12), PairProtocol.now(), "-", p.key)
        val ok = Platform.send(this, p.number, -1, packet.encode())
        toast(if (ok) "Dostęp cofnięty lokalnie; SMS przekazany do wysłania." else "Dostęp cofnięty lokalnie; druga strona może nie otrzymać informacji.")
        render()
    }
    override fun onRequestPermissionsResult(requestCode: Int, permissions: Array<out String>, grantResults: IntArray) { super.onRequestPermissionsResult(requestCode, permissions, grantResults); render() }
}

