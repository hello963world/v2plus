package com.hamkar.v2plus.ui

import android.Manifest
import android.app.Activity
import android.content.BroadcastReceiver
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.ActivityInfo
import android.content.pm.PackageManager
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import android.net.VpnService
import android.os.Build
import android.os.Bundle
import android.view.Menu
import android.view.MenuItem
import android.view.Surface
import android.view.View
import android.widget.ImageView
import android.text.Editable
import android.text.TextWatcher
import android.widget.EditText
import android.widget.TextView
import android.widget.Toast
import androidx.appcompat.app.ActionBarDrawerToggle
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity
import androidx.appcompat.widget.SwitchCompat
import androidx.core.app.ActivityCompat
import androidx.core.content.ContextCompat
import androidx.core.view.GravityCompat
import androidx.drawerlayout.widget.DrawerLayout
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import com.github.jorgecastilloprz.ConnectButtonState
import com.github.jorgecastilloprz.FABProgressCircle
import com.google.android.material.floatingactionbutton.FloatingActionButton
import com.google.android.material.bottomnavigation.BottomNavigationView
import com.google.android.material.button.MaterialButtonToggleGroup
import com.google.android.material.navigation.NavigationView
import com.google.android.material.progressindicator.LinearProgressIndicator
import com.hamkar.v2plus.MainApplication
import com.hamkar.v2plus.R
import com.hamkar.v2plus.bg.VPNService
import com.hamkar.v2plus.core.AppState
import com.hamkar.v2plus.core.Breadcrumbs
import com.hamkar.v2plus.core.CoreBridge
import com.hamkar.v2plus.core.DefaultNetworkMonitor
import com.hamkar.v2plus.core.SelectionRestore
import com.hamkar.v2plus.core.log.AppLog
import com.hamkar.v2plus.data.ProtectedTime
import com.hamkar.v2plus.data.RecentLocations
import com.hamkar.v2plus.data.SettingsStore
import com.hamkar.v2plus.types.ServerConfig
import com.hamkar.v2plus.ui.ConnectButtonVisual.cancelConnectVisual
import com.hamkar.v2plus.ui.ConnectButtonVisual.installConnectVisual
import com.hamkar.v2plus.ui.ConnectButtonVisual.setConnectVisualState

/**
 * Main screen: server list, connect FAB, drawer and toolbar actions.
 * Implements [SubscriptionFlows.Host] so the workflow object can drive the UI.
 */
class MainActivity : AppCompatActivity(),
    NavigationView.OnNavigationItemSelectedListener,
    SubscriptionFlows.Host {

    private lateinit var drawerLayout: DrawerLayout
    private lateinit var navigationView: NavigationView
    private lateinit var recyclerView: RecyclerView
    private lateinit var progressOverlay: View
    private lateinit var overlayText: TextView
    private lateinit var connProgress: LinearProgressIndicator
    private var toolbarRef: androidx.appcompat.widget.Toolbar? = null

    private var adapter: ConfigAdapter? = null
    private var listClickable: Boolean = true

    // VPN Locations presentation: Recommended/All tab + search query.
    private var locationsTab = LocationsLogic.Tab.RECOMMENDED
    private var locationsQuery = ""
    private val searchHandler = android.os.Handler(android.os.Looper.getMainLooper())
    private var pendingSearch: Runnable? = null

    // List-loading UX: skeleton shimmer shown only while the list is
    // empty (first load); identity signature of the last rendered
    // list so the staggered entrance runs on real list changes only.
    private var skeletonView: View? = null
    private var skeletonAnimator: android.animation.ObjectAnimator? = null
    private var lastListSignature: Int? = null

    private var savedOrientation: Int = ActivityInfo.SCREEN_ORIENTATION_UNSPECIFIED

    // ExpressVPN-style home: session timer/traffic + panel switching.
    private var homePanel: View? = null
    private var locationsPanel: View? = null
    private var bottomNav: BottomNavigationView? = null

    /**
     * Depth of the programmatic bottom-nav selection sync currently
     * in flight (0 = none). Setting `selectedItemId` re-enters the
     * item-selected listener through MenuBuilder dispatch
     * (performItemAction dispatches even for the already-checked
     * item), so the sync needs exactly one owner at a time.
     *
     * This is a counter, not the boolean the v1.2.8 guard used: a
     * nested [showPanel] invoked while a sync is dispatching must
     * not clear the guard on its way out — with a boolean, the
     * nested call's `finally` reset it while the outer
     * performItemAction was still on the stack, and any further
     * dispatch in that chain ran unguarded. The v1.2.8-beta.1 build
     * shipped a showPanel whose selection sync had no working guard
     * at all and died with exactly this StackOverflowError cycle
     * (showPanel -> MenuBuilder -> listener -> showPanel -> …,
     * entered from the Selected Location card tap; deobfuscated
     * against mapping-1.2.8-beta.1.txt). While the depth is > 0 the
     * listener is a no-op that returns true so the item still gets
     * checked, and a re-entrant showPanel only updates panel
     * visibility — the in-flight outer call owns the selection.
     */
    private var panelSyncDepth = 0

    /**
     * Theme this instance was created with. The layout (light/dark)
     * is chosen once in onCreate; the Settings dark-mode switch
     * recreates only SettingsActivity, so without the onResume
     * guard this activity kept rendering the old theme underneath
     * until some unrelated recreation.
     */
    private var createdWithDark: Boolean = false
    private var sessionStartedAtMs: Long = 0L
    private var lastBarsKey: String = ""
    private var sessionRxBaseline: Long = -1L
    private var sessionTxBaseline: Long = -1L

    // P1 (perf audit 2026-12-05): refreshHome() used to redo the whole
    // home screen on every 1 Hz tick — ~17 findViewById tree walks,
    // three FlagResolver.resolve calls, an MMKV decode of the
    // protected-week buckets and an O(all-configs) recent-server hash,
    // every second, for outputs that only change on events. The home
    // views are now bound once into [homeViews]; the per-second path
    // ([refreshHomeTick]) updates only the timer text and the live
    // protected total/bars, and the full recompute ([refreshHome])
    // runs on events: connect/disconnect, selection change, config
    // rebuild, resume.
    private var homeViews: HomeViews? = null

    /** Protected-week buckets as of the last full refresh; the tick
     *  adds the live session on top instead of re-decoding per second. */
    private var cachedWeekBuckets: List<Long> = emptyList()
    private var cachedWeekTotalSec: Long = 0L
    private var cachedWeekStampMs: Long = 0L

    /** Last hero state applied, so the background is re-set on change only. */
    private var lastHeroDrawable: Int? = null

    /** Visible panel, tracked for the status-bar appearance. */
    private var locationsShown: Boolean = false

    /** Cached home-screen view references, bound once per activity. */
    private class HomeViews(
        val status: TextView,
        val hero: View?,
        val timer: TextView?,
        val sessionValue: TextView?,
        val sessionSub: TextView?,
        val timeBars: android.widget.LinearLayout?,
        val selectedName: TextView?,
        val selectedFlag: ImageView?,
        val selectedBrandRow: View?,
        val selectedBrandIcon: ImageView?,
        val selectedBrand: TextView?,
        val selectedIpRow: View?,
        val selectedIp: TextView?,
        val protocolValue: TextView?,
        val mapName: TextView?,
        val mapFlag: ImageView?,
        val mapSub: TextView?,
        val mapView: WorldMapView?,
        val mapPin: ImageView?,
        val smartName: TextView?,
        val smartSub: TextView?,
        val recentName: TextView?,
        val recentSub: TextView?,
        val securitySub: TextView?,
    )

    private fun bindHomeViews(): HomeViews? {
        homeViews?.let { return it }
        val status = findViewById<TextView>(R.id.connection_status) ?: return null
        return HomeViews(
            status = status,
            hero = findViewById(R.id.home_hero),
            timer = findViewById(R.id.connection_timer),
            sessionValue = findViewById(R.id.home_session_value),
            sessionSub = findViewById(R.id.home_session_sub),
            timeBars = findViewById(R.id.home_time_bars),
            selectedName = findViewById(R.id.home_selected_name),
            selectedFlag = findViewById(R.id.home_selected_flag),
            selectedBrandRow = findViewById(R.id.home_selected_brand_row),
            selectedBrandIcon = findViewById(R.id.home_selected_brand_icon),
            selectedBrand = findViewById(R.id.home_selected_brand),
            selectedIpRow = findViewById(R.id.home_selected_ip_row),
            selectedIp = findViewById(R.id.home_selected_ip),
            protocolValue = findViewById(R.id.home_protocol_value),
            mapName = findViewById(R.id.home_map_name),
            mapFlag = findViewById(R.id.home_map_flag),
            mapSub = findViewById(R.id.home_map_sub),
            mapView = findViewById(R.id.home_map_view),
            mapPin = findMapPin(),
            smartName = findViewById(R.id.home_smart_name),
            smartSub = findViewById(R.id.home_smart_sub),
            recentName = findViewById(R.id.home_recent_name),
            recentSub = findViewById(R.id.home_recent_sub),
            securitySub = findViewById(R.id.home_security_sub),
        ).also { homeViews = it }
    }

    /**
     * The map pin has no id in the layout (it is pure decoration);
     * it is the ImageView sibling of the world map inside the map
     * card's FrameLayout.
     */
    private fun findMapPin(): ImageView? {
        val mapView = findViewById<View>(R.id.home_map_view) ?: return null
        val parent = mapView.parent as? android.view.ViewGroup ?: return null
        for (i in 0 until parent.childCount) {
            val child = parent.getChildAt(i)
            if (child is ImageView && child !== mapView) return child
        }
        return null
    }

    /** ISO alpha-2 code of the country the map pin currently marks. */
    private var mapAnchorIso: String? = null

    /** Endpoint host a server-IP resolution is in flight for, if any. */
    private var ipResolveHost: String? = null

    /**
     * Resolves the connected server's endpoint host once per
     * connection (off the main thread — DNS can block) and stores
     * the outcome in AppState for refreshHome. A failed resolution
     * is recorded too (host set, IP null), so a dead resolver does
     * not make every refreshHome retry for the whole session.
     */
    private fun ensureConnectedServerIp(host: String) {
        if (ipResolveHost == host) return
        ipResolveHost = host
        Thread {
            val ip = ServerEndpointInfo.destinationIpForHost(host)
            SubscriptionFlows.runOnUi {
                if (ipResolveHost == host) ipResolveHost = null
                // The connection may have moved on while resolving:
                // publish only when the same endpoint is still the
                // connected one.
                val currentHost = AppState.selectedConfig
                    ?.let { BrandResolver.endpointHost(it.outbounds) }
                if (AppState.isConnected && currentHost == host) {
                    AppState.connectedServerIp = ip
                    AppState.connectedServerIpHost = host
                }
                refreshHome()
            }
        }.start()
    }

    /**
     * Places the map pin on the selected server's country anchor
     * (its capital city, projected through the same equirectangular
     * projection as the landmass — see WorldMapData). The pin is
     * gravity-centred in the layout, so its final position is a
     * translation from the card centre to the anchor point; the
     * pin glyph's tip sits at the bottom centre of its box
     * (21.8 / 24 of the Lucide viewport height). With no resolvable
     * country the pin hides, per the design's "hide gracefully when
     * country unknown" rule for the map card.
     */
    private fun positionMapPin() {
        val views = homeViews ?: return
        val mapView = views.mapView
        val pin = views.mapPin ?: return
        val iso = mapAnchorIso
        if (mapView == null || iso == null) {
            pin.visibility = View.GONE
            return
        }
        pin.visibility = View.VISIBLE
        mapView.post {
            if (mapAnchorIso != iso) return@post // selection moved on
            val pt = FloatArray(2)
            if (!mapView.anchorPointPx(iso, pt)) {
                pin.visibility = View.GONE
                return@post
            }
            pin.translationX = pt[0] - mapView.width / 2f
            pin.translationY =
                pt[1] - (pin.height * 0.908f) - mapView.height / 2f + pin.height / 2f
        }
    }

    private fun elapsedSessionSec(): Long =
        if (sessionStartedAtMs > 0L) {
            (android.os.SystemClock.elapsedRealtime() - sessionStartedAtMs) / 1000
        } else 0L

    private val homeTickHandler = android.os.Handler(android.os.Looper.getMainLooper())
    private val homeTick = object : Runnable {
        override fun run() {
            refreshHomeTick()
            if (AppState.isConnected) homeTickHandler.postDelayed(this, 1000L)
        }
    }

    private val connectionReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context, intent: Intent) {
            when (intent.getStringExtra(VPNService.EXTRA_STATE)) {
                VPNService.STATE_CONNECTED -> onVpnConnected()
                VPNService.STATE_DISCONNECTED -> onVpnDisconnected()
            }
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        val dark = AppState.isDarkMode
        createdWithDark = dark
        setTheme(
            if (dark) com.hamkar.v2plus.R.style.Theme_V2PLUS_Dark
            else com.hamkar.v2plus.R.style.Theme_V2PLUS
        )
        super.onCreate(savedInstanceState)
        setContentView(if (dark) R.layout.activity_main_dark else R.layout.activity_main_white)
        // MainActivity-specific insets: the hero gradient and the
        // Locations header draw behind the status bar / notch; only
        // their inner content takes the top inset (see
        // MainEdgeToEdge.kt). Other activities keep applyEdgeToEdge.
        applyMainEdgeToEdge()
        SubscriptionFlows.host = this

        val toolbar = findViewById<androidx.appcompat.widget.Toolbar>(
            if (dark) R.id.main_toolbar_dark else R.id.main_toolbar_white
        )
        toolbarRef = toolbar
        setSupportActionBar(toolbar)
        with(Motion) { toolbar.animateIn() }

        drawerLayout = findViewById(R.id.drawer_layout)
        // A real scrim (faded in by DrawerLayout in proportion to the
        // slide) — with a transparent scrim the drawer edge cut hard
        // across the fully bright content and the motion felt dry.
        drawerLayout.setScrimColor(ContextCompat.getColor(this, R.color.drawer_scrim))
        val toggle = ActionBarDrawerToggle(
            this, drawerLayout, toolbar,
            R.string.navigation_drawer_open, R.string.navigation_drawer_close,
        )
        drawerLayout.addDrawerListener(toggle)
        supportActionBar?.setDisplayHomeAsUpEnabled(true)
        // Must run after setDisplayHomeAsUpEnabled(true): syncState()
        // installs the DrawerArrowDrawable (hamburger) as the toolbar
        // navigation icon. The reverse order lets AppCompat replace it
        // with the home-as-up arrow.
        toggle.syncState()

        // The app bar is hidden on both panels (showPanel), so the
        // Home hero carries a floating hamburger disc as the drawer
        // affordance there; on Locations the header row's back
        // chevron returns to Home. The toggle above only binds the
        // drawer to the (gone) toolbar so edge-swipe and the
        // drawer-arrow state stay consistent.
        findViewById<View>(R.id.home_menu_button)?.setOnClickListener {
            Breadcrumbs.record("homeMenu")
            drawerLayout.openDrawer(GravityCompat.START)
        }

        navigationView = findViewById(R.id.nav_view)
        navigationView.setNavigationItemSelectedListener(this)
        setupThemeSwitch(dark)
        // The only version label in the app: drawer header, set
        // dynamically from packageInfo so it can never go stale
        // (it was previously hardcoded in the layout, and a
        // duplicate footer label was removed).
        navigationView.getHeaderView(0)
            ?.findViewById<TextView>(R.id.app_version)?.text = try {
            "Version: ${packageManager.getPackageInfo(packageName, 0).versionName}"
        } catch (e: Exception) {
            ""
        }

        progressOverlay = findViewById(R.id.llProgressBar)
        overlayText = progressOverlay.findViewById(R.id.pbText)
        connProgress = findViewById(R.id.conn_progress_indicator)
        connProgress.visibility = View.GONE

        recyclerView = findViewById(R.id.server_configs)
        recyclerView.layoutManager = LinearLayoutManager(this)
        with(Motion) { recyclerView.configureSmoothMotion() }
        // No layoutAnimation: rebuildAdapter's staggered entrance
        // already animates list changes; running both stacked two
        // alpha/translation animations on every row at startup.
        rebuildAdapter()
        setupLocationsHeader()

        val fab = findViewById<FloatingActionButton>(R.id.fab)
        AppState.fab = fab
        AppState.fabProgressCircle = findViewById<FABProgressCircle>(R.id.fabProgressCircle)
        AppState.layoutTest = findViewById(R.id.layout_test)
        AppState.tvTestState = findViewById(R.id.tv_test_state)
        val initialFabState = when {
            AppState.isKillSwitchBlocking -> ConnectButtonState.BLOCKED
            AppState.isConnecting || AppState.isAutoConnecting -> ConnectButtonState.CONNECTING
            AppState.isConnected -> ConnectButtonState.CONNECTED
            else -> ConnectButtonState.DISCONNECTED
        }
        AppState.fabProgressCircle?.setConnectState(initialFabState, dark, animate = false)
        fab.installConnectVisual(initialFabState)
        fab.contentDescription = when (initialFabState) {
            ConnectButtonState.BLOCKED -> getString(R.string.fab_blocked)
            ConnectButtonState.CONNECTING -> getString(R.string.fab_connecting)
            ConnectButtonState.CONNECTED -> getString(R.string.fab_disconnect)
            else -> getString(R.string.fab_connect)
        }
        fab.setOnClickListener { onFabClicked() }
        with(Motion) {
            fab.animateIn(delayMs = 80)
            AppState.layoutTest?.animateIn(delayMs = 40)
        }
        AppState.layoutTest?.setOnClickListener {
            // Cloudflare speed test through the tunnel; a second
            // tap while it runs cancels. Inert while disconnected.
            SpeedTestController.onBarClicked()
        }
        setupHome()

        refreshDrawerInfo()

        VpnService.prepare(this)
        // POST_NOTIFICATIONS is requested at connect time (see
        // ensureNotificationPermission), not here: asking at launch
        // interrupts cold start before the user has done anything,
        // and the permission only becomes relevant when the first
        // connection notification is about to be posted.

        val filter = IntentFilter(VPNService.ACTION_CONNECTION_INFO)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            // Internal state broadcasts only (senders setPackage to
            // us): NOT_EXPORTED so other apps cannot spoof
            // connected/disconnected UI state.
            registerReceiver(connectionReceiver, filter, Context.RECEIVER_NOT_EXPORTED)
        } else {
            @Suppress("UnspecifiedRegisterReceiverFlag")
            registerReceiver(connectionReceiver, filter)
        }

        DefaultNetworkMonitor.start(this)

        handleDeepLink(intent)

        if (AppState.subToken.isNotEmpty() && isOnline() && !AppState.didStartupHashCheck) {
            AppState.didStartupHashCheck = true
            SubscriptionFlows.startupHashCheck()
        }
    }

    /**
     * MainActivity is singleTop: when the app is already running, a
     * tapped v2plus://import/<token> link arrives here instead of
     * onCreate. The original only handled onCreate, so the link was
     * silently ignored while the app was open.
     */
    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        handleDeepLink(intent)
    }

    /**
     * Deep link: v2plus://import/<token> (a bare v2plus://<token>
     * host is accepted too). Token extraction/validation/feedback all
     * live in SubscriptionFlows.importToken.
     */
    private fun handleDeepLink(intent: Intent?) {
        val data = intent?.data ?: return
        if (data.scheme != "v2plus") return
        val host = data.host.orEmpty()
        if (host.equals("import", ignoreCase = true) ||
            com.hamkar.v2plus.core.TokenParser.extract(host).isNotEmpty()
        ) {
            SubscriptionFlows.importToken(data.toString(), fromClipboard = false)
        }
    }

    override fun onResume() {
        super.onResume()
        // Theme flipped in Settings while this activity was paused
        // underneath it: recreate once so the layout/theme match
        // the current mode. The new instance is created with the
        // current flag, so this cannot loop.
        if (createdWithDark != AppState.isDarkMode) {
            recreate()
            return
        }
        com.hamkar.v2plus.core.JankMonitor.start()
        // Developer mode may have been flipped in Settings while this
        // activity was paused underneath it: re-apply the Logs gating.
        applyDeveloperMode()
        refreshHome()
        if (AppState.isConnected) {
            homeTickHandler.removeCallbacks(homeTick)
            homeTickHandler.postDelayed(homeTick, 1000L)
        }
    }

    override fun onPause() {
        com.hamkar.v2plus.core.JankMonitor.stop()
        homeTickHandler.removeCallbacks(homeTick)
        super.onPause()
    }

    override fun onDestroy() {
        pingFlushHandler.removeCallbacks(pingFlushRunnable)
        homeTickHandler.removeCallbacks(homeTick)
        if (::recyclerView.isInitialized) recyclerView.itemAnimator?.endAnimations()
        AppState.fab?.cancelConnectVisual()
        AppState.fabProgressCircle?.cancelConnectVisual()
        toolbarActionView("Update subscription")?.let { with(Motion) { it.cancelButtonMotion() } }
        toolbarActionView("Ping all")?.let { with(Motion) { it.cancelButtonMotion() } }
        findViewById<View>(R.id.locations_update)?.let { with(Motion) { it.cancelButtonMotion() } }
        findViewById<View>(R.id.locations_ping)?.let { with(Motion) { it.cancelButtonMotion() } }
        if (::connProgress.isInitialized) connProgress.animate().cancel()
        if (::progressOverlay.isInitialized) progressOverlay.animate().cancel()
        hideSkeleton()
        if (SubscriptionFlows.host === this) SubscriptionFlows.host = null
        // Static view refs would leak this activity across rotation
        // and let background callbacks touch a dead window.
        if (AppState.fab?.context === this) {
            AppState.fab = null
            AppState.fabProgressCircle = null
            AppState.layoutTest = null
            AppState.tvTestState = null
        }
        try {
            unregisterReceiver(connectionReceiver)
        } catch (e: Exception) {
            // Not registered.
        }
        super.onDestroy()
    }

    // -- FAB / connection state -------------------------------------------------

    /**
     * Contextual POST_NOTIFICATIONS request (Android 13+): asked on
     * the connect tap, the first moment the connection notification
     * can actually be posted, instead of on every cold start.
     */
    private fun ensureNotificationPermission() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU &&
            ContextCompat.checkSelfPermission(this, Manifest.permission.POST_NOTIFICATIONS)
            != PackageManager.PERMISSION_GRANTED
        ) {
            ActivityCompat.requestPermissions(
                this, arrayOf(Manifest.permission.POST_NOTIFICATIONS), REQUEST_NOTIFICATIONS
            )
        }
    }

    private fun onFabClicked() {
        com.hamkar.v2plus.core.uilog.UiLog.action(
            "connect",
            if (AppState.isConnected || AppState.isKillSwitchBlocking) {
                "disconnect attempt via FAB"
            } else {
                "connect attempt via FAB"
            },
        )
        AppLog.i(
            "UI",
            "connect FAB tapped: connected=${AppState.isConnected} " +
                "blocking=${AppState.isKillSwitchBlocking} coreAvailable=${AppState.coreAvailable} " +
                "selected=${AppState.selectedConfig?.name}"
        )
        if (AppState.isConnected || AppState.isKillSwitchBlocking) {
            // Explicit user disconnect; also releases a kill-switch
            // block (user intent always wins).
            CoreBridge.stopVpn(this)
            return
        }
        ensureNotificationPermission()
        val prepareIntent = VpnService.prepare(this)
        if (prepareIntent != null) {
            @Suppress("DEPRECATION")
            startActivityForResult(prepareIntent, REQUEST_VPN_PERMISSION)
            return
        }
        if (!AppState.coreAvailable) {
            toastLong("VPN core failed to load. Restart the app.")
            return
        }
        // Validate against the same restored selection the list
        // highlights, not a possibly stale/null cached config.
        val selected = SelectionRestore.restoreSelection()
        if (selected == null) {
            toastLong("Select a server")
            return
        }
        if (AppState.isUpdating || AppState.isPinging || AppState.isAutoConnecting || AppState.isConnecting) {
            toastLong("Please wait…")
            return
        }
        if (AppState.subToken.isEmpty()) {
            toastLong("Add your subscription token first")
            return
        }
        if (!isOnline()) {
            toastLong(getString(R.string.check_connection))
            return
        }
        AppState.isConnecting = true
        lockOrientation()
        AppState.fab?.setConnectVisualState(ConnectButtonState.CONNECTING)
        AppState.fabProgressCircle?.setConnectState(
            ConnectButtonState.CONNECTING,
            AppState.isDarkMode,
        )
        AppState.tvTestState?.let { with(Motion) { it.setTextAnimated("Connecting…") } }
        refreshHome()
        SubscriptionFlows.toast("Connecting to the server…", long = false)
        with(Motion) { connProgress.setVisibleAnimated(true) }
        SubscriptionFlows.connectSelected(fromTile = false)
    }


    private fun onVpnConnected() {
        if (sessionStartedAtMs == 0L) {
            sessionStartedAtMs = android.os.SystemClock.elapsedRealtime()
            val uid = android.os.Process.myUid()
            sessionRxBaseline = android.net.TrafficStats.getUidRxBytes(uid)
            sessionTxBaseline = android.net.TrafficStats.getUidTxBytes(uid)
        }
        AppState.isConnected = true
        AppState.isConnecting = false
        AppState.isAutoConnecting = false
        AppState.tvTestState?.let {
            with(Motion) { it.setTextAnimated(getString(R.string.speed_test_idle)) }
        }
        AppState.fabProgressCircle?.beginFinalAnimation()
        AppState.fab?.contentDescription = getString(R.string.fab_disconnect)
        AppState.fab?.setConnectVisualState(ConnectButtonState.CONNECTED)
        with(Motion) { connProgress.setVisibleAnimated(false) }
        AppState.selectedConfig?.let { selected ->
            toastLong(selected.name)
            // Recent Locations: last actually-connected servers.
            if (selected.name != MainApplication.AUTO_CONNECT_NAME) {
                SettingsStore.recordRecentLocation(selected)
            }
        }
        setListClickable(false)
        refreshHome()
        homeTickHandler.removeCallbacks(homeTick)
        homeTickHandler.postDelayed(homeTick, 1000L)
    }

    private fun onVpnDisconnected() {
        try {
            AppState.xrayPoint.stop()
        } catch (e: Exception) {
            // Not running.
        }
        try {
            AppState.warpToSPoint.stop()
        } catch (e: Exception) {
            // Not running.
        }
        AppState.isConnected = false
        AppState.isConnecting = false
        AppState.isAutoConnecting = false
        // The displayed server IP belongs to the dead connection;
        // drop it (and any in-flight resolution) so the next
        // connection resolves its own endpoint afresh.
        AppState.connectedServerIp = null
        AppState.connectedServerIpHost = null
        ipResolveHost = null
        // A running speed test measures this tunnel; cancel it so
        // it cannot overwrite the "Not connected" bar text.
        SpeedTestController.onDisconnected()
        if (!AppState.isKillSwitchBlocking) {
            // Persist the finished session into the weekly
            // Time Protected buckets (D8) before the timer resets.
            if (sessionStartedAtMs > 0L) {
                val elapsed = (android.os.SystemClock.elapsedRealtime() - sessionStartedAtMs) / 1000
                if (elapsed > 0) SettingsStore.addProtectedSeconds(elapsed)
            }
            sessionStartedAtMs = 0L
            sessionRxBaseline = -1L
            sessionTxBaseline = -1L
            homeTickHandler.removeCallbacks(homeTick)
        }
        AppState.tvTestState?.let { with(Motion) { it.setTextAnimated("Not connected") } }
        if (AppState.isKillSwitchBlocking) {
            showBlockedFab()
        } else {
            AppState.fabProgressCircle?.hideProgress()
            AppState.fab?.contentDescription = getString(R.string.fab_connect)
            AppState.fab?.setConnectVisualState(ConnectButtonState.DISCONNECTED)
        }
        with(Motion) { connProgress.setVisibleAnimated(false) }
        setListClickable(true)
        refreshHome()
    }


    // -- button animations ------------------------------------------------------

    /** Find a toolbar action view by its menu title (content description). */
    private fun toolbarActionView(title: String): View? {
        val toolbar = toolbarRef ?: return null
        fun search(view: View): View? {
            if (view.contentDescription?.toString() == title) return view
            if (view is android.view.ViewGroup) {
                for (i in 0 until view.childCount) {
                    search(view.getChildAt(i))?.let { return it }
                }
            }
            return null
        }
        return search(toolbar)
    }

    override fun onUpdateRunningChanged(running: Boolean, success: Boolean?) {
        // Post: action views exist after menu inflation/layout.
        // The app bar is hidden on both panels, so animate the
        // Locations header button alongside the toolbar action view.
        toolbarRef?.post {
            val views = listOfNotNull(
                toolbarActionView("Update subscription"),
                findViewById<View>(R.id.locations_update),
            )
            views.forEach { view ->
                with(Motion) {
                    if (running) view.startIconSpin() else view.stopIconSpin(success)
                }
                view.isEnabled = !running
                view.alpha = if (running) view.alpha else 1f
            }
        }
    }

    override fun onPingRunningChanged(running: Boolean, success: Boolean?) {
        toolbarRef?.post {
            val views = listOfNotNull(
                toolbarActionView("Ping all"),
                findViewById<View>(R.id.locations_ping),
            )
            views.forEach { view ->
                with(Motion) {
                    if (running) view.startPulseLoop() else view.stopPulseLoop(success)
                }
                view.isEnabled = !running
            }
        }
        // P1: fresh ping values change the Smart card; that recompute
        // is event-driven now (the 1 Hz tick no longer does it), and a
        // finished ping run is exactly that event.
        if (!running) refreshHome()
    }

    /** Kill-switch blocked FAB: amber gradient + pulse ring, tap disconnects. */
    private fun showBlockedFab() {
        val fab = AppState.fab ?: return
        fab.contentDescription = getString(R.string.fab_blocked)
        AppState.fabProgressCircle?.setConnectState(
            ConnectButtonState.BLOCKED,
            AppState.isDarkMode,
        )
        fab.setConnectVisualState(ConnectButtonState.BLOCKED)
    }

    // -- toolbar ------------------------------------------------------------------

    override fun onCreateOptionsMenu(menu: Menu): Boolean {
        // The options menu must be inflated here, not via app:menu in
        // the layout: setSupportActionBar() hands the toolbar to
        // AppCompat's menu panel, which replaces any layout-inflated
        // menu with the activity options menu. Without this override
        // that menu is empty, so Ping, Update and the overflow button
        // all disappear.
        menuInflater.inflate(
            if (AppState.isDarkMode) R.menu.toolbar_items_dark else R.menu.toolbar_items_white,
            menu,
        )
        return true
    }

    /**
     * Subscription-update action, shared by the toolbar menu item
     * and the Locations header button (the app bar is hidden on both
     * panels, so the header row carries the visible affordance).
     */
    private fun onUpdateAction() {
        when {
            AppState.isConnected -> toastLong("Disconnect the VPN first, then update")
            AppState.isUpdating || AppState.isPinging -> toastLong("Please wait…")
            AppState.subToken.isEmpty() -> toastLong("Add your subscription token first")
            !isOnline() -> toastLong(getString(R.string.check_connection))
            else -> SubscriptionFlows.updateSubscription(explicit = true)
        }
    }

    /** Ping-all action, shared by the toolbar menu item and the Locations header button. */
    private fun onPingAction() {
        when {
            // Ping works while connected: the app's own package
            // is excluded from the TUN, so probe sockets bypass
            // the tunnel and measure the direct path.
            AppState.isUpdating || AppState.isPinging -> toastLong("Please wait…")
            !isOnline() -> toastLong(getString(R.string.check_connection))
            else -> SubscriptionFlows.pingAll(explicit = true)
        }
    }

    /**
     * Overflow (⋮) for the Locations header row: the toolbar's
     * never-shown menu items (clipboard / QR / edit token) keep
     * their entry point here now that the app bar is hidden on
     * Locations too. Update/Ping are hidden in this popup because
     * the header row has dedicated buttons for them.
     */
    private fun showLocationsOverflow(anchor: View) {
        val popup = androidx.appcompat.widget.PopupMenu(this, anchor)
        menuInflater.inflate(
            if (AppState.isDarkMode) R.menu.toolbar_items_dark else R.menu.toolbar_items_white,
            popup.menu,
        )
        popup.menu.findItem(R.id.top_update)?.isVisible = false
        popup.menu.findItem(R.id.top_ping)?.isVisible = false
        // The three import entries carry Lucide icons like every
        // other option row in the app; AppCompat hides popup icons
        // unless forced. The popup surface itself comes from the
        // unified Widget.V2PLUS.PopupMenu theme style.
        popup.setForceShowIcon(true)
        popup.setOnMenuItemClickListener { item -> onOptionsItemSelected(item) }
        popup.show()
    }

    override fun onOptionsItemSelected(item: MenuItem): Boolean {
        when (item.itemId) {
            R.id.top_update -> {
                onUpdateAction()
                return true
            }
            R.id.top_ping -> {
                onPingAction()
                return true
            }
            R.id.top_editsub -> {
                @Suppress("DEPRECATION")
                with(Motion) { startActivityForResultSmooth(Intent(this@MainActivity, EditTokenActivity::class.java), REQUEST_EDIT_TOKEN) }
                return true
            }
            R.id.top_clipboard -> {
                val clipboard = getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
                val text = clipboard.primaryClip
                    ?.takeIf { it.itemCount > 0 }
                    ?.getItemAt(0)
                    ?.coerceToText(this)
                    ?.toString() ?: ""
                ClipboardImportSheet.show(this, text)
                return true
            }
            R.id.top_qrcode -> {
                @Suppress("DEPRECATION")
                with(Motion) { startActivityForResultSmooth(Intent(this@MainActivity, QrCodeActivity::class.java), REQUEST_EDIT_TOKEN) }
                return true
            }
        }
        return super.onOptionsItemSelected(item)
    }

    // -- drawer ---------------------------------------------------------------------

    override fun onNavigationItemSelected(item: MenuItem): Boolean {
        com.hamkar.v2plus.core.uilog.UiLog.action(
            "drawer",
            "select " + when (item.itemId) {
                R.id.nav_settings -> "settings"
                R.id.nav_split -> "perAppTunneling"
                R.id.nav_rmsub -> "removeSubscription"
                R.id.nav_logs -> "logs"
                R.id.nav_app_update -> "softwareUpdate"
                R.id.nav_exit -> "exit"
                R.id.nav_darkmode -> "darkMode"
                else -> "item${item.itemId}"
            },
        )
        when (item.itemId) {
            R.id.nav_settings -> with(Motion) { startActivitySmooth(Intent(this@MainActivity, SettingsActivity::class.java)) }
            R.id.nav_split -> with(Motion) { startActivitySmooth(Intent(this@MainActivity, PerAppTunnelingActivity::class.java)) }
            R.id.nav_rmsub -> removeSubscription()
            R.id.nav_logs -> if (SettingsStore.developerMode) {
                with(Motion) { startActivitySmooth(Intent(this@MainActivity, LogActivity::class.java)) }
            }
            R.id.nav_app_update -> AppUpdater.check(this)
            R.id.nav_exit -> finishAffinity()
            R.id.nav_darkmode -> return false
        }
        drawerLayout.closeDrawer(GravityCompat.START)
        return true
    }

    private fun setupThemeSwitch(dark: Boolean) {
        val item = navigationView.menu.findItem(R.id.nav_darkmode) ?: return
        val switch = item.actionView?.findViewById<SwitchCompat>(R.id.nav_theme_switch) ?: return
        switch.isChecked = dark
        switch.setOnClickListener {
            if (AppState.isPinging || AppState.isUpdating) {
                toastLong("Please wait for the update or ping to finish")
                switch.isChecked = AppState.isDarkMode
                return@setOnClickListener
            }
            val newValue = switch.isChecked
            SettingsStore.darkModeState = newValue
            AppState.isDarkMode = newValue
            AppLog.i("Settings", "darkMode=$newValue")
            recreate()
        }
    }

    // -- activity result --------------------------------------------------------------

    @Deprecated("The original used startActivityForResult; kept for behavior parity")
    override fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {
        super.onActivityResult(requestCode, resultCode, data)
        if (requestCode == REQUEST_EDIT_TOKEN && resultCode == Activity.RESULT_OK) {
            // Token was saved by EditToken/QR import: clear the old
            // list and fetch the new subscription automatically.
            wipeSubscription()
            if (isOnline()) {
                SubscriptionFlows.updateSubscription(explicit = true)
            } else {
                toastLong(getString(R.string.check_connection))
            }
        }
    }

    // -- SubscriptionFlows.Host ---------------------------------------------------------

    override fun rebuildAdapter() {
        refreshHome()
        // Identity signature (name+outbounds): ping/proto-only
        // refreshes must not replay the entrance animation.
        val signature = AppState.configs.fold(17) { acc, c ->
            (acc * 31 + c.name.hashCode()) * 31 + c.outbounds.hashCode()
        }
        val listChanged = lastListSignature != null && signature != lastListSignature
        lastListSignature = signature
        if (AppState.configs.size > 1) hideSkeleton()
        val existing = adapter
        if (existing == null) {
            adapter = ConfigAdapter(AppState.configs, listClickable, this).also {
                // A Locations tap must land on the Home Selected /
                // map cards immediately; they bind only here.
                it.onSelectionChanged = { refreshHome() }
                it.setLocationsPresentation(
                    locationsTab, locationsQuery, SettingsStore.recentLocationKeys,
                )
            }
            recyclerView.adapter = adapter
            recyclerView.post {
                with(Motion) { recyclerView.animateRowsInStaggered() }
            }
        } else {
            // DiffUtil update: rows animate in place, scroll is kept.
            existing.refreshLocations(
                AppState.configs, listClickable,
                locationsTab, locationsQuery, SettingsStore.recentLocationKeys,
            )
            if (listChanged) {
                // Servers arrive one by one: staggered fade+rise of
                // the visible rows once DiffUtil has laid them out.
                recyclerView.post {
                    with(Motion) { recyclerView.animateRowsInStaggered() }
                }
            }
        }
    }

    // Ping-result batching: 16 parallel probes completing together
    // used to fire 16 notifyItemChanged + row animations in one
    // frame. Positions are coalesced and flushed every 80 ms.
    private val pendingPingPositions = LinkedHashSet<Int>()
    private val pingFlushHandler = android.os.Handler(android.os.Looper.getMainLooper())
    private var pingFlushScheduled = false
    private val pingFlushRunnable = Runnable {
        pingFlushScheduled = false
        val current = adapter ?: return@Runnable
        val positions = pendingPingPositions.toList()
        pendingPingPositions.clear()
        for (position in positions) {
            // Positions are config indices; a server can appear in
            // several locations sections.
            current.notifyConfigIndex(position, ConfigAdapter.PAYLOAD_PING)
        }
    }

    override fun notifyConfigChanged(position: Int) {
        // A ping result can arrive after the list was replaced with a
        // shorter one; never notify outside the current adapter's range.
        adapter ?: return
        if (position in AppState.configs.indices) {
            pendingPingPositions.add(position)
            if (!pingFlushScheduled) {
                pingFlushScheduled = true
                pingFlushHandler.postDelayed(pingFlushRunnable, 80L)
            }
        }
    }

    override fun setListClickable(clickable: Boolean) {
        listClickable = clickable
        rebuildAdapter()
    }

    override fun showProgressOverlay(visible: Boolean, autoConnectStyle: Boolean) {
        if (autoConnectStyle) {
            with(Motion) { progressOverlay.setVisibleAnimated(visible) }
            if (visible) overlayText.text = getString(R.string.progress_connecting_best)
            return
        }
        // Subscription update: no blocking overlay over/behind the
        // config list. Feedback is the toolbar refresh spin, a thin
        // top progress bar, and — only while the list is still
        // empty — skeleton shimmer rows where servers will land.
        if (::progressOverlay.isInitialized) progressOverlay.visibility = View.GONE
        if (::connProgress.isInitialized && !AppState.isConnected) {
            with(Motion) { connProgress.setVisibleAnimated(visible) }
        }
        if (visible && AppState.configs.size <= 1) showSkeleton() else hideSkeleton()
    }

    private fun showSkeleton() {
        val skeleton = skeletonView ?: buildSkeleton().also { skeletonView = it }
        if (skeleton.visibility == View.VISIBLE) return
        skeleton.visibility = View.VISIBLE
        // Hardware layer: the shimmer animates alpha of the whole
        // container; without a layer every child redraws per frame.
        skeleton.setLayerType(View.LAYER_TYPE_HARDWARE, null)
        if (Motion.animationsEnabled(this)) {
            skeletonAnimator?.cancel()
            skeletonAnimator = android.animation.ObjectAnimator
                .ofFloat(skeleton, View.ALPHA, 0.45f, 0.9f).apply {
                    // Scaled like every other duration in the app and
                    // eased on the cosine loop curve so the shimmer
                    // wave has no turnaround kink.
                    duration = Motion.duration(this@MainActivity, 650)
                    interpolator = Motion.smoothLoop
                    repeatMode = android.animation.ValueAnimator.REVERSE
                    repeatCount = android.animation.ValueAnimator.INFINITE
                    start()
                }
        }
    }

    private fun hideSkeleton() {
        skeletonAnimator?.cancel()
        skeletonAnimator = null
        skeletonView?.let {
            it.alpha = 1f
            it.setLayerType(View.LAYER_TYPE_NONE, null)
            it.visibility = View.GONE
        }
    }

    /** Placeholder rows mirroring an Express-style server row. */
    private fun buildSkeleton(): View {
        val density = resources.displayMetrics.density
        fun dp(v: Int) = (v * density).toInt()
        fun themeColor(attr: Int): Int {
            val value = android.util.TypedValue()
            theme.resolveAttribute(attr, value, true)
            return if (value.resourceId != 0) {
                ContextCompat.getColor(this, value.resourceId)
            } else {
                value.data
            }
        }
        fun rounded(color: Int, radiusDp: Int) =
            android.graphics.drawable.GradientDrawable().apply {
                setColor(color)
                cornerRadius = radiusDp * density
            }
        val cardColor = themeColor(com.google.android.material.R.attr.colorSurface)
        val blockColor = themeColor(com.google.android.material.R.attr.colorSurfaceVariant)
        val container = android.widget.LinearLayout(this).apply {
            orientation = android.widget.LinearLayout.VERTICAL
            setPadding(0, 0, 0, 0)
            visibility = View.GONE
        }
        repeat(5) {
            val row = android.widget.LinearLayout(this).apply {
                orientation = android.widget.LinearLayout.HORIZONTAL
                gravity = android.view.Gravity.CENTER_VERTICAL
                background = rounded(cardColor, 0)
                setPadding(dp(16), dp(10), dp(16), dp(10))
                layoutParams = android.widget.LinearLayout.LayoutParams(
                    android.view.ViewGroup.LayoutParams.MATCH_PARENT, dp(68),
                )
            }
            row.addView(View(this).apply {
                background = rounded(blockColor, 12)
                layoutParams = android.widget.LinearLayout.LayoutParams(dp(44), dp(44))
            })
            val lines = android.widget.LinearLayout(this).apply {
                orientation = android.widget.LinearLayout.VERTICAL
                layoutParams = android.widget.LinearLayout.LayoutParams(
                    0, android.view.ViewGroup.LayoutParams.WRAP_CONTENT, 1f,
                ).apply { marginStart = dp(12) }
            }
            lines.addView(View(this).apply {
                background = rounded(blockColor, 6)
                layoutParams = android.widget.LinearLayout.LayoutParams(dp(150), dp(14))
            })
            lines.addView(View(this).apply {
                background = rounded(blockColor, 6)
                layoutParams = android.widget.LinearLayout.LayoutParams(dp(90), dp(11))
                    .apply { topMargin = dp(8) }
            })
            row.addView(lines)
            row.addView(View(this).apply {
                background = rounded(blockColor, 6)
                layoutParams = android.widget.LinearLayout.LayoutParams(dp(56), dp(14))
            })
            container.addView(row)
            container.addView(View(this).apply {
                setBackgroundColor(
                    themeColor(com.google.android.material.R.attr.colorOutlineVariant),
                )
                layoutParams = android.widget.LinearLayout.LayoutParams(
                    android.view.ViewGroup.LayoutParams.MATCH_PARENT, dp(1),
                ).apply { marginStart = dp(72) }
            })
        }
        // Overlay the list area inside the coordinator layout.
        (findViewById<android.view.ViewGroup>(R.id.locations_panel)
            ?: findViewById<android.view.ViewGroup>(R.id.main_content))?.addView(
            container,
            android.view.ViewGroup.LayoutParams(
                android.view.ViewGroup.LayoutParams.MATCH_PARENT,
                android.view.ViewGroup.LayoutParams.MATCH_PARENT,
            ),
        )
        return container
    }


    // -- ExpressVPN-style home ---------------------------------------------------

    private fun setupHome() {
        homePanel = findViewById(R.id.home_panel)
        locationsPanel = findViewById(R.id.locations_panel)
        // Keep the map pin glued to its projected anchor across
        // layout changes (rotation, font/display size changes).
        findViewById<View>(R.id.home_map_view)?.addOnLayoutChangeListener {
                _, _, _, _, _, _, _, _, _ ->
            positionMapPin()
        }
        // While the map zooms to the selected country, the pin rides
        // the same viewport transform — re-place it on every frame.
        findViewById<WorldMapView>(R.id.home_map_view)?.onViewportChanged = {
            positionMapPin()
        }
        bottomNav = findViewById(R.id.bottom_nav)
        applyDeveloperMode()
        if (AppState.isConnected && sessionStartedAtMs == 0L) {
            // Restored session: timer counts from screen entry
            // (exact tunnel start is not persisted).
            sessionStartedAtMs = android.os.SystemClock.elapsedRealtime()
        }
        findViewById<View>(R.id.selected_location_card)?.setOnClickListener {
            showPanel(locations = true)
        }
        findViewById<View>(R.id.home_protocol_card)?.setOnClickListener {
            with(Motion) { startActivitySmooth(Intent(this@MainActivity, SettingsActivity::class.java)) }
        }
        findViewById<View>(R.id.home_security_card)?.setOnClickListener {
            with(Motion) { startActivitySmooth(Intent(this@MainActivity, SettingsActivity::class.java)) }
        }
        findViewById<View>(R.id.home_smart_card)?.setOnClickListener {
            val fastest = AppState.configs.indices
                .filter { AppState.configs[it].pingVal > 0 }
                .minByOrNull { AppState.configs[it].pingVal }
                ?: AppState.configs.indices.firstOrNull { it > 0 }
            if (fastest != null) selectHomeConfig(fastest)
        }
        findViewById<View>(R.id.home_recent_card)?.setOnClickListener {
            val recentKey = SettingsStore.recentLocationKeys.firstOrNull()
            val index = if (recentKey != null) {
                AppState.configs.indexOfFirst {
                    RecentLocations.keyFor(it) == recentKey
                }
            } else -1
            if (index >= 0) selectHomeConfig(index) else showPanel(locations = true)
        }
        bottomNav?.setOnItemSelectedListener { item ->
            // Nested dispatch from showPanel's selectedItemId sync:
            // panels are already switched; just let the check proceed.
            if (panelSyncDepth > 0) return@setOnItemSelectedListener true
            Breadcrumbs.record("bottomNav:${item.itemId}")
            com.hamkar.v2plus.core.uilog.UiLog.action(
                "nav",
                "bottomNav " + when (item.itemId) {
                    R.id.bottom_vpn -> "vpn"
                    R.id.bottom_locations -> "locations"
                    R.id.bottom_ping -> "ping"
                    R.id.bottom_logs -> "logs"
                    R.id.bottom_profile -> "settings"
                    else -> "item${item.itemId}"
                },
            )
            when (item.itemId) {
                R.id.bottom_vpn -> { showPanel(locations = false); true }
                R.id.bottom_locations -> { showPanel(locations = true); true }
                R.id.bottom_ping -> {
                    showPanel(locations = true)
                    when {
                        AppState.isUpdating || AppState.isPinging -> toastLong("Please wait…")
                        !isOnline() -> toastLong(getString(R.string.check_connection))
                        else -> SubscriptionFlows.pingAll(explicit = true)
                    }
                    true
                }
                R.id.bottom_logs -> {
                    // Hidden unless Developer Mode is on (see
                    // applyDeveloperMode); guard anyway in case a
                    // stale menu still dispatches the tap.
                    if (SettingsStore.developerMode) {
                        with(Motion) { startActivitySmooth(Intent(this@MainActivity, LogActivity::class.java)) }
                    }
                    false
                }
                R.id.bottom_profile -> {
                    with(Motion) { startActivitySmooth(Intent(this@MainActivity, SettingsActivity::class.java)) }
                    false
                }
                else -> false
            }
        }
        refreshHome()
        // Apply the initial panel state now: showPanel is the only
        // writer of the app bar's visibility, and without this call
        // the toolbar stays visible above the Home hero from cold
        // start until the first bottom-nav tap (the doubled-header
        // defect). onCreate runs on every recreate (rotation, theme
        // flip), so this also re-lands the correct state there.
        showPanel(locations = false)
    }

    /**
     * Developer-mode gating: Logs is a developer surface, so every
     * entry point to it — the bottom-nav Logs item, the drawer Logs
     * item and the Locations "Help and logs" shortcut — stays hidden
     * unless [SettingsStore.developerMode] is on. Called from
     * [setupHome] and again from onResume, because the flag is
     * flipped in Settings while this activity is paused underneath.
     */
    private fun applyDeveloperMode() {
        val dev = SettingsStore.developerMode
        bottomNav?.menu?.findItem(R.id.bottom_logs)?.isVisible = dev
        if (::navigationView.isInitialized) {
            navigationView.menu.findItem(R.id.nav_logs)?.isVisible = dev
        }
        findViewById<View>(R.id.locations_help)?.visibility =
            if (dev) View.VISIBLE else View.GONE
        if (!dev && bottomNav?.selectedItemId == R.id.bottom_logs) {
            // Logs was the checked bottom-nav item when Developer
            // Mode went away: fall back to Home instead of leaving a
            // hidden item checked. showPanel owns the selection sync
            // under the panelSyncDepth guard, so this cannot recurse
            // — not even if it lands inside an in-flight dispatch.
            showPanel(locations = false)
        }
    }

    /**
     * Status-bar icon colour for the edge-to-edge top: the hero
     * gradient (Home) and the Locations page background draw behind
     * the status bar, so the correct icon colour follows whichever
     * surface is visible and, on Home, the connection state. Called
     * from [showPanel] and from [refreshHome] when the hero state
     * flips; the decision itself is [StatusBarAppearanceLogic].
     */
    private fun updateStatusBarAppearance() {
        val surface = when {
            locationsShown -> StatusBarAppearanceLogic.TopSurface.PANEL
            lastHeroDrawable == R.drawable.bg_home_hero_blocked ->
                StatusBarAppearanceLogic.TopSurface.HERO_BLOCKED
            lastHeroDrawable == R.drawable.bg_home_hero ->
                StatusBarAppearanceLogic.TopSurface.HERO_CONNECTED
            else -> StatusBarAppearanceLogic.TopSurface.HERO_OFF
        }
        val topColor = resolveThemeColor(
            StatusBarAppearanceLogic.topColorAttr(surface)
        )
        androidx.core.view.WindowInsetsControllerCompat(window, window.decorView)
            .isAppearanceLightStatusBars =
            StatusBarAppearanceLogic.darkIconsFor(topColor)
    }

    private fun showPanel(locations: Boolean) {
        com.hamkar.v2plus.core.uilog.UiLog.action(
            "panel", if (locations) "show locations" else "show home",
        )
        com.hamkar.v2plus.core.JankMonitor.setScreen(
            if (locations) "MainActivity/locations" else "MainActivity/home",
        )
        // Panel switch: the visibility writes stay synchronous (the
        // bottom-nav sync and the QA suites depend on the end state
        // being settled when this returns), but the incoming panel no
        // longer pops in as a hard cut — it fades/slides in over
        // DUR_PANEL (Motion.animatePanelIn, fade-through pattern).
        // Only a real change animates; re-entrant or repeat calls
        // with the same target leave the running entrance alone.
        val incoming = if (locations) locationsPanel else homePanel
        val outgoing = if (locations) homePanel else locationsPanel
        val panelChanged = incoming != null && incoming.visibility != View.VISIBLE
        outgoing?.animate()?.cancel()
        outgoing?.alpha = 1f
        outgoing?.translationX = 0f
        outgoing?.visibility = View.GONE
        incoming?.visibility = View.VISIBLE
        if (panelChanged) {
            incoming?.let { panel ->
                with(Motion) { panel.animatePanelIn(forward = locations) }
            }
        }
        locationsShown = locations
        // The surface behind the status bar changed (hero gradient
        // vs Locations page background): recompute the icon colour
        // so the top edge never changes treatment between panels.
        updateStatusBarAppearance()
        // ExpressVPN chrome has no app bar on either panel (spec
        // D20): the Home hero and the Locations panel's own header
        // row (layout_locations_header) sit directly under the status
        // bar. The toolbar's actions live in that header row on
        // Locations (update / ping / overflow, wired in
        // setupLocationsHeader) and the drawer stays reachable from
        // Home via the hero hamburger disc and by edge swipe. The
        // toolbar view itself stays in the hierarchy (gone) because
        // the support action bar and its options menu are bound to
        // it; the menu items remain reachable from the Locations
        // header's overflow button.
        findViewById<View>(R.id.main_appbar)?.visibility = View.GONE
        val target = if (locations) R.id.bottom_locations else R.id.bottom_vpn
        // Single source of truth for the selection sync: a call that
        // arrives while a sync is already dispatching (the listener,
        // applyDeveloperMode's fallback, a card tap re-entered from
        // menu dispatch) must not start a second one — the outer
        // call owns it, and the visibility writes above have already
        // applied this call's panel state. Decrementing a counter —
        // never clearing a shared boolean — is what keeps the guard
        // held for the whole outer dispatch.
        if (panelSyncDepth > 0) return
        if (bottomNav?.selectedItemId == target) return
        panelSyncDepth++
        try {
            bottomNav?.selectedItemId = target
        } finally {
            panelSyncDepth--
        }
    }

    /**
     * Mini-card selection (Smart / Recent): mirrors ConfigAdapter's
     * selection writes. While a tunnel is up or connecting, taps
     * open the Locations panel instead of switching mid-session —
     * and selection there always applies now (ConfigAdapter no
     * longer gates row taps on its clickable flag), so the
     * redirect is a working path, not a dead end.
     */
    private fun selectHomeConfig(index: Int) {
        if (index !in AppState.configs.indices) return
        if (AppState.isConnected || AppState.isConnecting || AppState.isAutoConnecting) {
            showPanel(locations = true)
            return
        }
        val previous = AppState.selectedPos
        AppState.selectedConfig = AppState.configs[index]
        AppState.selectedPos = index
        SettingsStore.selectedPos = index
        if (previous != index) {
            adapter?.notifyConfigIndex(previous, ConfigAdapter.PAYLOAD_SELECTION)
        }
        adapter?.notifyConfigIndex(index, ConfigAdapter.PAYLOAD_SELECTION)
        refreshHome()
    }

    /**
     * Full home recompute — event-driven only (P1): connection-state
     * changes, selection changes, config rebuilds and resume call this.
     * Everything here depends on state/selection/ping/data, not on the
     * second hand; the 1 Hz tick uses [refreshHomeTick] instead.
     * Status, timer, selected location, session traffic, protocol.
     */
    private fun refreshHome() {
        val views = bindHomeViews() ?: return
        // Hero gradient follows the state: green while connected or
        // connecting, amber while the kill switch is blocking
        // (spec §1.3), desaturated grey while idle. The background
        // is only re-set when that state actually flips, and the two
        // gradients crossfade (Motion.crossfadeBackground) instead of
        // the previous instant swap.
        val heroDrawable = when {
            AppState.isKillSwitchBlocking -> R.drawable.bg_home_hero_blocked
            AppState.isConnected || AppState.isConnecting ||
                AppState.isAutoConnecting -> R.drawable.bg_home_hero
            else -> R.drawable.bg_home_hero_off
        }
        if (lastHeroDrawable != heroDrawable) {
            lastHeroDrawable = heroDrawable
            views.hero?.let { hero ->
                with(Motion) { hero.crossfadeBackground(heroDrawable) }
            }
            // The gradient behind the status bar changed with the
            // hero: recompute which icon colour reads on it.
            updateStatusBarAppearance()
        }
        val elapsedSec = elapsedSessionSec()
        views.status.text = when {
            AppState.isKillSwitchBlocking -> getString(R.string.home_blocked)
            AppState.isConnected -> getString(R.string.home_protected)
            AppState.isConnecting || AppState.isAutoConnecting ->
                getString(R.string.home_connecting)
            else -> getString(R.string.home_not_protected)
        }
        views.timer?.text = HomeLogic.formatElapsed(elapsedSec)
        // Time Protected card (D8): real accumulated protected seconds
        // for this week (persisted on disconnect) plus the live
        // session, with Mon-Sun bars. Nothing is estimated. The decode
        // happens here, on events; the tick reuses the cached buckets.
        val nowMs = System.currentTimeMillis()
        cachedWeekBuckets = SettingsStore.protectedWeekBuckets(nowMs)
        cachedWeekTotalSec = ProtectedTime.totalSeconds(cachedWeekBuckets)
        cachedWeekStampMs = ProtectedTime.weekStartMs(nowMs)
        val liveSec = if (AppState.isConnected) elapsedSec else 0L
        views.sessionValue?.text =
            HomeLogic.formatProtected(cachedWeekTotalSec + liveSec)
        views.sessionSub?.text = getString(R.string.home_this_week)
        updateWeekBars(views, liveSec)
        val selected = AppState.selectedConfig
            ?: AppState.configs.getOrNull(AppState.selectedPos)
        val resolved = selected?.let { FlagResolver.resolve(it.name, AppState.countries) }
        views.selectedName?.text =
            resolved?.displayName?.ifEmpty { selected?.name }
                ?: getString(R.string.home_no_server)
        views.selectedFlag?.setImageResource(
            resolved?.country?.resource ?: R.drawable.unknown_country
        )
        // Brand/datacenter line on the Selected card: the same
        // identity the locations rows show (brand logo + label,
        // endpoint host as fallback, hidden only when neither
        // exists), in every connection state.
        val endpointHost = selected?.let { BrandResolver.endpointHost(it.outbounds) }
        val brand = selected?.let { ServerEndpointInfo.brandOf(it) }
        when {
            brand != null -> {
                views.selectedBrandRow?.visibility = View.VISIBLE
                views.selectedBrand?.text = brand.label
                views.selectedBrandIcon?.setImageResource(brandIconRes(brand))
            }
            endpointHost != null -> {
                views.selectedBrandRow?.visibility = View.VISIBLE
                views.selectedBrand?.text = endpointHost
                views.selectedBrandIcon?.setImageResource(R.drawable.ic_servers)
            }
            else -> {
                views.selectedBrandRow?.visibility = View.GONE
                views.selectedBrand?.text = ""
            }
        }
        // Connected server IP: the endpoint's resolved address (see
        // ServerEndpointInfo — the core does not report the address
        // it dialed). Resolution runs once per connection and host;
        // the row is always laid out, so showing the address never
        // changes the card's height — only the row's visibility
        // flips from INVISIBLE to VISIBLE.
        if (AppState.isConnected && selected != null && endpointHost != null &&
            AppState.connectedServerIpHost != endpointHost
        ) {
            ensureConnectedServerIp(endpointHost)
        }
        val connectedIp = if (AppState.isConnected && endpointHost != null &&
            AppState.connectedServerIpHost == endpointHost
        ) AppState.connectedServerIp else null
        views.selectedIp?.text =
            connectedIp?.let { getString(R.string.home_server_ip, it) } ?: ""
        views.selectedIpRow?.visibility =
            if (connectedIp != null) View.VISIBLE else View.INVISIBLE
        val proto = selected?.proto?.trim().orEmpty()
        views.protocolValue?.text =
            proto.ifEmpty { getString(R.string.home_protocol_auto) }
        // Map card (D6): same selected server, visual only.
        views.mapName?.text =
            resolved?.displayName?.ifEmpty { selected?.name }
                ?: getString(R.string.home_no_server)
        views.mapFlag?.setImageResource(
            resolved?.country?.resource ?: R.drawable.unknown_country
        )
        views.mapSub?.text =
            if (proto.isNotEmpty()) {
                "$proto · ${getString(R.string.home_map_server)}"
            } else getString(R.string.home_map_server)
        // Pin on the selected country's real anchor (capital city)
        // on the world map — same projection as the landmass. The
        // map zooms to the same selection (and highlights that
        // country); it follows the selected server whether or not
        // the tunnel is up, exactly like the pin.
        mapAnchorIso =
            resolved?.emoji?.let { WorldMapData.isoFromFlagEmoji(it) }
        views.mapView?.setTargetCountry(mapAnchorIso)
        positionMapPin()
        // Smart mini card (D7): lowest measured ping, else first server.
        val smartIndex = AppState.configs.indices
            .filter { AppState.configs[it].pingVal > 0 }
            .minByOrNull { AppState.configs[it].pingVal }
            ?: AppState.configs.indices.firstOrNull { it > 0 }
        val smart = smartIndex?.let { AppState.configs.getOrNull(it) }
        val smartResolved = smart?.let { FlagResolver.resolve(it.name, AppState.countries) }
        views.smartName?.text =
            smartResolved?.displayName?.ifEmpty { smart?.name }
                ?: getString(R.string.home_no_server)
        views.smartSub?.text =
            if (smart != null && smart.pingVal > 0) {
                "${getString(R.string.home_fastest_server)} · ${smart.pingVal}ms"
            } else getString(R.string.home_fastest_server)
        // Recent mini card (D7): most recent actually-connected server.
        val recentKey = SettingsStore.recentLocationKeys.firstOrNull()
        val recent = if (recentKey != null) {
            AppState.configs.firstOrNull { RecentLocations.keyFor(it) == recentKey }
        } else null
        val recentResolved = recent?.let { FlagResolver.resolve(it.name, AppState.countries) }
        views.recentName?.text =
            recentResolved?.displayName?.ifEmpty { recent?.name }
                ?: getString(R.string.home_none_yet)
        views.recentSub?.text =
            recent?.proto?.trim()?.takeIf { it.isNotEmpty() }
                ?: getString(R.string.home_recent_location)
        // Security assistant row (D9).
        views.securitySub?.text = getString(
            if (SettingsStore.killSwitchEnabled) {
                R.string.home_security_kill_on
            } else {
                R.string.home_security_kill_off
            },
        )
    }

    /**
     * Per-second path (homeTick, P1): only the outputs that change
     * with the second hand — the elapsed timer text and the live Time
     * Protected total/bars. No findViewById walks (views are cached),
     * no flag resolution, no config hashing, no MMKV decode: the week
     * buckets come from the cache filled by [refreshHome], and the
     * live total is cache + live seconds (ProtectedTime.add only
     * increments today's bucket, so the totals are identical).
     */
    private fun refreshHomeTick() {
        val views = bindHomeViews() ?: return
        val elapsedSec = elapsedSessionSec()
        views.timer?.text = HomeLogic.formatElapsed(elapsedSec)
        // Week rollover mid-session: mirror protectedWeekBuckets()
        // semantics — a new week starts from zero buckets.
        val nowMs = System.currentTimeMillis()
        if (ProtectedTime.weekStartMs(nowMs) != cachedWeekStampMs) {
            cachedWeekStampMs = ProtectedTime.weekStartMs(nowMs)
            cachedWeekBuckets = List(ProtectedTime.DAYS) { 0L }
            cachedWeekTotalSec = 0L
        }
        val liveSec = if (AppState.isConnected) elapsedSec else 0L
        views.sessionValue?.text =
            HomeLogic.formatProtected(cachedWeekTotalSec + liveSec)
        updateWeekBars(views, liveSec)
    }

    /** Rebuild the Mon–Sun bars only when their fractions changed. */
    private fun updateWeekBars(views: HomeViews, liveSec: Long) {
        val bars = views.timeBars ?: return
        val weekWithLive = if (liveSec > 0) {
            ProtectedTime.add(cachedWeekBuckets, System.currentTimeMillis(), liveSec)
        } else cachedWeekBuckets
        val fractions = ProtectedTime.barFractions(weekWithLive)
        val barsKey = fractions.joinToString(",") { "%.2f".format(it) }
        if (barsKey == lastBarsKey) return
        lastBarsKey = barsKey
        bars.removeAllViews()
        val minH = resources.getDimensionPixelSize(R.dimen.home_bar_min_height)
        val maxHPx = resources.getDimensionPixelSize(R.dimen.home_bar_max_height)
        fractions.forEachIndexed { i, f ->
            val h = minH + ((maxHPx - minH) * f).toInt()
            val bar = View(this)
            bar.background = androidx.core.content.ContextCompat
                .getDrawable(this, R.drawable.bg_week_bar)
            bar.layoutParams = android.widget.LinearLayout.LayoutParams(
                0, h, 1f,
            ).apply {
                if (i < fractions.lastIndex) {
                    marginEnd = (3 * resources.displayMetrics.density).toInt()
                }
            }
            bars.addView(bar)
        }
    }

    /**
     * VPN Locations header: search field + Recommended/All segmented
     * tabs (layout_locations_header). Views are optional so older
     * layouts without the header keep working.
     */
    private fun setupLocationsHeader() {
        // The Locations header row is the panel's only header (the
        // app bar is hidden on both panels): its back chevron
        // returns to Home, and the update / ping / overflow actions
        // that used to live in the toolbar live here now.
        findViewById<View>(R.id.locations_back)?.setOnClickListener {
            Breadcrumbs.record("locationsBack")
            showPanel(locations = false)
        }
        findViewById<View>(R.id.locations_update)?.setOnClickListener {
            Breadcrumbs.record("locationsUpdate")
            onUpdateAction()
        }
        findViewById<View>(R.id.locations_ping)?.setOnClickListener {
            Breadcrumbs.record("locationsPing")
            onPingAction()
        }
        findViewById<View>(R.id.locations_more)?.setOnClickListener { anchor ->
            Breadcrumbs.record("locationsMore")
            showLocationsOverflow(anchor)
        }
        findViewById<MaterialButtonToggleGroup>(R.id.locations_tabs)
            ?.addOnButtonCheckedListener { _, checkedId, isChecked ->
                if (!isChecked) return@addOnButtonCheckedListener
                locationsTab = if (checkedId == R.id.tab_all) {
                    LocationsLogic.Tab.ALL
                } else {
                    LocationsLogic.Tab.RECOMMENDED
                }
                applyLocationsPresentation(animate = true)
            }
        findViewById<EditText>(R.id.locations_search)
            ?.addTextChangedListener(object : TextWatcher {
                override fun beforeTextChanged(s: CharSequence?, a: Int, b: Int, c: Int) {}
                override fun onTextChanged(s: CharSequence?, a: Int, b: Int, c: Int) {}
                override fun afterTextChanged(editable: Editable?) {
                    val text = editable?.toString().orEmpty()
                    pendingSearch?.let { searchHandler.removeCallbacks(it) }
                    val runnable = Runnable {
                        locationsQuery = text
                        applyLocationsPresentation(animate = false)
                    }
                    pendingSearch = runnable
                    // Debounce: rebuilding sections per keystroke is
                    // wasted work while the user is still typing.
                    searchHandler.postDelayed(runnable, 150L)
                }
            })
    }

    private fun applyLocationsPresentation(animate: Boolean) {
        adapter?.setLocationsPresentation(
            locationsTab, locationsQuery, SettingsStore.recentLocationKeys,
        )
        if (animate) {
            // Tab switch: the whole list crossfades/slides as one
            // surface in the tab's direction. The previous behaviour
            // re-ran the full staggered row entrance on every tab tap,
            // which re-animated rows the user was already looking at
            // and read as busy/stiff; the stagger is kept for genuine
            // content rebuilds (subscription updates).
            val direction = if (locationsTab == LocationsLogic.Tab.ALL) 1 else -1
            recyclerView.post {
                with(Motion) { recyclerView.animateContentIn(direction) }
            }
        }
    }

    override fun lockOrientation() {
        savedOrientation = requestedOrientation
        @Suppress("DEPRECATION")
        val rotation = windowManager.defaultDisplay.rotation
        requestedOrientation = when (rotation) {
            Surface.ROTATION_90 -> ActivityInfo.SCREEN_ORIENTATION_LANDSCAPE
            Surface.ROTATION_180 -> ActivityInfo.SCREEN_ORIENTATION_REVERSE_PORTRAIT
            Surface.ROTATION_270 -> ActivityInfo.SCREEN_ORIENTATION_REVERSE_LANDSCAPE
            else -> ActivityInfo.SCREEN_ORIENTATION_PORTRAIT
        }
    }

    override fun restoreOrientation() {
        requestedOrientation = savedOrientation
    }

    override fun refreshDrawerInfo() {
        val menu = navigationView.menu
        menu.findItem(R.id.nav_traffic)?.title = "Traffic: ${AppState.traffic}"
        menu.findItem(R.id.nav_date)?.title = "Expires: ${AppState.endDate}"
        menu.findItem(R.id.nav_token)?.title = AppState.subToken.ifEmpty { "-" }
    }

    override fun showExpiredDialog() {
        if (isFinishing) return
        AlertDialog.Builder(this, R.style.ThemeOverlay_V2PLUS_DialogMotion)
            .setTitle("Invalid subscription")
            .setMessage("Your subscription token is invalid or has expired. Edit the token, or remove the subscription.")
            .setPositiveButton("Edit token") { _, _ ->
                @Suppress("DEPRECATION")
                with(Motion) { startActivityForResultSmooth(Intent(this@MainActivity, EditTokenActivity::class.java), REQUEST_EDIT_TOKEN) }
            }
            .setNegativeButton("Remove current subscription") { _, _ -> removeSubscription() }
            .show()
    }

    /**
     * Audit F4: a tapped v2plus:// link must not silently swap the
     * user's subscription for the link's token. The decision callback
     * fires exactly once — Replace, Cancel and dialog dismissal
     * (back button / touch outside) all resolve it.
     */
    override fun confirmReplaceSubscription(onDecision: (Boolean) -> Unit) {
        if (isFinishing) {
            onDecision(false)
            return
        }
        val decided = java.util.concurrent.atomic.AtomicBoolean(false)
        fun decide(value: Boolean) {
            if (decided.compareAndSet(false, true)) onDecision(value)
        }
        AlertDialog.Builder(this, R.style.ThemeOverlay_V2PLUS_DialogMotion)
            .setTitle("Replace subscription?")
            .setMessage(
                "This link will replace your current subscription. " +
                    "Your saved subscription and server list will be removed " +
                    "and replaced with the ones from the link."
            )
            .setPositiveButton("Replace") { _, _ -> decide(true) }
            .setNegativeButton("Cancel") { _, _ -> decide(false) }
            .setOnCancelListener { decide(false) }
            .show()
    }

    override fun showUpdateFailedDialog() {
        if (isFinishing) return
        AlertDialog.Builder(this, R.style.ThemeOverlay_V2PLUS_DialogMotion)
            .setTitle("Update failed")
            .setMessage("Couldn't update the subscription. Check your connection and try again.")
            .setPositiveButton("Retry") { _, _ ->
                if (isOnline()) {
                    SubscriptionFlows.updateSubscription(explicit = true)
                } else {
                    toastLong(getString(R.string.check_connection))
                }
            }
            .setNegativeButton("Close", null)
            .show()
    }

    override fun wipeSubscription() {
        CoreBridge.stopVpn(this)
        // Invalidate any in-flight ping/update results for the old list.
        AppState.configGeneration.incrementAndGet()
        val fresh = arrayListOf(ServerConfig(MainApplication.AUTO_CONNECT_NAME, "[]"))
        AppState.configs = fresh
        AppState.selectedPos = 0
        AppState.selectedConfig = fresh.first()
        try {
            SettingsStore.configs = fresh
        } catch (e: Exception) {
            // Non-fatal.
        }
        SettingsStore.selectedPos = 0
        AppState.traffic = "-"
        AppState.endDate = "-"
        SettingsStore.traffic = "-"
        SettingsStore.endDate = "-"
        rebuildAdapter()
        refreshDrawerInfo()
    }

    override fun isOnline(): Boolean {
        val cm = getSystemService(Context.CONNECTIVITY_SERVICE) as ConnectivityManager
        val network = cm.activeNetwork ?: return false
        val caps = cm.getNetworkCapabilities(network) ?: return false
        return caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET)
    }

    /** The original x(): wipe plus removing the token itself. */
    private fun removeSubscription() {
        wipeSubscription()
        AppState.subToken = ""
        SettingsStore.remove(SettingsStore.KEY_SUB_TOKEN)
        AppState.updateSubHash = ""
        SettingsStore.updateSubHash = ""
        refreshDrawerInfo()
    }

    private fun toastLong(message: String) {
        Toast.makeText(this, message, Toast.LENGTH_LONG).show()
    }

    companion object {
        private const val REQUEST_EDIT_TOKEN = 45
        private const val REQUEST_NOTIFICATIONS = 85
        private const val REQUEST_VPN_PERMISSION = 0
    }
}
