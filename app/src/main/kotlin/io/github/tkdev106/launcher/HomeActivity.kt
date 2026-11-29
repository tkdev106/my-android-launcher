package io.github.tkdev106.launcher

import android.Manifest
import android.accessibilityservice.AccessibilityService
import android.app.Activity
import android.app.WallpaperManager
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.PackageManager
import android.graphics.Color
import android.net.Uri
import android.os.Bundle
import android.provider.Settings
import android.view.Gravity
import android.view.View
import android.view.WindowInsets
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.Space
import android.widget.Toast
import android.window.OnBackInvokedCallback
import android.window.OnBackInvokedDispatcher
import io.github.tkdev106.launcher.Ui.dp
import io.github.tkdev106.launcher.core.Folder
import io.github.tkdev106.launcher.core.Gesture
import io.github.tkdev106.launcher.core.GestureClassifier
import io.github.tkdev106.launcher.core.HealthSnapshot
import io.github.tkdev106.launcher.core.HomeAction
import io.github.tkdev106.launcher.core.LauncherConfig
import io.github.tkdev106.launcher.core.StepsProgress
import java.time.LocalDateTime
import java.time.ZoneId

/**
 * ホーム画面（docs/spec.md「ホーム画面」「2ページ目（ヘルス）」）。1ページ目は上から 時計・天気・予定・余白・再生中の曲・アプリ4つ、
 * 2ページ目はヘルス。ページ点とドックは両ページで共通にして下に固定する。
 * アプリ一覧とフォルダの窓は、別の画面にせずこの上に重ねて開く（開く速さのため）。
 */
class HomeActivity : Activity() {
    private val catalog by lazy { Launcher.catalog(this) }
    private val store by lazy { Launcher.store(this) }
    private val icons by lazy { Launcher.icons(this) }
    private val weatherSource by lazy { WeatherSource(this) }
    private val calendar by lazy { CalendarSource(this) }
    private val healthSource by lazy { HealthSource(this) }
    private var healthData = HealthSnapshot()
    private var healthReadAt = 0L
    private var healthAsked = false

    private lateinit var root: GestureLayer
    private lateinit var clock: ClockPanel
    private lateinit var weather: WeatherPanel
    private lateinit var agenda: AgendaPanel
    private lateinit var nowPlaying: NowPlayingPanel
    private lateinit var nowPlayingSource: NowPlayingSource
    private lateinit var appsRow: LinearLayout
    private lateinit var dock: LinearLayout
    private lateinit var home: FrameLayout
    private lateinit var pager: HomePager
    private lateinit var dots: PageDots
    private lateinit var health: HealthPage
    private lateinit var drawer: DrawerView
    private lateinit var folder: FolderWindow

    private var shownVersion = -1
    private var config: LauncherConfig? = null
    private var overlayBack: OnBackInvokedCallback? = null

    private var agendaReadAt = 0L
    private val wallpaperRotator by lazy { WallpaperRotator(applicationContext) }

    private val tick = object : BroadcastReceiver() {
        override fun onReceive(context: Context, intent: Intent) {
            updateClockAndAgenda(force = false)
            if (pager.page == HEALTH_PAGE) updateHealth(read = System.currentTimeMillis() - healthReadAt >= 5 * 60 * 1000L)
            // ホームを開いたまま1時間たったときも替える
            rotateWallpaper()
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        root = GestureLayer(this, ::onGesture)

        clock = ClockPanel(this)
        weather = WeatherPanel(this) { weatherSource.openYahoo() }
        agenda = AgendaPanel(this, onOpen = { calendar.open(it) }, onOpenApp = { calendar.openApp() }, onAllow = { requestPermissions(arrayOf(Manifest.permission.READ_CALENDAR), CALENDAR_REQUEST) })
        nowPlaying = NowPlayingPanel(this, onOpen = { nowPlayingSource.open(it, catalog) }, onToggle = { nowPlayingSource.toggle() },
            onAllow = { nowPlayingSource.openAccessSettings() })
        nowPlayingSource = NowPlayingSource(this) { state, access -> nowPlaying.update(state, access) }
        appsRow = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL }
        dock = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL }

        val first = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(20), dp(32), dp(20), dp(HomeLayout.BOTTOM_BAR))
            addView(clock)
            addView(weather, lp(top = 24))
            addView(agenda, lp(top = 20))
            addView(Space(context), LinearLayout.LayoutParams(0, 0, 1f))
            addView(nowPlaying, lp())
            addView(appsRow, lp(top = 22))
        }
        health = HealthPage(this, onOpen = { HealthSource.openNothingX(this) }, onAllow = ::askHealth)
        pager = HomePager(this) { p ->
            dots.current = p
            if (p == HEALTH_PAGE) updateHealth(read = true)
        }
        pager.addView(first)
        pager.addView(health)
        // ページ点とドックはどちらのページでも同じ位置に置き、めくっても動かさない
        dots = PageDots(this, offAlpha = 102).apply {
            count = 2
            background = Ui.pill(context, Color.parseColor("#800B0B0A"), 8f)
        }
        val bottomBar = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(20), 0, dp(20), dp(16))
            addView(dots, LinearLayout.LayoutParams(dp(36), dp(16)).apply { gravity = Gravity.CENTER_HORIZONTAL })
            addView(dock, lp(top = 8))
        }
        home = FrameLayout(this).apply {
            addView(pager, FrameLayout.LayoutParams(FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.MATCH_PARENT))
            addView(bottomBar, FrameLayout.LayoutParams(FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.WRAP_CONTENT, Gravity.BOTTOM))
        }
        drawer = DrawerView(this, onLaunch = { app, v -> catalog.launch(app.key, v) }, onOpenFolder = { f, v -> openFolder(f.apps.map { it.key }, v, own = false) }, onClose = ::closeDrawer)
        drawer.visibility = View.GONE
        folder = FolderWindow(this) { key, v -> catalog.launch(key, v) }
        folder.onClosed = ::overlayChanged

        root.addView(home, FrameLayout.LayoutParams(FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.MATCH_PARENT))
        root.addView(drawer, FrameLayout.LayoutParams(FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.MATCH_PARENT))
        root.addView(folder, FrameLayout.LayoutParams(FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.MATCH_PARENT))
        // 画面の端まで描く前提で、ステータスバーとナビゲーションバーの分だけ内側に寄せる
        root.setOnApplyWindowInsetsListener { v, insets ->
            val bars = insets.getInsets(WindowInsets.Type.systemBars() or WindowInsets.Type.ime())
            v.setPadding(bars.left, bars.top, bars.right, bars.bottom)
            insets
        }
        setContentView(root)

        // ホームでの「戻る」は何もしない（ランチャー自身が背面に回って黒い画面になるのを避ける）
        onBackInvokedDispatcher.registerOnBackInvokedCallback(OnBackInvokedDispatcher.PRIORITY_DEFAULT) {}

        catalog.addListener {
            icons.clear()
            bindConfig(force = true)
        }
        askPermissionsOnce()
    }

    private fun lp(top: Int = 0) = LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT).apply { topMargin = dp(top) }

    override fun onResume() {
        super.onResume()
        // 画面を消す途中で落ちていたら、縮めたままのタイムアウトを戻す
        ScreenOff.restore(this)
        bindConfig(force = false)
        updateClockAndAgenda()
        registerReceiver(tick, IntentFilter().apply {
            addAction(Intent.ACTION_TIME_TICK)
            addAction(Intent.ACTION_TIME_CHANGED)
            addAction(Intent.ACTION_TIMEZONE_CHANGED)
        }, RECEIVER_NOT_EXPORTED)
        val today = LocalDateTime.now().toLocalDate()
        weather.update(weatherSource.cached(today))
        weatherSource.refresh(today) { weather.update(it) }
        nowPlayingSource.start()
        window.decorView.post { pinWallpaper() }
        rotateWallpaper()
        if (pager.page == HEALTH_PAGE) updateHealth(read = true)
    }

    /** 2ページ目は見えている間だけ読む。read が false なら読んだ値のまま時刻の分だけ描き直す */
    private fun updateHealth(read: Boolean) {
        val goal = config?.stepGoal ?: StepsProgress.DEFAULT_GOAL
        val permitted = healthSource.permitted
        health.update(HealthView(healthData, permitted, LocalDateTime.now(), goal))
        if (!read || !permitted) return
        healthReadAt = System.currentTimeMillis()
        healthSource.read { data ->
            healthData = data
            health.update(HealthView(data, healthSource.permitted, LocalDateTime.now(), config?.stepGoal ?: StepsProgress.DEFAULT_GOAL))
        }
    }

    /** 1度断られたあとは、Android がダイアログを出さないことがあるので Health Connect の権限の画面を開く */
    private fun askHealth() {
        if (healthAsked) {
            runCatching { startActivity(HealthSource.manageIntent(this)) }
            return
        }
        healthAsked = true
        requestPermissions(HealthSource.PERMISSIONS, HEALTH_REQUEST)
    }

    private fun rotateWallpaper() {
        wallpaperRotator.rotateInBackground(config?.wallpaperFolder)
    }

    override fun onAttachedToWindow() {
        super.onAttachedToWindow()
        pinWallpaper()
    }

    /**
     * 壁紙を真ん中に固定する（docs/spec.md「壁紙はスクロールしない」）。何も指定しないと、システムは最後に位置を指定した
     * アプリ（更新の間に一瞬だけ表に出た Pixel のホームなど）の値を使い続けるので、壁紙が横にずれて見える
     */
    private fun pinWallpaper() {
        val token = window.decorView.windowToken ?: return
        WallpaperManager.getInstance(this).apply {
            setWallpaperOffsetSteps(0f, 0f)
            setWallpaperOffsets(token, 0.5f, 0.5f)
        }
    }

    override fun onPause() {
        super.onPause()
        unregisterReceiver(tick)
        nowPlayingSource.stop()
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        // ホームボタンでは、何も開いていなければ1ページ目に戻す（開いていればまずそれを閉じる）
        if (!folder.isOpen && drawer.visibility != View.VISIBLE) pager.show(0, animate = true)
        folder.close()
        closeDrawer()
    }

    /** カレンダーは毎分は読まず、15分ごとと画面に戻ったときだけ読む（毎分の読み出しは軽さに響くため） */
    private fun updateClockAndAgenda(force: Boolean = true) {
        val now = LocalDateTime.now()
        clock.update(now)
        val t = System.currentTimeMillis()
        if (force || t - agendaReadAt >= 15 * 60 * 1000L) {
            agendaReadAt = t
            agenda.update(calendar.lines(now, ZoneId.systemDefault()), calendar.permitted)
        }
    }

    private fun bindConfig(force: Boolean) {
        if (!force && shownVersion == store.version && config != null) return
        val c = store.load(catalog.apps)
        config = c
        shownVersion = store.version
        if (force) icons.clear()
        bindApps(c)
        bindDock(c)
        drawer.bind(catalog.apps, c.drawerFolders)
        drawer.warmUp()
    }

    private fun bindApps(c: LauncherConfig) {
        appsRow.removeAllViews()
        val size = dp(56)
        c.homeApps.forEach { s ->
            val cell = FrameLayout(this)
            cell.addView(circleButton(this, catalog.label(s.app), size, {
                icons.custom(s.icon, size, Ui.CIRCLE) ?: icons.app(s.app, size, border = false)
            }) { catalog.launch(s.app, it) }.apply { layoutParams = FrameLayout.LayoutParams(size, size, Gravity.CENTER) })
            appsRow.addView(cell, LinearLayout.LayoutParams(0, size, 1f))
        }
    }

    private fun bindDock(c: LauncherConfig) {
        dock.removeAllViews()
        val size = dp(52)
        fun slot(view: View?) {
            val cell = FrameLayout(this)
            if (view != null) cell.addView(view, FrameLayout.LayoutParams(size, size, Gravity.CENTER))
            dock.addView(cell, LinearLayout.LayoutParams(0, size, 1f))
        }
        fun folderButton(f: Folder) = circleButton(this, f.name, size, {
            icons.custom(f.icon, size, Ui.CIRCLE_DOCK, border = true) ?: icons.folder(f.name, f.apps, size)
        }) { openFolder(f.apps, it) }
        slot(folderButton(c.dockLeft))
        slot(null)
        slot(circleButton(this, "アプリ一覧", size, {
            icons.custom(c.drawerButtonIcon, size, Ui.CIRCLE_DOCK) ?: icons.glyph(R.drawable.ic_drawer, size, Ui.CIRCLE_DOCK, scale = 0.38f)
        }) { openDrawer() })
        slot(null)
        slot(folderButton(c.dockRight))
    }

    private fun onGesture(g: Gesture) {
        if (drawer.visibility == View.VISIBLE || folder.isOpen) return
        when (GestureClassifier.actionFor(g)) {
            HomeAction.OPEN_DRAWER -> openDrawer()
            HomeAction.OPEN_NOTIFICATIONS -> if (!StatusBar.openNotifications(this)) global(AccessibilityService.GLOBAL_ACTION_NOTIFICATIONS)
            HomeAction.OPEN_RECENTS -> global(AccessibilityService.GLOBAL_ACTION_RECENTS)
            HomeAction.OPEN_QUICK_SETTINGS -> if (!StatusBar.openQuickSettings(this)) global(AccessibilityService.GLOBAL_ACTION_QUICK_SETTINGS)
            HomeAction.LOCK_SCREEN -> lockScreen()
            HomeAction.OPEN_EDIT_MODE -> startActivity(Intent(this, EditActivity::class.java))
        }
    }

    /** タイムアウトを縮めて消す。許可が無ければ、ユーザー補助がオンならそれで消し、どちらも無ければ許可を求める */
    private fun lockScreen() {
        if (ScreenOff.start(this)) return
        if (GestureAccessibilityService.perform(AccessibilityService.GLOBAL_ACTION_LOCK_SCREEN)) return
        Toast.makeText(this, "「システム設定の変更」を許可すると、ダブルタップで画面を消せます", Toast.LENGTH_LONG).show()
        startActivity(ScreenOff.requestIntent(this))
    }

    private fun global(action: Int) {
        if (GestureAccessibilityService.perform(action)) return
        Toast.makeText(this, "ユーザー補助の「${getString(R.string.accessibility_label)}」をオンにしてください", Toast.LENGTH_LONG).show()
        startActivity(Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS))
    }

    private fun openDrawer() {
        if (drawer.visibility == View.VISIBLE) return
        drawer.reset()
        drawer.visibility = View.VISIBLE
        drawer.alpha = 0f
        drawer.translationY = dp(40).toFloat()
        drawer.animate().alpha(1f).translationY(0f).setDuration(180).start()
        // ドロワーの背景は壁紙だけにする（ホームの時計や天気が透けて重ならないように）
        home.animate().alpha(0f).setDuration(150).withEndAction { home.visibility = View.INVISIBLE }.start()
        root.active = false
        overlayChanged()
    }

    private fun closeDrawer() {
        if (drawer.visibility != View.VISIBLE) return
        drawer.hideKeyboard()
        home.visibility = View.VISIBLE
        home.animate().alpha(1f).setDuration(150).start()
        drawer.animate().alpha(0f).translationY(dp(40).toFloat()).setDuration(150).withEndAction {
            drawer.visibility = View.GONE
            overlayChanged()
        }.start()
        root.active = true
    }

    private fun openFolder(apps: List<io.github.tkdev106.launcher.core.AppKey>, anchor: View, own: Boolean = true) {
        folder.open(apps, anchor, own)
        root.active = false
        overlayChanged()
    }

    private fun overlayChanged() {
        val open = drawer.visibility == View.VISIBLE || folder.visibility == View.VISIBLE
        if (open && overlayBack == null) {
            val cb = OnBackInvokedCallback {
                if (folder.isOpen) folder.close() else closeDrawer()
            }
            overlayBack = cb
            onBackInvokedDispatcher.registerOnBackInvokedCallback(OnBackInvokedDispatcher.PRIORITY_OVERLAY, cb)
        } else if (!open) {
            overlayBack?.let { onBackInvokedDispatcher.unregisterOnBackInvokedCallback(it) }
            overlayBack = null
            root.active = true
        }
    }

    /** カレンダーと位置の許可は初回に1度だけ聞く。断られても、予定の1行や編集モードから聞き直せる */
    private fun askPermissionsOnce() {
        val prefs = getSharedPreferences("home", MODE_PRIVATE)
        if (prefs.getBoolean("askedPermissions", false)) return
        prefs.edit().putBoolean("askedPermissions", true).apply()
        val wanted = arrayOf(Manifest.permission.READ_CALENDAR, Manifest.permission.ACCESS_COARSE_LOCATION)
            .filter { checkSelfPermission(it) != PackageManager.PERMISSION_GRANTED }
        if (wanted.isNotEmpty()) requestPermissions(wanted.toTypedArray(), 1)
    }

    override fun onRequestPermissionsResult(requestCode: Int, permissions: Array<out String>, grantResults: IntArray) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults)
        if (requestCode == HEALTH_REQUEST) {
            updateHealth(read = true)
            return
        }
        // 2回断ると Android はもう聞いてくれないので、アプリの設定画面から許可してもらう
        if (requestCode == CALENDAR_REQUEST && !calendar.permitted && !shouldShowRequestPermissionRationale(Manifest.permission.READ_CALENDAR)) {
            startActivity(Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.fromParts("package", packageName, null)))
        }
        updateClockAndAgenda()
    }

    companion object {
        private const val CALENDAR_REQUEST = 2
        private const val HEALTH_REQUEST = 3
        private const val HEALTH_PAGE = 1
    }
}
