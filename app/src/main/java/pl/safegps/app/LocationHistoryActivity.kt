package pl.safegps.app

import android.app.Activity
import android.app.AlertDialog
import android.content.SharedPreferences
import android.content.Intent
import android.graphics.Color
import android.graphics.Typeface
import android.os.Build
import android.os.Bundle
import android.view.Gravity
import android.view.View
import android.view.WindowManager
import android.widget.*
import org.maplibre.android.MapLibre
import org.maplibre.android.annotations.MarkerOptions
import org.maplibre.android.camera.CameraUpdateFactory
import org.maplibre.android.geometry.LatLng
import org.maplibre.android.geometry.LatLngBounds
import org.maplibre.android.maps.MapView
import org.maplibre.android.maps.MapLibreMap
import java.text.DateFormat
import java.util.Date

/** Opened only from the viewer's explicit History action. Never requests a new fix. */
@Suppress("DEPRECATION")
class LocationHistoryActivity : Activity() {
    private lateinit var store: PairStore
    private lateinit var id: String
    private lateinit var list: LinearLayout
    private lateinit var summary: TextView
    private lateinit var mapFrame: FrameLayout
    private lateinit var mapStatus: TextView
    private var mapView: MapView? = null
    private var map: MapLibreMap? = null
    private var mapReady = false
    private var days = 7L
    private var points = emptyList<PairStore.HistoryPoint>()
    private val accent = 0xff176b59.toInt()
    private val listener = SharedPreferences.OnSharedPreferenceChangeListener { _, key ->
        if (key == "p_$id" || key == "locations_$id") list.post {
            if (!isFinishing && !isDestroyed) refresh()
        }
    }
    private fun dp(n: Int) = (n * resources.displayMetrics.density + .5f).toInt()
    private fun label(value: String, size: Float, color: Int = 0xff20362d.toInt()) = TextView(this).apply {
        text = value; textSize = size; setTextColor(color)
    }
    private fun date(time: Long) = DateFormat.getDateTimeInstance(DateFormat.MEDIUM, DateFormat.SHORT).format(Date(time * 1000))
    private fun position(p: PairStore.HistoryPoint) = LatLng(p.fix.latitude.coerceIn(-85.051128, 85.051128), p.fix.longitude)

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        window.addFlags(WindowManager.LayoutParams.FLAG_SECURE)
        id = intent.getStringExtra("pair_id") ?: run { finish(); return }
        store = PairStore(this)
        val pair = store.get(id)?.takeIf { it.role == "VIEW" } ?: run { finish(); return }
        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(16),dp(10),dp(16),dp(12))
            setBackgroundColor(0xfff5f7f6.toInt())
        }
        setContentView(root)
        if (Build.VERSION.SDK_INT >= 35) root.setOnApplyWindowInsetsListener { v, insets ->
            val b = insets.getInsets(android.view.WindowInsets.Type.systemBars() or android.view.WindowInsets.Type.displayCutout())
            v.setPadding(b.left + dp(16), b.top + dp(10), b.right + dp(16), b.bottom + dp(12)); insets
        }
        val bar = LinearLayout(this).apply { gravity = Gravity.CENTER_VERTICAL }
        val back = ImageButton(this).apply {
            setImageResource(android.R.drawable.ic_media_previous); contentDescription = "Wróć"
            setOnClickListener { finish() }
        }
        bar.addView(back, LinearLayout.LayoutParams(dp(48),dp(48)))
        bar.addView(LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            addView(label("Historia lokalizacji",22f).apply { setTypeface(null,Typeface.BOLD) })
            addView(label(pair.name,14f))
        }, LinearLayout.LayoutParams(0,-2,1f))
        bar.addView(ImageButton(this).apply {
            setImageResource(R.drawable.ic_sg_more); contentDescription = "Opcje historii"
            setOnClickListener { anchor ->
                val menu = PopupMenu(this@LocationHistoryActivity, anchor)
                menu.menu.add("Wyczyść historię")
                menu.setOnMenuItemClickListener {
                    AlertDialog.Builder(this@LocationHistoryActivity).setTitle("Wyczyść historię")
                        .setMessage("Usunąć zapisane odczyty tego telefonu? Ostatnia pozycja pozostanie na głównym ekranie.")
                        .setNegativeButton("Anuluj",null).setPositiveButton("Usuń") { _,_ -> if (store.clearLocations(this@LocationHistoryActivity.id)) refresh() else Toast.makeText(this@LocationHistoryActivity, "Nie udało się wyczyścić historii", Toast.LENGTH_SHORT).show() }.show()
                    true
                }
                menu.show()
            }
        },LinearLayout.LayoutParams(dp(48),dp(48)))
        root.addView(bar)
        val periods = arrayOf("24 godziny","7 dni","30 dni","Wszystkie")
        val values = longArrayOf(1,7,30,90)
        val filter = Spinner(this).apply {
            adapter = ArrayAdapter(this@LocationHistoryActivity, android.R.layout.simple_spinner_dropdown_item, periods)
            setSelection(1)
        }
        root.addView(filter,LinearLayout.LayoutParams(-1,dp(48)))
        summary = label("",13f,0xff52645c.toInt())
        root.addView(summary,LinearLayout.LayoutParams(-1,-2))
        mapFrame = FrameLayout(this).apply { setBackgroundColor(0xffe6eeea.toInt()) }
        root.addView(mapFrame,LinearLayout.LayoutParams(-1,0,1.2f).apply { topMargin=dp(8) })
        mapStatus = label("Mapa ładuje się po wybraniu historii z zapisanymi punktami.",13f).apply {
            gravity=Gravity.CENTER; setPadding(dp(10),dp(10),dp(10),dp(10))
            setBackgroundColor(0xfff5f7f6.toInt())
        }
        mapFrame.addView(mapStatus,FrameLayout.LayoutParams(-1,-1))
        root.addView(label("OpenFreeMap · © OpenMapTiles · © OpenStreetMap contributors",10f).apply {
            setOnClickListener { startActivity(Intent(Intent.ACTION_VIEW, android.net.Uri.parse("https://openfreemap.org/"))) }
        })
        root.addView(label("Mapa online pobiera obszary mapy. Odczyty pozostają w aplikacji.",11f,0xff52645c.toInt()))
        root.addView(label("Zapisane odczyty",17f).apply { setTypeface(null,Typeface.BOLD); setPadding(0,dp(9),0,dp(4)) })
        list = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        root.addView(ScrollView(this).apply { addView(list) },LinearLayout.LayoutParams(-1,0,1f))
        filter.onItemSelectedListener = object : AdapterView.OnItemSelectedListener {
            override fun onItemSelected(parent: AdapterView<*>?, view: View?, position: Int, itemId: Long) {
                days = values[position]; refresh()
            }
            override fun onNothingSelected(parent: AdapterView<*>?) {}
        }
        if (store.locations(id).isNotEmpty()) initMap(savedInstanceState)
        refresh()
    }

    private fun initMap(state: Bundle?) {
        if (mapView != null) return
        try {
            MapLibre.getInstance(this)
            val mv = MapView(this)
            mapView = mv
            mapFrame.addView(mv,0,FrameLayout.LayoutParams(-1,-1))
            mv.onCreate(state)
            mv.getMapAsync { ready ->
                if (isFinishing || isDestroyed) return@getMapAsync
                map = ready
                ready.setStyle("https://tiles.openfreemap.org/styles/liberty") {
                    if (!isFinishing && !isDestroyed) {
                        mapReady = true; mapStatus.visibility = View.GONE; drawMap()
                    }
                }
            }
            mapStatus.text = "Ładowanie mapy…"
            mapStatus.postDelayed({
                if (!mapReady && !isFinishing && !isDestroyed) mapStatus.text = "Mapa niedostępna lub trwa ładowanie. Odczyty są dostępne poniżej."
            },15000)
        } catch (_: Exception) {
            mapStatus.text = "Mapa niedostępna. Odczyty są dostępne poniżej."
        }
    }

    private fun refresh() {
        if (store.get(id)?.role != "VIEW") { finish(); return }
        val all = store.locations(id)
        val cutoff = PairProtocol.now() - days * 86400
        points = all.filter { it.measured >= cutoff }
        summary.text = "${points.size} odczytów w wybranym okresie · maks. 90 dni / 500"
        list.removeAllViews()
        if (points.isEmpty()) {
            list.addView(label(if (all.isEmpty()) "Brak historii. Zapis rozpoczyna się od kolejnego odczytu po zaakceptowaniu zakresu udostępniania obejmującego historię. Przy istniejącej parze sprawdź, czy na drugim telefonie potwierdzono nowy zakres. Oba telefony muszą mieć aktualną wersję." else "Brak odczytów w wybranym okresie.",14f))
        }
        points.forEachIndexed { index, p ->
            val card = LinearLayout(this).apply {
                orientation = LinearLayout.VERTICAL
                setPadding(dp(12),dp(10),dp(12),dp(10))
                background = android.graphics.drawable.GradientDrawable().apply {
                    setColor(Color.WHITE); cornerRadius=dp(12).toFloat(); setStroke(dp(1),0xffdce5e0.toInt())
                }
                addView(label("#${points.size-index}  ${date(p.measured)}",15f,accent).apply { setTypeface(null,Typeface.BOLD) })
                val battery = if (p.fix.battery >= 0) "${p.fix.battery}%" else "?"
                val accuracy = if (p.fix.accuracy >= 0) "${p.fix.accuracy} m" else "?"
                addView(label("Dokładność: $accuracy · Bateria: $battery",13f))
                addView(label("Odebrano: ${date(p.received)}",12f))
                addView(label(String.format(java.util.Locale.US,"%.6f, %.6f",p.fix.latitude,p.fix.longitude),12f))
                setOnClickListener { map?.animateCamera(CameraUpdateFactory.newLatLngZoom(position(p),16.0)) }
            }
            list.addView(card,LinearLayout.LayoutParams(-1,-2).apply { bottomMargin=dp(7) })
        }
        if (all.isEmpty()) {
            mapStatus.text = "Brak zapisanych odczytów"
            mapStatus.visibility=View.VISIBLE
        } else if (mapView == null) {
            // New data while this screen is open: initialize only now.
            initMap(null); mapView?.onStart(); mapView?.onResume()
        }
        drawMap()
    }

    private fun drawMap() {
        val m=map ?: return
        if (!mapReady) return
        m.clear()
        if (points.isEmpty()) {
            mapStatus.text="Brak odczytów w tym okresie"; mapStatus.visibility=View.VISIBLE; return
        }
        mapStatus.visibility=View.GONE
        points.asReversed().forEachIndexed { index,p ->
            m.addMarker(MarkerOptions().position(position(p)).title("#${index+1} · ${date(p.measured)}")
                .snippet("Dokładność: ${p.fix.accuracy} m · Bateria: ${p.fix.battery}%"))
        }
        val coords=points.map { position(it) }.distinct()
        try {
            if (coords.size == 1) m.moveCamera(CameraUpdateFactory.newLatLngZoom(coords.first(),15.0))
            else m.moveCamera(CameraUpdateFactory.newLatLngBounds(LatLngBounds.Builder().includes(coords).build(),dp(45)))
        } catch (_: Exception) {
            m.moveCamera(CameraUpdateFactory.newLatLngZoom(position(points.first()),15.0))
        }
    }
    override fun onStart() { super.onStart(); mapView?.onStart() }
    override fun onResume() {
        super.onResume(); mapView?.onResume()
        if (::store.isInitialized && ::list.isInitialized) { store.prefs.registerOnSharedPreferenceChangeListener(listener); refresh() }
    }
    override fun onPause() {
        if (::store.isInitialized) store.prefs.unregisterOnSharedPreferenceChangeListener(listener)
        mapView?.onPause(); super.onPause()
    }
    override fun onStop() { mapView?.onStop(); super.onStop() }
    override fun onLowMemory() { super.onLowMemory(); mapView?.onLowMemory() }
    override fun onSaveInstanceState(outState: Bundle) { super.onSaveInstanceState(outState); mapView?.onSaveInstanceState(outState) }
    override fun onDestroy() { mapView?.onDestroy(); mapView=null; map=null; super.onDestroy() }
}
