package com.example.automediaplayer.ui

import android.Manifest
import android.app.ActivityOptions
import android.app.Dialog
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.ServiceConnection
import android.content.pm.PackageManager
import android.content.res.ColorStateList
import android.hardware.display.DisplayManager
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.util.Log
import android.view.Display
import android.view.View
import android.view.WindowManager
import android.view.inputmethod.InputMethodManager
import android.widget.ImageView
import android.widget.SeekBar
import android.widget.TextView
import android.widget.Toast
import androidx.activity.OnBackPressedCallback
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.ContextCompat
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowInsetsControllerCompat
import androidx.core.widget.doAfterTextChanged
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.lifecycleScope
import androidx.lifecycle.repeatOnLifecycle
import androidx.recyclerview.widget.ConcatAdapter
import androidx.recyclerview.widget.LinearLayoutManager
import com.example.automediaplayer.R
import com.example.automediaplayer.adapter.AudiobookLibraryAdapter
import com.example.automediaplayer.adapter.MusicListAdapter
import com.example.automediaplayer.adapter.RadioAdapter
import com.example.automediaplayer.data.AudiobookBook
import com.example.automediaplayer.data.AudiobookBookProgressStore
import com.example.automediaplayer.data.AudiobookLibrary
import com.example.automediaplayer.data.AudiobookSpeed
import com.example.automediaplayer.data.InstallerVolumeDetector
import com.example.automediaplayer.data.MusicRepository
import com.example.automediaplayer.data.PinyinDictionary
import com.example.automediaplayer.data.PinyinDictionaryProvider
import com.example.automediaplayer.data.PinyinMatcher
import com.example.automediaplayer.data.PlaybackStateStore
import com.example.automediaplayer.data.RadioCustomStations
import com.example.automediaplayer.data.RadioQuery
import com.example.automediaplayer.data.RadioStationCatalog
import com.example.automediaplayer.data.RadioUrlValidator
import com.example.automediaplayer.data.SortMode
import com.example.automediaplayer.data.UsbStorageLogic
import com.example.automediaplayer.data.UsbStorageLogic.UsbPlaybackSnapshot
import com.example.automediaplayer.databinding.ActivityMainBinding
import com.example.automediaplayer.databinding.DialogRadioUrlBinding
import com.example.automediaplayer.innovation.InnovationSettings
import com.example.automediaplayer.integration.UsbDeviceMonitor
import com.example.automediaplayer.integration.UsbStorageEvent
import com.example.automediaplayer.lyrics.LrcParser
import com.example.automediaplayer.lyrics.Lyrics
import com.example.automediaplayer.lyrics.LyricsRepository
import com.example.automediaplayer.model.MusicData
import com.example.automediaplayer.model.PlayMode
import com.example.automediaplayer.model.RadioStation
import com.example.automediaplayer.playback.AudioFocusNotice
import com.example.automediaplayer.playback.MusicPlayService
import com.example.automediaplayer.playback.PlaybackController
import com.example.automediaplayer.playback.PlaybackState
import android.graphics.Rect
import com.example.automediaplayer.playback.CoverArtLoader
import com.example.automediaplayer.safety.DriveMode
import com.example.automediaplayer.safety.DriveSafetyController
import com.example.automediaplayer.safety.DriveSafetyState
import com.example.automediaplayer.safety.DriveSpeedSource
import com.example.automediaplayer.ui.keyboard.KeyboardController
import com.example.automediaplayer.util.PermissionUtils
import com.example.automediaplayer.util.TimeUtils
import java.io.Closeable
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

/**
 * 主驾屏界面：导航、播放页、媒体库、播放队列。
 *
 * P1 起接入真实链路：运行时权限 → MediaStore 扫描 → MediaPlayer 播放。
 */
class MainActivity : AppCompatActivity() {

    private lateinit var binding: ActivityMainBinding
    private lateinit var repository: MusicRepository
    /** 持久化快照：UI 只读取排序模式，播放进度由 Service / Controller 写入。 */
    private lateinit var stateStore: PlaybackStateStore
    private lateinit var libraryAdapter: MusicListAdapter
    private lateinit var queueAdapter: MusicListAdapter
    /** v0.9.5：有声书二级列表（书目 / 章节），与音乐列表共用同一个 RecyclerView。 */
    private lateinit var audiobookAdapter: AudiobookLibraryAdapter
    private lateinit var bookProgressStore: AudiobookBookProgressStore
    private lateinit var chapterBackCallback: OnBackPressedCallback
    /** v0.9.6：自绘键盘；返回键优先收键盘，其次才是章节层。 */
    private lateinit var keyboardController: KeyboardController
    private lateinit var keyboardBackCallback: OnBackPressedCallback
    /** 拼音词典异步预热结果；null 表示尚未就绪，检索退化为原文包含。 */
    @Volatile
    private var pinyinDict: PinyinDictionary? = null

    /** 队列面板最近一次提交的歌曲 id，用于避免每个状态帧重复 submitList。 */
    private var renderedQueueIds: List<Long> = emptyList()
    private lateinit var coverArtLoader: CoverArtLoader

    /**
     * 播放核心由 [MusicPlayService] 独占持有。
     *
     * 绑定完成前为 null，此时命令进入 [pendingActions]，绑定成功后按顺序补执行，
     * 避免首次启动 / 尚未 bind 时点击播放被静默丢弃。
     */
    private var controller: PlaybackController? = null
    private var bindRequested = false
    private var stateJob: Job? = null
    private val pendingActions = mutableListOf<(PlaybackController) -> Unit>()

    /** P5 副驾屏：只持有 Presentation 与 DisplayListener，播放仍由 Service 单例负责。 */
    private var passengerDisplayListener: DisplayManager.DisplayListener? = null

    /**
     * v0.9.7：本实例落在哪块屏幕上（接管 / 投放都要按它判断）。
     *
     * 副屏实例在 onStart 登记占用并释放默认屏的投放；默认屏据此抑制副驾卡片。
     */
    private var observedDisplayId: Int = Display.DEFAULT_DISPLAY

    /** v1.0.1：副驾屏展示/抑制/内部跳转/占用状态机（纯 JVM，便于单测）。 */
    private val passengerPolicy = PassengerDisplayPolicy.forProcess()

    /**
     * v1.0.2 默认双屏：每个新建的非副屏主实例只自动尝试打开一次副屏。
     * 首次 onResume 无副屏时保留，待 onDisplayAdded（且 RESUMED）再尝试；
     * 启动成功/失败、用户点主屏按钮或副屏已由用户本次运行关闭 × 后置 false。
     */
    private var autoLaunchPending = false
    private var mainResumedForPassenger = false

    /** v1.0.1：统一的可取消延迟重投，避免旧 runnable 在关闭/失焦后又 show。 */
    /** 全量媒体库（同时作为播放队列），搜索只影响 [visibleSongs]。 */
    private var songs: List<MusicData> = emptyList()
    private var visibleSongs: List<MusicData> = emptyList()
    private var searchQuery = ""
    private var sortMode = SortMode.RECENT
    /** v0.9.1：媒体库页签（音乐 / 有声书）；搜索、排序、计数都在当前页签内生效。 */
    private var libraryTab = LibraryTab.MUSIC
    /** v0.9.5：有声书书目缓存（由 [AudiobookLibrary] 从全量曲目归组而来）。 */
    private var audiobookBooks: List<AudiobookBook> = emptyList()

    // ---------------------------------------------------------------------
    // v0.9.8 · 网络电台
    // ---------------------------------------------------------------------

    /** 内置清单 + 自定义台（自定义在前）。加载完成前为空。 */
    private var radioStations: List<RadioStation> = emptyList()
    /** 当前过滤结果（搜索 / 分类），只影响列表显示。 */
    private var visibleStations: List<RadioStation> = emptyList()
    private var radioLoaded = false
    private var radioLoadJob: Job? = null
    private lateinit var radioAdapter: RadioAdapter
    private lateinit var customStations: RadioCustomStations

    /** v0.9.5：非空表示处于某本书的章节层；null 表示书目层。 */
    private var openBookKey: String? = null
    /** 当前展示的主 Tab，用于返回键先退出章节层而不是退出 App。 */
    private var currentTab = Tab.PLAYER
    private var searchEmptyShown = false
    private var lastShownResumeCount = 0

    private var lastState: PlaybackState = PlaybackState()
    private var lastShownError: String? = null
    private var lastShownSkipCount = 0
    private var lastShownAllBroken = false
    private var lastShownFocusCount = 0
    private var isUserSeeking = false
    /** 当前已渲染封面的曲目 id（null = 占位）；避免进度刷新时反复设置同一张位图。 */
    private var shownCoverSongId: Long? = null
    private var queueScrolledSongId: Long? = null
    private var pendingPlayId: Long? = null
    private var permissionRequested = false
    private var notificationPermissionRequested = false
    private var loadJob: Job? = null
    private val reloadMutex = Mutex()

    /** v0.9.2 · LRC 歌词：按当前曲目异步加载，仅在行变化时更新主屏单行预览 */
    private lateinit var lyricsRepository: LyricsRepository
    private var lyricLoadJob: Job? = null
    private var lyricSongId: Long? = null
    private var currentLyrics: Lyrics? = null
    private var currentLyricIndex: Int = Int.MIN_VALUE
    private var currentLyricText: String? = null
    private var libraryObserver: Closeable? = null
    /** v1.0.0：USB U 盘插拔监听（onResume 启动，onPause 停止）。 */
    private var usbMonitor: UsbDeviceMonitor? = null
    /** v1.0.0：已拔出（被屏蔽）的可移除卷 id 集合；含 [UsbStorageLogic.ALL_REMOVABLE] 时屏蔽全部 U 盘。 */
    private val usbBlockedVolumes = mutableSetOf<String>()
    /** v1.0.0：已识别为系统安装盘 / 启动分区并跳过的可移除卷 id；只忽略、不触发刷新，曲库过滤阶段剔除其条目。 */
    private val usbInstallerIgnoredVolumes = mutableSetOf<String>()
    /** v1.0.0：当前已收到挂载事件且尚未收到拔出事件的可移除卷 id（安装盘异步检测的时序校验）。 */
    private val usbActiveVolumes = mutableSetOf<String>()
    /** v1.0.0：挂载后正在 IO 线程做安装盘检测的卷 id；检测完成前忽略其扫描完成事件。 */
    private val usbInstallerCheckPending = mutableSetOf<String>()
    /** v1.0.0：USB 自动快速刷新调度（与 clockHandler 等分离，便于统一取消）。 */
    private val usbRefreshHandler = Handler(Looper.getMainLooper())
    private val usbRefreshToken = Any()
    /**
     * v1.0.0：USB 拔出暂停抑制。当前曲目随拔出卷消失时置 true，
     * 期间 capturePlaybackSnapshot 强制 isPlaying=false 并忽略 stateStore 恢复，
     * 防止迟到的 pause 回调 + 延迟刷新自动 playAt 下一首；用户显式操作播放时清除。
     */
    private var usbRemovalPauseGuard = false
    /** v1.0.0：存在未完成的 USB 刷新（挂载/拔出/扫描完成/权限不足）；onPause 取消延迟任务后保留。 */
    private var usbRefreshPending = false
    /** v1.0.0：待完成刷新源自拔出事件（当前曲消失时暂停而非自动续播下一首）。 */
    private var usbPendingRemovalRefresh = false
    /** v1.0.0：尚未执行的 USB 延迟刷新数量；onPause 清理时若 > 0 则保留 pending。 */
    private var usbScheduledRefreshes = 0
    /** 主题切换等重建场景：先接管 Service 现有队列，避免 loadSongs 把播放重置到第 0 首。 */
    private var restoreFromService = false

    private val clockHandler = Handler(Looper.getMainLooper())
    private val clockTicker = object : Runnable {
        override fun run() {
            binding.textClock.text =
                SimpleDateFormat("HH:mm", Locale.getDefault()).format(Date())
            clockHandler.postDelayed(this, 30_000L)
        }
    }

    /** 播放提示状态条的自动隐藏计时；每次新提示都重置，避免逐帧刷新时闪断。 */
    /** 提示状态条：显示后自动隐藏，时间由每次显示重新计时，避免逐帧刷新时闪烁。 */
    private val noticeHandler = Handler(Looper.getMainLooper())
    private val hideNoticeRunnable = Runnable {
        binding.playerPanel.textPlaybackNotice.visibility = View.INVISIBLE
        // 警告退场后恢复歌词层（固定高度占位不变，不影响进度条位置）
        binding.playerPanel.textLyricPreview.visibility = View.VISIBLE
    }

    /**
     * v0.7.0 INN：无操作自动进入可视化。
     *
     * 只在”开关打开 + 正在播放 + 前台 resumed“时计时；触摸 / 按键、
     * 从可视化返回都会重新计时，避免自动进入后立刻再次弹出形成循环。
     */
    private val idleHandler = Handler(Looper.getMainLooper())
    private val idleRunnable = Runnable { openVisualizerIfIdle() }
    private var idleSuppressed = false
    private var idleTrackedPlaying = false
    private var visualizerLaunched = false

    private val permissionLauncher = registerForActivityResult(
        ActivityResultContracts.RequestPermission(),
    ) { granted -> onPermissionResult(granted) }

    /** API 33+ 通知权限；拒绝也不影响前台服务运行与播放。 */
    private val notificationPermissionLauncher = registerForActivityResult(
        ActivityResultContracts.RequestPermission(),
    ) { /* 结果不影响播放，仅决定通知是否可见。 */ }

    /** v0.9.0 安全：定位权限只用于读取 GPS 车速；拒绝则保持 UNKNOWN，不影响播放。 */
    private var locationPermissionRequested = false
    /** 只在本次进程内提示一次“车速不可用”。 */
    private var driveUnavailableNoticeShown = false
    private val locationPermissionLauncher = registerForActivityResult(
        ActivityResultContracts.RequestPermission(),
    ) { /* 结果不影响播放；DriveSafetyController 自行退化为 UNKNOWN。 */ }

    /**
     * 与 [MusicPlayService] 的连接。
     *
     * 注意：unbind 只断开 UI 与服务的连接，controller 仍由 Service 持有，播放不中断。
     */
    private val serviceConnection = object : ServiceConnection {
        override fun onServiceConnected(name: ComponentName?, service: IBinder?) {
            val bound = (service as? MusicPlayService.LocalBinder)?.getService() ?: return
            // onStop 之后才回调完成时立即解绑，避免连接泄漏。
            if (!lifecycle.currentState.isAtLeast(Lifecycle.State.STARTED)) {
                unbindPlaybackService()
                return
            }
            controller = bound.controller
            val queued = pendingActions.toList()
            pendingActions.clear()
            queued.forEach { it(bound.controller) }
            startStateCollection(bound.controller)
        }

        override fun onServiceDisconnected(name: ComponentName?) {
            bindRequested = false
            controller = null
            stateJob?.cancel()
            stateJob = null
        }
    }

    private enum class Tab { PLAYER, LIBRARY }

    /** v0.9.1：媒体库页签；v0.9.8 增加网络电台（与媒体库曲目互斥）。 */
    private enum class LibraryTab {
        MUSIC,
        AUDIOBOOK,
        RADIO,
    }

    private data class PlaybackSnapshot(
        val songId: Long?,
        val index: Int,
        val positionMs: Long,
        val isPlaying: Boolean,
    )

    override fun onCreate(savedInstanceState: Bundle?) {
        // 主题必须早于 super.onCreate：AppCompat 在 onCreate 内完成 values / values-night 选择。
        ThemeSettings.apply(this)
        super.onCreate(savedInstanceState)
        binding = ActivityMainBinding.inflate(layoutInflater)
        setContentView(binding.root)

        repository = MusicRepository(this)
        coverArtLoader = CoverArtLoader(this)
        lyricsRepository = LyricsRepository()
        bookProgressStore = AudiobookBookProgressStore(this)
        // P4：排序模式先按上次退出时的选择恢复，首次扫描就使用正确顺序。
        stateStore = PlaybackStateStore(this)
        sortMode = stateStore.loadSortMode()

        enableImmersiveMode()
        setupLists()
        setupNavigation()
        setupPlayerControls()
        setupSeekBar()
        setupLibraryActions()
        setupLibraryTabs()
        setupChapterLayer()
        // 必须在章节返回回调之后注册，返回键才能「先收键盘、再回书目」。
        setupKeyboard()
        prewarmPinyin()
        customStations = RadioCustomStations(this)
        loadRadioStations()
        updateSortLabel()
        selectTab(Tab.PLAYER)
        // 主题切换会重建 Activity，搜索词与当前页签在此恢复，播放状态由 Service 持有。
        restoreUiState(savedInstanceState)
        // v1.0.2 冷启动默认双屏：仅新建的非副屏主实例尝试一次自动打开副屏。
        autoLaunchPending = savedInstanceState == null &&
            currentDisplayId() == Display.DEFAULT_DISPLAY

        // v0.9.7：先确定本实例落在哪块屏，再决定是否隐藏副驾入口 / 登记占用。
        observedDisplayId = currentDisplayId()
        passengerPolicy.syncSuppressed(PassengerDisplaySettings.isSuppressed(this))
        if (isOnPassengerDisplay()) {
            // 副屏已经是完整主界面，不需要再给自己投放副驾卡片，也不展示「副驾屏」入口。
            binding.btnPassengerOpen.visibility = View.GONE
        }

        if (savedInstanceState != null) {
            // 重建：不主动扫描/重置队列，等 Service 回放当前队列后直接接管。
            restoreFromService = true
        } else if (PermissionUtils.hasAudioPermission(this)) {
            loadSongs()
        } else {
            showPermissionState()
        }

        observeDriveSafety()
        if (PermissionUtils.hasAudioPermission(this)) maybeRequestLocationPermission()
    }

    /** v0.9.0 安全：订阅车速状态，随 Activity 的 STARTED 生命周期收起。 */
    private fun observeDriveSafety() {
        lifecycleScope.launch {
            repeatOnLifecycle(Lifecycle.State.STARTED) {
                DriveSafetyController.state.collect { state -> renderDriveSafety(state) }
            }
        }
    }

    /**
     * v0.9.0 安全：
     * - 行驶中禁用搜索、设置入口与可视化入口，但不影响列表点播与播放控制；
     * - PARKED / UNKNOWN 恢复；UNKNOWN 时给出一次“车速不可用”提示。
     *
     * v0.9.7：副驾屏（非默认 display）不受行驶限制，也不显示顶栏行车警告条。
     */
    private fun renderDriveSafety(state: DriveSafetyState) {
        val driving = state.mode == DriveMode.DRIVING && !isOnPassengerDisplay()
        val targetAlpha = if (driving) 0.5f else 1f

        binding.libraryPanel.searchLibrary.isEnabled = !driving
        binding.libraryPanel.searchField.alpha = targetAlpha
        binding.navSettings.isEnabled = !driving
        binding.navSettings.alpha = targetAlpha
        binding.playerPanel.btnVisualizer.isEnabled = !driving
        binding.playerPanel.btnVisualizer.alpha = targetAlpha
        // v0.9.8：添加自定义电台与搜索同级门控（按钮只在电台页签可见）。
        binding.libraryPanel.btnAddRadio.isEnabled = !driving
        binding.libraryPanel.btnAddRadio.alpha = targetAlpha
        binding.textDriveMode.visibility = if (driving) View.VISIBLE else View.GONE

        if (driving) {
            // 行驶态切换瞬间若键盘仍开着，立即收起，避免继续输入。
            if (::keyboardController.isInitialized) keyboardController.hide()
            val search = binding.libraryPanel.searchLibrary
            if (search.hasFocus()) {
                search.clearFocus()
                val imm = getSystemService(Context.INPUT_METHOD_SERVICE) as? InputMethodManager
                imm?.hideSoftInputFromWindow(search.windowToken, 0)
            }
        }

        if (state.mode == DriveMode.UNKNOWN &&
            state.source == DriveSpeedSource.SOURCE_UNAVAILABLE &&
            !isOnPassengerDisplay() &&
            !driveUnavailableNoticeShown
        ) {
            driveUnavailableNoticeShown = true
            showPlaybackNotice(getString(R.string.drive_speed_unavailable))
        }
    }

    /** v0.9.0 安全：只在首次（且未授权）时询问定位；拒绝后不再反复弹窗。 */
    private fun maybeRequestLocationPermission() {
        if (locationPermissionRequested) return
        if (ContextCompat.checkSelfPermission(
                this,
                Manifest.permission.ACCESS_FINE_LOCATION,
            ) == PackageManager.PERMISSION_GRANTED
        ) {
            return
        }
        if (shouldShowRequestPermissionRationale(Manifest.permission.ACCESS_FINE_LOCATION)) return
        locationPermissionRequested = true
        runCatching { locationPermissionLauncher.launch(Manifest.permission.ACCESS_FINE_LOCATION) }
            .onFailure { Log.w(TAG, "location permission request failed", it) }
    }

    private fun setupLists() {
        libraryAdapter = MusicListAdapter(coverArtLoader) { song -> onSongClick(song) }
        queueAdapter = MusicListAdapter(coverArtLoader) { song -> onSongClick(song) }
        audiobookAdapter = AudiobookLibraryAdapter(
            onBookClick = { row -> openBook(row.key) },
            onChapterClick = { row -> onChapterClick(row.trackId) },
        )
        radioAdapter = RadioAdapter(onClick = { station -> onRadioClick(station) })

        binding.libraryPanel.libraryList.apply {
            layoutManager = LinearLayoutManager(this@MainActivity)
            // v0.9.5：音乐列表与有声书二级列表常驻同一个 RecyclerView（ConcatAdapter），
            // 避免切换 adapter 触发 MusicListAdapter.onDetachedFromRecyclerView 取消封面协程。
            // v0.9.8：电台作为第三个常驻段，三页签互斥，同一时刻只有一段有内容。
            adapter = ConcatAdapter(libraryAdapter, audiobookAdapter, radioAdapter)
            itemAnimator = Motion.listAnimator()
        }
        binding.queueList.apply {
            layoutManager = LinearLayoutManager(this@MainActivity)
            adapter = queueAdapter
            itemAnimator = Motion.listAnimator()
            addItemDecoration(object : androidx.recyclerview.widget.RecyclerView.ItemDecoration() {
                override fun getItemOffsets(
                    outRect: Rect,
                    view: View,
                    parent: androidx.recyclerview.widget.RecyclerView,
                    state: androidx.recyclerview.widget.RecyclerView.State,
                ) {
                    outRect.bottom = (3 * resources.displayMetrics.density).toInt()
                }
            })
        }

        libraryAdapter.submitList(emptyList())
        queueAdapter.submitList(emptyList())
        audiobookAdapter.submitBooks(emptyList())
        radioAdapter.submitList(emptyList())
        renderCounts()
    }

    private fun setupNavigation() {
        binding.navPlay.setOnClickListener { selectTab(Tab.PLAYER) }
        binding.navLibrary.setOnClickListener { selectTab(Tab.LIBRARY) }
        binding.navSettings.setOnClickListener {
            if (!DriveSafetyController.canOpenSettings(isDriverDisplay = !isOnPassengerDisplay())) {
                Toast.makeText(this, R.string.drive_settings_blocked, Toast.LENGTH_SHORT).show()
                return@setOnClickListener
            }
            if (::keyboardController.isInitialized) keyboardController.hide()
            startActivity(Intent(this, SettingsActivity::class.java))
        }
        // 副驾屏手动重开入口：顶栏按钮在播放页与媒体库页共用。
        binding.btnPassengerOpen.setOnClickListener {
            if (::keyboardController.isInitialized) keyboardController.hide()
            showPassengerScreen()
        }
    }

    private fun setupPlayerControls() {
        binding.playerPanel.btnPlayPause.setOnClickListener {
            if (!PermissionUtils.hasAudioPermission(this)) {
                showPermissionState()
                requestAudioPermission()
                return@setOnClickListener
            }
            clearUsbRemovalPauseGuard()
            startPlaybackService()
            withController { it.togglePlayPause() }
        }
        binding.playerPanel.btnPrevious.setOnClickListener {
            clearUsbRemovalPauseGuard()
            startPlaybackService()
            withController { it.previous() }
        }
        binding.playerPanel.btnNext.setOnClickListener {
            clearUsbRemovalPauseGuard()
            startPlaybackService()
            withController { it.next() }
        }
        binding.playerPanel.btnMode.setOnClickListener { withController { it.cycleMode() } }
        // v0.9.8：直播失败后点状态文字即重连当前台（不自动连跳）。
        binding.playerPanel.textPlayState.setOnClickListener {
            if (lastState.isLive && lastState.error != null) {
                clearUsbRemovalPauseGuard()
                startPlaybackService()
                withController { it.retryCurrent() }
            }
        }
        // 手动进入可视化：与设置页预览同一入口；打开后抑制自动进入，避免立刻自弹。
        binding.playerPanel.btnVisualizer.setOnClickListener {
            if (::keyboardController.isInitialized) keyboardController.hide()
            // v0.9.7：副驾屏不受行驶限制，直接进入可视化。
            if (!isOnPassengerDisplay()) {
                when (DriveSafetyController.state.value.mode) {
                    DriveMode.DRIVING -> {
                        Toast.makeText(this, R.string.drive_visualizer_blocked, Toast.LENGTH_SHORT).show()
                        return@setOnClickListener
                    }
                    DriveMode.UNKNOWN -> Toast.makeText(
                        this,
                        R.string.drive_visualizer_unknown,
                        Toast.LENGTH_SHORT,
                    ).show()
                    DriveMode.PARKED -> Unit
                }
            }
            idleSuppressed = true
            visualizerLaunched = true
            cancelIdleTimer()
            runCatching { startActivity(Intent(this, VisualizerActivity::class.java)) }
                .onFailure {
                    visualizerLaunched = false
                    Log.w(TAG, "手动打开可视化失败", it)
                }
        }
    }

    private fun setupLibraryActions() {
        binding.libraryPanel.btnRescan.setOnClickListener { rescanLibrary() }
        binding.libraryPanel.btnRetry.setOnClickListener { rescanLibrary() }
        binding.libraryPanel.btnPermission.setOnClickListener {
            when {
                PermissionUtils.hasAudioPermission(this) -> loadSongs()
                permissionRequested &&
                    !shouldShowRequestPermissionRationale(PermissionUtils.audioPermission()) -> {
                    PermissionUtils.openAppSettings(this)
                }
                else -> requestAudioPermission()
            }
        }
        binding.libraryPanel.btnSort.setOnClickListener { cycleSortMode() }
        binding.playerPanel.btnSpeed.setOnClickListener {
            withController { ctrl ->
                val speed = ctrl.cyclePlaybackSpeed()
                showPlaybackNotice(
                    getString(R.string.audiobook_speed_notice, AudiobookSpeed.label(speed)),
                )
            }
        }
        binding.libraryPanel.searchLibrary.doAfterTextChanged { text ->
            searchQuery = text?.toString().orEmpty()
            binding.libraryPanel.btnClearSearch.visibility =
                if (searchQuery.isEmpty()) View.GONE else View.VISIBLE
            applyFilter()
        }
        binding.libraryPanel.btnClearSearch.setOnClickListener {
            binding.libraryPanel.searchLibrary.setText("")
        }
        // 搜索框聚焦时描边转 Bilibili 蓝，失焦回到中性边框；聚焦即弹自绘键盘。
        binding.libraryPanel.searchLibrary.setOnFocusChangeListener { _, focused ->
            binding.libraryPanel.searchField.setBackgroundResource(
                if (focused) R.drawable.bg_search_field_focus else R.drawable.bg_search_field,
            )
            if (focused && ::keyboardController.isInitialized &&
                !keyboardController.isVisible()
            ) {
                keyboardController.show()
            }
        }
    }

    /**
     * v0.9.1：音乐 / 有声书页签。
     *
     * 只切换过滤视图，不重建队列，因此切页签不会打断正在播放的曲目与进度。
     */
    private fun setupLibraryTabs() {
        binding.libraryPanel.tabMusic.setOnClickListener { selectLibraryTab(LibraryTab.MUSIC) }
        binding.libraryPanel.tabAudiobook.setOnClickListener {
            selectLibraryTab(LibraryTab.AUDIOBOOK)
        }
        binding.libraryPanel.tabRadio.setOnClickListener { selectLibraryTab(LibraryTab.RADIO) }
        binding.libraryPanel.btnAddRadio.setOnClickListener { requestAddRadio() }
        renderLibraryTabs()
    }

    /**
     * v0.9.5：有声书章节层的返回入口。
     *
     * 返回键只在「媒体库页签 + 章节层」时被接管，先退回书目层；
     * 其余场景保持系统默认（退出 App），不改变原有返回行为。
     */
    private fun setupChapterLayer() {
        binding.libraryPanel.btnBackToBooks.setOnClickListener { closeChapterLayer() }
        chapterBackCallback = object : OnBackPressedCallback(false) {
            override fun handleOnBackPressed() {
                closeChapterLayer()
            }
        }
        onBackPressedDispatcher.addCallback(this, chapterBackCallback)
    }

    /**
     * v0.9.6 · 自绘键盘接线。
     *
     * 返回键优先级：键盘可见 → 收键盘；章节层 → 回书目；否则系统默认。
     * 本回调在 [setupChapterLayer] 之后添加，OnBackPressedDispatcher 按后进先出分发，
     * 因此键盘打开时不会误触发章节返回。
     */
    private fun setupKeyboard() {
        keyboardController = KeyboardController(
            activity = this,
            host = binding.keyboardHost,
            keyboardView = binding.carKeyboard,
            input = binding.libraryPanel.searchLibrary,
            dictionaryProvider = { pinyinDict },
            isInputAllowed = {
                // v0.9.7：副驾屏行驶中同样可以输入；主驾保持 0.9.6 的限制。
                DriveSafetyController.canUseSearch(isDriverDisplay = !isOnPassengerDisplay())
            },
        ) { visible ->
            if (::keyboardBackCallback.isInitialized) {
                keyboardBackCallback.isEnabled = visible
            }
        }
        // 已聚焦后再次点搜索框也要能重新弹出（收起会清焦点，这里兜底）。
        binding.libraryPanel.searchLibrary.setOnClickListener { keyboardController.show() }
        keyboardBackCallback = object : OnBackPressedCallback(false) {
            override fun handleOnBackPressed() {
                keyboardController.hide()
            }
        }
        onBackPressedDispatcher.addCallback(this, keyboardBackCallback)
    }

    /**
     * v0.9.6 · 词典预热：43k 词 + 44k 字约百毫秒级解析，放 Default 线程，
     * 不阻塞首帧。就绪后刷新候选条并重跑一次当前过滤。
     */
    private fun prewarmPinyin() {
        if (pinyinDict != null) return
        lifecycleScope.launch {
            val dictionary = withContext(Dispatchers.Default) {
                PinyinDictionaryProvider.get(this@MainActivity)
            }
            pinyinDict = dictionary
            if (::keyboardController.isInitialized) keyboardController.onDictionaryReady()
            if (searchQuery.isNotBlank()) applyFilter()
        }
    }

    private fun selectLibraryTab(tab: LibraryTab) {
        if (libraryTab != tab) {
            libraryTab = tab
            // v0.9.5：换页签回到书目层，避免章节层状态串到音乐页签。
            openBookKey = null
            // 章节层必须随页签一起收起，否则搜索行会停留在隐藏状态。
            if (tab != LibraryTab.AUDIOBOOK) updateChapterBar(null)
            // 搜索词保留，只在当前页签内重新过滤。
            applyFilter()
        }
        renderLibraryTabs()
    }

    private fun renderLibraryTabs() {
        val panel = binding.libraryPanel
        val music = libraryTab == LibraryTab.MUSIC
        val audiobook = libraryTab == LibraryTab.AUDIOBOOK
        val radio = libraryTab == LibraryTab.RADIO
        styleLibraryTab(panel.tabMusic, panel.textTabMusic, music)
        styleLibraryTab(panel.tabAudiobook, panel.textTabAudiobook, audiobook)
        styleLibraryTab(panel.tabRadio, panel.textTabRadio, radio)
        panel.searchLibrary.hint = getString(
            when {
                radio -> R.string.radio_search_hint
                audiobook -> R.string.search_hint_audiobook
                else -> R.string.search_hint
            },
        )
        // v0.9.8：电台页签的排序 / 重扫对直播清单无意义，换成「添加电台」；
        // 两者同一行互换，标题行高度不变，内容区不会被挤小。
        val libraryToolsVisible = if (radio) View.GONE else View.VISIBLE
        panel.textSortLabel.visibility = libraryToolsVisible
        panel.btnSort.visibility = libraryToolsVisible
        panel.textRescanLabel.visibility = libraryToolsVisible
        panel.btnRescan.visibility = libraryToolsVisible
        panel.btnAddRadio.visibility = if (radio) View.VISIBLE else View.GONE
        if (radio) {
            // 按钮只在电台页签存在，行车限制由这里直接落地（renderDriveSafety 同样会更新）。
            val driving = DriveSafetyController.state.value.mode == DriveMode.DRIVING &&
                !isOnPassengerDisplay()
            panel.btnAddRadio.isEnabled = !driving
            panel.btnAddRadio.alpha = if (driving) 0.5f else 1f
        }
    }

    private fun styleLibraryTab(chip: View, label: TextView, selected: Boolean) {
        chip.setBackgroundResource(
            if (selected) R.drawable.bg_chip_selected else R.drawable.bg_chip,
        )
        chip.isSelected = selected
        label.setTextColor(
            ContextCompat.getColor(
                this,
                if (selected) R.color.text_primary else R.color.text_secondary,
            ),
        )
        chip.contentDescription = label.text
    }

    private fun setupSeekBar() {
        binding.playerPanel.seekProgress.setOnSeekBarChangeListener(
            object : SeekBar.OnSeekBarChangeListener {
                override fun onProgressChanged(
                    seekBar: SeekBar?,
                    progress: Int,
                    fromUser: Boolean,
                ) {
                    if (!fromUser) return
                    binding.playerPanel.textElapsed.text =
                        TimeUtils.formatDuration(currentDurationMs() * progress / 100)
                }

                override fun onStartTrackingTouch(seekBar: SeekBar?) {
                    isUserSeeking = true
                }

                override fun onStopTrackingTouch(seekBar: SeekBar?) {
                    isUserSeeking = false
                    val progress = seekBar?.progress ?: 0
                    val target = currentDurationMs() * progress / 100
                    clearUsbRemovalPauseGuard()
                    withController { it.seekTo(target) }
                    // 立刻把 UI 对齐到拖动结果，避免下一次状态回放前显示旧位置
                    binding.playerPanel.seekProgress.progress = progress
                    binding.playerPanel.textElapsed.text = TimeUtils.formatDuration(target)
                }
            },
        )
    }

    // ---------------------------------------------------------------------
    // Permissions & library
    // ---------------------------------------------------------------------

    private fun requestAudioPermission() {
        permissionRequested = true
        permissionLauncher.launch(PermissionUtils.audioPermission())
    }

    private fun onPermissionResult(granted: Boolean) {
        if (granted) {
            // 无权限期间挂起过 USB 刷新：授权后按保留的 pending 补做（保留播放态）
            if (usbRefreshPending) {
                scheduleUsbRefresh(0L, fromRemoval = usbPendingRemovalRefresh)
            } else {
                loadSongs()
            }
            maybeRequestLocationPermission()
        } else {
            pendingPlayId = null
            showPermissionState()
            val permanentlyDenied =
                !shouldShowRequestPermissionRationale(PermissionUtils.audioPermission())
            Toast.makeText(
                this,
                if (permanentlyDenied) {
                    R.string.library_status_permission_denied_message
                } else {
                    R.string.status_message_permission
                },
                Toast.LENGTH_SHORT,
            ).show()
        }
    }

    private fun onSongClick(song: MusicData) {
        if (!PermissionUtils.hasAudioPermission(this)) {
            pendingPlayId = song.id
            requestAudioPermission()
            return
        }
        clearUsbRemovalPauseGuard()
        // v0.9.5：有声书按「书」入队（整本章节）；音乐保持原有同类型子集行为。
        if (song.isAudiobook) {
            val book = audiobookBooks.firstOrNull { b ->
                b.chapters.any { it.trackId == song.id }
            }
            if (book != null) {
                val chapterIndex = book.chapters.indexOfFirst { it.trackId == song.id }
                if (chapterIndex >= 0) {
                    playChapter(book, chapterIndex)
                    return
                }
            }
        }
        // v0.9.1：只在同类型（音乐 / 有声书）子集内播放，避免跨类型自动续播。
        val subset = songs.filter { it.isAudiobook == song.isAudiobook }
        val index = subset.indexOfFirst { it.id == song.id }
        if (index < 0) return
        startPlaybackService()
        withController { ctrl ->
            ctrl.setQueue(subset, index)
            ctrl.playAt(index)
        }
        selectTab(Tab.PLAYER)
    }

    // ---------------------------------------------------------------------
    // v1.0.0 · USB U 盘插拔监听 / 自动快速刷新 / 拔出清理
    // ---------------------------------------------------------------------

    private fun startUsbMonitor() {
        if (usbMonitor != null) return
        val monitor = UsbDeviceMonitor(this) { event -> onUsbStorageEvent(event) }
        usbMonitor = monitor
        monitor.start()
    }

    private fun stopUsbMonitor() {
        usbMonitor?.stop()
        usbMonitor = null
        if (usbScheduledRefreshes > 0) {
            // onPause 取消了尚未执行的延迟刷新：保留 pending，onResume 后有权限再补做
            usbRefreshPending = true
        }
        usbScheduledRefreshes = 0
        usbRefreshHandler.removeCallbacksAndMessages(usbRefreshToken)
    }

    /** 用户通过 UI 显式播放 / 切歌 / seek / 点播时解除 USB 拔出暂停抑制。 */
    private fun clearUsbRemovalPauseGuard() {
        usbRemovalPauseGuard = false
    }

    private fun onUsbStorageEvent(event: UsbStorageEvent) {
        if (Looper.myLooper() != Looper.getMainLooper()) {
            usbRefreshHandler.postAtTime(
                Runnable {
                    if (isFinishing || isDestroyed) return@Runnable
                    handleUsbStorageEvent(event)
                },
                usbRefreshToken,
                android.os.SystemClock.uptimeMillis(),
            )
            return
        }
        if (isFinishing || isDestroyed) return
        handleUsbStorageEvent(event)
    }

    private fun handleUsbStorageEvent(event: UsbStorageEvent) {
        when (event) {
            is UsbStorageEvent.Mounted -> handleUsbMounted(event)
            is UsbStorageEvent.Removed -> handleUsbRemoved(event)
            is UsbStorageEvent.ScanFinished -> {
                val id = UsbStorageLogic.normalizeVolumeId(event.volumeId) ?: return
                // v1.0.0：安装卷（检测中 / 已确认 ignored）或非可移除卷的系统扫描完成事件一律忽略
                if (id in usbInstallerCheckPending) return
                if (!UsbStorageLogic.shouldRefreshOnScanFinished(id, usbInstallerIgnoredVolumes)) return
                if (!PermissionUtils.hasAudioPermission(this)) {
                    usbRefreshPending = true
                    return
                }
                scheduleUsbRefresh(USB_REFRESH_SCAN_FINISHED_MS)
            }
        }
    }

    private fun handleUsbMounted(event: UsbStorageEvent.Mounted) {
        // 主卷或无法解析的挂载事件直接忽略，不提示、不刷新
        val id = UsbStorageLogic.normalizeVolumeId(event.volumeId)
            ?: UsbStorageLogic.removableVolumeId(null, event.path)
            ?: return
        usbActiveVolumes.add(id)
        // 重新挂载：移除本次卷；若是“未知卷整体屏蔽”，改为显式屏蔽其余已知 U 盘卷
        val merged = UsbStorageLogic.blockedAfterMount(
            blocked = usbBlockedVolumes,
            mountedId = id,
            knownRemovableIds = UsbStorageLogic.removableVolumeIds(songs),
        )
        usbBlockedVolumes.clear()
        usbBlockedVolumes.addAll(merged)

        // v1.0.0：安装盘 / 系统安装分区检测放到 IO 线程（只查卷根少量固定标记 File.exists，
        // 不递归遍历）；命中则加入 ignored 并跳过本次卷的刷新计划与「已检测到 USB」提示。
        usbInstallerCheckPending.add(id)
        lifecycleScope.launch {
            val isInstaller = withContext(Dispatchers.IO) {
                InstallerVolumeDetector.isInstallerVolume(id, event.path)
            }
            usbInstallerCheckPending.remove(id)
            if (!isActive) return@launch
            // 检测期间已拔出：丢弃过期结果（拔出处理已清理该卷状态）
            if (id !in usbActiveVolumes) {
                usbInstallerIgnoredVolumes.remove(id)
                return@launch
            }
            if (!UsbStorageLogic.shouldScheduleRefreshOnMount(id, isInstaller)) {
                usbInstallerIgnoredVolumes.add(id)
                pruneIgnoredInstallerSongs()
                Toast.makeText(
                    this@MainActivity,
                    R.string.usb_installer_skipped,
                    Toast.LENGTH_SHORT,
                ).show()
                return@launch
            }
            usbInstallerIgnoredVolumes.remove(id)
            // 无权限时只更新屏蔽集合并留下 pending，授权后由 onPermissionResult 补刷新
            if (!PermissionUtils.hasAudioPermission(this@MainActivity)) {
                usbRefreshPending = true
                return@launch
            }
            Toast.makeText(
                this@MainActivity,
                R.string.usb_mounted_refreshing,
                Toast.LENGTH_SHORT,
            ).show()
            // 快速自动刷新：挂载即扫 + 900ms 兜底 + 3.5s 等系统媒体扫描入库；
            // 不显示全屏扫描卡、不打断当前播放、绝不自播新曲
            scheduleUsbRefresh(0L)
            scheduleUsbRefresh(USB_REFRESH_MOUNT_SECOND_MS)
            scheduleUsbRefresh(USB_REFRESH_MOUNT_THIRD_MS)
        }
    }

    /** 安装卷被识别后，若曲库中已有该卷条目（例如旧版残留 / 陈旧 MediaStore 行）立即剔除。 */
    private fun pruneIgnoredInstallerSongs() {
        val filtered = UsbStorageLogic.filterBlocked(
            songs,
            usbBlockedVolumes,
            usbInstallerIgnoredVolumes,
        )
        if (filtered === songs) return
        songs = filtered
        applyFilter()
        renderCounts()
    }

    private fun handleUsbRemoved(event: UsbStorageEvent.Removed) {
        val id = UsbStorageLogic.normalizeVolumeId(event.volumeId)
            ?: UsbStorageLogic.removableVolumeId(null, event.path)
        val wasIgnoredInstaller = id != null && usbInstallerIgnoredVolumes.remove(id)
        if (id != null) {
            usbActiveVolumes.remove(id)
            usbInstallerCheckPending.remove(id)
            usbBlockedVolumes.add(id)
            applyUsbRemoval()
        } else {
            // 路径不可解析的多分区拔盘：把已忽略的安装卷转入屏蔽集合并清理状态，避免陈旧行回流
            if (usbInstallerIgnoredVolumes.isNotEmpty()) {
                usbBlockedVolumes.addAll(usbInstallerIgnoredVolumes)
                usbInstallerIgnoredVolumes.clear()
            }
            usbActiveVolumes.clear()
            usbInstallerCheckPending.clear()
        }
        // 安装卷从未进入曲库：拔出时仅清理状态，不触发刷新计划 / 提示
        if (wasIgnoredInstaller) return
        // 拔出事件标记待刷新（来源为拔出）：即使 path 不可解析、未命中具体卷，
        // 也不加入 ALL_REMOVABLE 误屏蔽其它 U 盘，而由刷新结果检测当前曲目是否消失。
        usbPendingRemovalRefresh = true
        usbRefreshPending = true
        if (!PermissionUtils.hasAudioPermission(this)) return
        // 等待 MediaStore 异步清理陈旧条目，再静默刷新两次（同样不自播）
        scheduleUsbRefresh(USB_REFRESH_REMOVE_FIRST_MS, fromRemoval = true)
        scheduleUsbRefresh(USB_REFRESH_REMOVE_SECOND_MS, fromRemoval = true)
    }

    /**
     * 拔出 U 盘后立刻处理当前列表：
     * - 当前曲就在被拔出卷上 → 真暂停 + 以暂停快照重建队列（不会自动播下一首），提示已暂停；
     * - 当前曲在内部存储 / 电台 / 暂停 / 无曲 → 仅移除该卷条目，既有恢复逻辑继续生效。
     */
    private fun applyUsbRemoval() {
        val snapshot = capturePlaybackSnapshot()
        val current = lastState.currentSong
        val currentRemoved = current != null &&
            UsbStorageLogic.isBlocked(current, usbBlockedVolumes)
        val filtered = UsbStorageLogic.filterBlocked(
            songs,
            usbBlockedVolumes,
            usbInstallerIgnoredVolumes,
        )
        if (filtered === songs) return
        if (currentRemoved) {
            // 进入拔出暂停抑制：迟到的 pause 回调 / 后续延迟刷新都不会再自播下一首
            usbRemovalPauseGuard = true
            withController { it.pause() }
            val pausedSnapshot = PlaybackSnapshot(
                songId = null,
                index = snapshot.index,
                positionMs = 0L,
                isPlaying = false,
            )
            pendingPlayId = null
            applyLibrary(filtered, pausedSnapshot)
            Toast.makeText(this, R.string.usb_removed_playing_paused, Toast.LENGTH_SHORT).show()
            showPlaybackNotice(getString(R.string.usb_removed_playing_paused))
        } else {
            applyLibrary(filtered, snapshot)
            Toast.makeText(this, R.string.usb_removed_notice, Toast.LENGTH_SHORT).show()
        }
    }

    /** 主线程延迟静默刷新（preservePlayback=true, showScanning=false），同一 token 便于 onPause 统一取消。 */
    private fun scheduleUsbRefresh(delayMs: Long, fromRemoval: Boolean = false) {
        if (fromRemoval) usbPendingRemovalRefresh = true
        usbRefreshPending = true
        usbScheduledRefreshes++
        val runnable = Runnable {
            usbScheduledRefreshes = (usbScheduledRefreshes - 1).coerceAtLeast(0)
            if (isFinishing || isDestroyed) return@Runnable
            if (!PermissionUtils.hasAudioPermission(this)) {
                usbRefreshPending = true
                return@Runnable
            }
            loadSongs(
                preservePlayback = true,
                showScanning = false,
                suppressVanishedAutoPlay = usbPendingRemovalRefresh,
            )
        }
        val scheduled = runCatching {
            usbRefreshHandler.postAtTime(
                runnable,
                usbRefreshToken,
                android.os.SystemClock.uptimeMillis() + delayMs,
            )
        }.getOrDefault(false)
        if (!scheduled) {
            usbScheduledRefreshes = (usbScheduledRefreshes - 1).coerceAtLeast(0)
        }
    }

    /** USB 刷新（loadSongs）成功完成：所有已调度的延迟刷新都结束后清 pending。 */
    private fun onUsbRefreshFinished() {
        if (usbScheduledRefreshes <= 0) {
            usbRefreshPending = false
            usbPendingRemovalRefresh = false
        }
    }

    private fun rescanLibrary() {
        if (PermissionUtils.hasAudioPermission(this)) {
            loadSongs(preservePlayback = true, showScanning = true)
        } else {
            showPermissionState()
            requestAudioPermission()
        }
    }

    /**
     * 重新扫描媒体库。
     *
     * [preservePlayback] 为 true 时（排序、重扫、ContentObserver 刷新）先记录当前歌曲、
     * 进度和播放态，刷新后按歌曲 id 找回下标并恢复，避免打断正在播放的音频。
     */
    private fun loadSongs(
        preservePlayback: Boolean = false,
        showScanning: Boolean = true,
        suppressVanishedAutoPlay: Boolean = false,
    ) {
        if (!PermissionUtils.hasAudioPermission(this)) {
            showPermissionState()
            return
        }
        val snapshot = if (preservePlayback) capturePlaybackSnapshot() else null
        if (showScanning) showScanningState()
        loadJob?.cancel()
        loadJob = lifecycleScope.launch {
            reloadMutex.withLock {
                repository.loadSongs(sortMode)
                    .onSuccess { loaded ->
                        // v1.0.0：先剔除已拔出 U 盘条目（含 MediaStore 陈旧行）与系统安装卷条目，
                        // 再进入既有恢复逻辑
                        val filtered = UsbStorageLogic.filterBlocked(
                            loaded,
                            usbBlockedVolumes,
                            usbInstallerIgnoredVolumes,
                        )
                        var effectiveSnapshot = snapshot
                        if (snapshot != null &&
                            UsbStorageLogic.shouldPauseOnVanishedCurrent(
                                snapshotSongId = snapshot.songId,
                                snapshotIsPlaying = snapshot.isPlaying,
                                remainingIds = filtered.map { it.id },
                                suppressAutoPlay = suppressVanishedAutoPlay,
                            )
                        ) {
                            // 当前曲目随未知卷拔出而消失：真暂停并进入暂停抑制，绝不自动播下一首
                            usbRemovalPauseGuard = true
                            withController { it.pause() }
                            pendingPlayId = null
                            effectiveSnapshot = PlaybackSnapshot(
                                songId = null,
                                index = snapshot.index,
                                positionMs = 0L,
                                isPlaying = false,
                            )
                            Toast.makeText(
                                this@MainActivity,
                                R.string.usb_removed_playing_paused,
                                Toast.LENGTH_SHORT,
                            ).show()
                            showPlaybackNotice(getString(R.string.usb_removed_playing_paused))
                        }
                        applyLibrary(filtered, effectiveSnapshot)
                        onUsbRefreshFinished()
                    }
                    .onFailure { throwable ->
                        // v1.0.0：失败（非取消，取消由 CancellationException 直接传播）时不卡在
                        // “正在扫描”状态：保留旧曲库并撤掉扫描卡；无旧曲库时进入错误态。
                        val reason = throwable.message.orEmpty()
                            .ifBlank { getString(R.string.error_unknown) }
                        if (snapshot != null) {
                            if (songs.isNotEmpty()) {
                                searchEmptyShown = false
                                applyFilter()
                                renderCounts()
                                hideStatusCard()
                            } else {
                                showErrorState(reason)
                                renderCounts()
                            }
                        } else {
                            songs = emptyList()
                            visibleSongs = emptyList()
                            libraryAdapter.submitList(emptyList())
                            syncQueueList(emptyList())
                            withController { it.setQueue(emptyList()) }
                            showErrorState(reason)
                            renderCounts()
                        }
                        // 失败也要结束 USB 刷新计数，避免 usbRefreshPending 长期为 true 反复补刷
                        onUsbRefreshFinished()
                    }
            }
        }
    }

    private fun capturePlaybackSnapshot(): PlaybackSnapshot {
        // USB 拔出暂停抑制期间强制返回“已暂停、无恢复曲目”的快照，
        // 避免迟到的 pause 回调把 isPlaying=true 带入后续延迟刷新而自动 playAt。
        val safe = UsbStorageLogic.snapshotForRefresh(
            UsbPlaybackSnapshot(
                songId = lastState.currentSong?.id,
                index = lastState.currentIndex,
                positionMs = lastState.positionMs,
                isPlaying = lastState.isPlaying,
            ),
            pauseGuardActive = usbRemovalPauseGuard,
        )
        return PlaybackSnapshot(
            songId = safe.songId,
            index = safe.index,
            positionMs = safe.positionMs,
            isPlaying = safe.isPlaying,
        )
    }

    private fun applyLibrary(loaded: List<MusicData>, snapshot: PlaybackSnapshot?) {
        // v0.9.8：直播播放中（排序 / ContentObserver 重扫触发）不得覆盖播放队列，
        // 只刷新媒体库列表本身，右侧队列继续显示电台。
        if (lastState.isLive) {
            songs = loaded
            refreshAudiobookBooks()
            if (libraryTab != LibraryTab.RADIO) applyFilter()
            syncQueueList(lastState.queue)
            renderCounts()
            hideStatusCard()
            return
        }
        songs = loaded
        refreshAudiobookBooks()
        applyFilter()

        if (loaded.isEmpty()) {
            searchEmptyShown = false
            syncQueueList(emptyList())
            withController { it.setQueue(emptyList()) }
            showEmptyState()
            pendingPlayId = null
            renderCounts()
            return
        }

        // v0.9.1：队列只包含同一类型（音乐 / 有声书），避免顺序播放跨类型续播。
        // P4 待恢复曲目可能属于另一个页签，必须先按它选队列，否则恢复会回落到第 0 首。
        val restoreSongId = UsbStorageLogic.resolveRestoreSongId(
            snapshotSongId = snapshot?.songId,
            stateStoreSongId = stateStore.load()?.songId,
            controllerSongId = controller?.pendingRestoreSongId(),
            pauseGuardActive = usbRemovalPauseGuard,
        )
        val target = restoreSongId?.let { id -> loaded.firstOrNull { it.id == id } }
        target?.let { song ->
            libraryTab = if (song.isAudiobook) LibraryTab.AUDIOBOOK else LibraryTab.MUSIC
            renderLibraryTabs()
            applyFilter()
        }
        val audiobookQueue = target?.isAudiobook ?: (libraryTab == LibraryTab.AUDIOBOOK)
        val subset = loaded.filter { it.isAudiobook == audiobookQueue }.ifEmpty { loaded }
        syncQueueList(subset)

        val matchedInSubset = target?.let { song ->
            subset.indexOfFirst { it.id == song.id }
        } ?: -1
        val matched = matchedInSubset >= 0
        // 当前歌曲被删除时，沿用原下标位置（即“下一首”），越界则钳制到末尾。
        val index = when {
            matched -> matchedInSubset
            snapshot != null -> snapshot.index.coerceIn(subset.indices)
            else -> 0
        }

        withController { it.setQueue(subset, index) }

        if (snapshot != null) {
            if (snapshot.songId != null && !matched) {
                Toast.makeText(this, R.string.library_current_removed, Toast.LENGTH_SHORT).show()
            }
            if (UsbStorageLogic.shouldAutoPlay(snapshot.isPlaying, usbRemovalPauseGuard)) {
                // setQueue 会 releasePlayer，需要重新加载并恢复进度。
                startPlaybackService()
                withController { ctrl ->
                    ctrl.playAt(index)
                    if (matched && snapshot.positionMs > 0L) ctrl.seekTo(snapshot.positionMs)
                }
            } else if (matched && snapshot.positionMs > 0L) {
                // 暂停态：只记录待恢复进度，用户点播放时从原位置继续。
                withController { it.seekTo(snapshot.positionMs) }
            }
        }

        pendingPlayId?.let { id ->
            pendingPlayId = null
            val pending = loaded.firstOrNull { it.id == id }
            val pendingSubset = pending
                ?.let { song -> loaded.filter { it.isAudiobook == song.isAudiobook } }
                .orEmpty()
            val pendingIndex = pending?.let { song ->
                pendingSubset.indexOfFirst { it.id == song.id }
            } ?: -1
            if (pendingIndex >= 0) {
                clearUsbRemovalPauseGuard()
                startPlaybackService()
                withController { ctrl ->
                    ctrl.setQueue(pendingSubset, pendingIndex)
                    ctrl.playAt(pendingIndex)
                }
                selectTab(Tab.PLAYER)
            }
        }

        if (!searchEmptyShown) hideStatusCard()
        renderCounts()
    }

    private fun applyFilter() {
        // v0.9.5：有声书页签走二级列表（书目 / 章节），音乐页签行为保持 0.9.4 不变。
        if (libraryTab == LibraryTab.AUDIOBOOK) {
            applyAudiobookFilter()
            renderCounts()
            return
        }
        // v0.9.8：电台页签与媒体库完全独立，不参与本地曲目过滤。
        if (libraryTab == LibraryTab.RADIO) {
            updateChapterBar(null)
            applyRadioFilter()
            renderCounts()
            return
        }
        updateChapterBar(null)
        audiobookAdapter.submitBooks(emptyList())
        radioAdapter.submitList(emptyList())
        visibleStations = emptyList()

        val query = searchQuery.trim()
        // v0.9.1：先按页签取子集，搜索与排序都在子集内生效。
        val tabSongs = songs.filter { it.isAudiobook == (libraryTab == LibraryTab.AUDIOBOOK) }
        visibleSongs = if (query.isEmpty()) {
            tabSongs
        } else {
            // v0.9.6：纯 ASCII 查询走拼音全拼 / 首字母匹配；中文仍按原文包含。
            tabSongs.filter { song -> matchesSongQuery(song, query) }
        }
        libraryAdapter.submitList(visibleSongs)
        binding.libraryPanel.viewLibraryFade.visibility =
            if (visibleSongs.isEmpty()) View.GONE else View.VISIBLE
        if (query.isNotEmpty()) {
            binding.libraryPanel.libraryList.scrollToPosition(0)
        }
        renderCounts()

        when {
            query.isNotEmpty() && tabSongs.isNotEmpty() && visibleSongs.isEmpty() ->
                showSearchEmptyState(query)
            query.isEmpty() && tabSongs.isEmpty() && songs.isNotEmpty() ->
                showTabEmptyState()
            searchEmptyShown -> hideStatusCard()
        }
    }

    // ---------------------------------------------------------------------
    // v0.9.8 · 网络电台
    // ---------------------------------------------------------------------

    /**
     * 读取内置清单 + 自定义台。
     *
     * `assets` 读取与 JSON 解析都放 IO 线程，避免冷启动占用首帧。
     * 解析失败返回空列表（[RadioStationCatalog.load] 自带兜底），只保留自定义台，
     * UI 走「暂无电台」空态，不崩溃。
     */
    private fun loadRadioStations() {
        if (radioLoadJob?.isActive == true) return
        radioLoadJob = lifecycleScope.launch {
            val builtIn = withContext(Dispatchers.IO) {
                RadioStationCatalog.load(applicationContext)
            }
            val custom = withContext(Dispatchers.IO) { customStations.load() }
                .map { it.toRadioStation() }
            // 自定义台在前，用户刚添加的地址一眼可见。
            radioStations = custom + builtIn
            radioLoaded = true
            if (libraryTab == LibraryTab.RADIO) applyFilter()
        }
    }

    /** 电台页签的过滤 / 空态 / 计数；搜索走 [RadioQuery]（中文子串 / 分类 / 拼音）。 */
    private fun applyRadioFilter() {
        val panel = binding.libraryPanel
        libraryAdapter.submitList(emptyList())
        audiobookAdapter.submitBooks(emptyList())

        val query = searchQuery.trim()
        val dictionary = pinyinDict
        visibleStations = if (query.isEmpty()) {
            radioStations
        } else {
            radioStations.filter { station -> RadioQuery.matches(station, query, dictionary) }
        }
        radioAdapter.submitList(visibleStations)
        radioAdapter.setSelectedId(lastState.currentSong?.takeIf { it.isLive }?.id)
        panel.viewLibraryFade.visibility =
            if (visibleStations.isEmpty()) View.GONE else View.VISIBLE
        if (query.isNotEmpty()) panel.libraryList.scrollToPosition(0)

        when {
            radioStations.isEmpty() && !radioLoaded -> hideStatusCard()
            radioStations.isEmpty() -> showRadioEmptyState()
            visibleStations.isEmpty() -> showRadioSearchEmptyState(query)
            else -> hideStatusCard()
        }
    }

    private fun renderRadioCounts() {
        val panel = binding.libraryPanel
        val total = radioStations.size
        val shown = visibleStations.size
        if (searchQuery.isNotBlank()) {
            panel.textLibraryCount.text =
                getString(R.string.radio_count_search_format, shown, total)
            panel.textLibrarySubtitle.text =
                getString(R.string.radio_subtitle_search, shown, total)
        } else {
            panel.textLibraryCount.text = getString(R.string.radio_count_format, total)
            panel.textLibrarySubtitle.text = getString(R.string.radio_subtitle_count, total)
        }
    }

    /** 点台：整份清单入队（上一台 / 下一台可用），下标按完整清单解析。 */
    private fun onRadioClick(station: RadioStation) {
        val queue = radioStations
        val index = queue.indexOfFirst { it.id == station.id }
        if (index < 0) return
        clearUsbRemovalPauseGuard()
        startPlaybackService()
        withController { ctrl ->
            ctrl.setQueue(queue.map { it.toMusicData() }, index)
            ctrl.playAt(index)
        }
        selectTab(Tab.PLAYER)
    }

    /** 行车门控：驾驶员行驶中不允许新增地址；副驾屏放行。 */
    private fun requestAddRadio() {
        if (!DriveSafetyController.canUseSearch(isDriverDisplay = !isOnPassengerDisplay())) {
            Toast.makeText(this, R.string.radio_add_blocked, Toast.LENGTH_SHORT).show()
            return
        }
        if (::keyboardController.isInitialized) keyboardController.hide()
        showAddRadioDialog()
    }

    /**
     * 添加自定义电台。
     *
     * 弹窗内嵌自绘 [com.example.automediaplayer.ui.keyboard.CarKeyboardView]，
     * 与搜索框复用同一个 [KeyboardController]（第二个实例），
     * 输入框 `setShowSoftInputOnFocus(false)`，全程不弹系统输入法。
     */
    private fun showAddRadioDialog() {
        val dialog = Dialog(this)
        dialog.requestWindowFeature(android.view.Window.FEATURE_NO_TITLE)
        val content = DialogRadioUrlBinding.inflate(layoutInflater)
        dialog.setContentView(content.root)
        dialog.window?.setBackgroundDrawableResource(android.R.color.transparent)
        val width = (560 * resources.displayMetrics.density).toInt()
        dialog.window?.setLayout(
            width,
            WindowManager.LayoutParams.WRAP_CONTENT,
        )

        // 第二个键盘实例：英文 / 数字 / 符号行足够拼出 URL，不挂拼音词典。
        val dialogKeyboard = KeyboardController(
            activity = this,
            host = content.radioKeyboardHost,
            keyboardView = content.radioKeyboard,
            input = content.radioUrlInput,
            dictionaryProvider = { null },
        )
        content.radioUrlInput.setOnClickListener {
            content.textRadioUrlError.visibility = View.GONE
            dialogKeyboard.show()
        }
        content.radioUrlInput.setOnFocusChangeListener { _, focused ->
            if (focused) dialogKeyboard.show()
        }

        content.btnRadioCancel.setOnClickListener { dialog.dismiss() }
        content.btnRadioConfirm.setOnClickListener {
            val typed = content.radioUrlInput.text?.toString().orEmpty()
            val normalized = RadioUrlValidator.validate(typed)
            if (normalized == null) {
                content.textRadioUrlError.text = getString(R.string.radio_url_invalid)
                content.textRadioUrlError.visibility = View.VISIBLE
                return@setOnClickListener
            }
            val name = suggestStationName(normalized)
            val builtIn = radioStations.filterNot {
                it.id.startsWith(RadioStation.CUSTOM_ID_PREFIX)
            }
            val updated = customStations.add(name, normalized)
            radioStations = updated.map { it.toRadioStation() } + builtIn
            // 清空搜索，保证新台在列表顶部可见（doAfterTextChanged 会触发过滤）。
            binding.libraryPanel.searchLibrary.setText("")
            if (libraryTab != LibraryTab.RADIO) {
                libraryTab = LibraryTab.RADIO
                renderLibraryTabs()
            }
            applyFilter()
            binding.libraryPanel.libraryList.scrollToPosition(0)
            Toast.makeText(
                this,
                getString(R.string.radio_add_success, name),
                Toast.LENGTH_SHORT,
            ).show()
            dialog.dismiss()
        }

        dialog.setOnShowListener {
            content.radioKeyboardHost.visibility = View.VISIBLE
            dialogKeyboard.show()
        }
        dialog.show()
    }

    /** 从地址推导一个可读台名（host[:port]），避免列表里出现一整条 URL。 */
    private fun suggestStationName(url: String): String {
        val host = url.substringAfter("://", url).substringBefore('/')
        return host.ifBlank { url }
    }

    private fun showRadioEmptyState() {
        val panel = binding.libraryPanel
        searchEmptyShown = false
        panel.libraryStatusCard.visibility = View.VISIBLE
        panel.progressLibrary.visibility = View.GONE
        panel.libraryList.visibility = View.GONE
        panel.libraryStatusIcon.setImageResource(R.drawable.ic_folder)
        panel.libraryStatusIcon.imageTintList = infoTint()
        panel.textLibraryStatusTitle.text = getString(R.string.radio_empty_title)
        panel.textLibraryStatusMessage.text = getString(R.string.radio_empty_message)
        panel.btnPermission.visibility = View.GONE
        panel.btnRetry.visibility = View.GONE
        selectTab(Tab.LIBRARY)
    }

    private fun showRadioSearchEmptyState(query: String) {
        val panel = binding.libraryPanel
        searchEmptyShown = true
        panel.libraryStatusCard.visibility = View.VISIBLE
        panel.progressLibrary.visibility = View.GONE
        panel.libraryList.visibility = View.GONE
        panel.libraryStatusIcon.setImageResource(R.drawable.ic_search)
        panel.libraryStatusIcon.imageTintList = infoTint()
        panel.textLibraryStatusTitle.text = getString(R.string.radio_search_empty_title)
        panel.textLibraryStatusMessage.text =
            getString(R.string.radio_search_empty_message, query)
        panel.btnPermission.visibility = View.GONE
        panel.btnRetry.visibility = View.GONE
    }

    // ---------------------------------------------------------------------
    // v0.9.5 · 有声书二级列表
    // ---------------------------------------------------------------------

    /** 全量曲目变化后重建书目缓存；不改变正在播放的队列。 */
    private fun refreshAudiobookBooks() {
        audiobookBooks = AudiobookLibrary.buildBooks(songs)
    }

    private fun applyAudiobookFilter() {
        val panel = binding.libraryPanel
        // 音乐列表先清空，两者共用同一个 RecyclerView（ConcatAdapter）。
        libraryAdapter.submitList(emptyList())
        radioAdapter.submitList(emptyList())
        visibleStations = emptyList()

        val query = searchQuery.trim()
        val book = openBookKey?.let { key -> audiobookBooks.firstOrNull { it.key == key } }
        if (book == null) {
            openBookKey = null
            updateChapterBar(null)
            val rows = audiobookBooks
                .filter { query.isEmpty() || matchesBook(it, query) }
                .map { bookRow(it) }
            audiobookAdapter.submitBooks(rows)
            visibleSongs = emptyList()
            panel.viewLibraryFade.visibility = if (rows.isEmpty()) View.GONE else View.VISIBLE
            when {
                rows.isEmpty() && query.isNotEmpty() && audiobookBooks.isNotEmpty() ->
                    showSearchEmptyState(query)
                rows.isEmpty() && audiobookBooks.isEmpty() && songs.isNotEmpty() ->
                    showTabEmptyState()
                else -> hideStatusCard()
            }
            return
        }

        updateChapterBar(book)
        val rows = chapterRows(book)
        audiobookAdapter.submitChapters(rows)
        visibleSongs = emptyList()
        panel.viewLibraryFade.visibility = if (rows.isEmpty()) View.GONE else View.VISIBLE
        hideStatusCard()
    }

    /**
     * v0.9.6 · 音乐条目匹配：歌手 / 专辑保持原文包含；
     * 纯 ASCII 的曲名查询额外支持全拼与首字母（如 `sogno` / `yh`）。
     */
    private fun matchesSongQuery(song: MusicData, query: String): Boolean {
        if (query.isEmpty()) return true
        if (song.artist.contains(query, ignoreCase = true)) return true
        if (song.album.contains(query, ignoreCase = true)) return true
        val dictionary = pinyinDict
        if (dictionary == null) return song.title.contains(query, ignoreCase = true)
        return PinyinMatcher.matches(song.title, query, dictionary)
    }

    /** v0.9.6 · 有声书匹配：书名与章节名都支持原文 / 全拼 / 首字母。 */
    private fun matchesBook(book: AudiobookBook, query: String): Boolean {
        if (query.isEmpty()) return true
        val dictionary = pinyinDict
        if (dictionary == null) {
            return book.title.contains(query, ignoreCase = true) ||
                book.chapters.any { it.title.contains(query, ignoreCase = true) }
        }
        return PinyinMatcher.matches(book.title, query, dictionary) ||
            book.chapters.any { chapter -> PinyinMatcher.matches(chapter.title, query, dictionary) }
    }

    private fun bookRow(book: AudiobookBook): AudiobookLibraryAdapter.BookRow {
        val entry = bookProgressStore.load(book.key)
        val chapterIndex = entry
            ?.let { saved -> book.chapters.indexOfFirst { it.trackId == saved.chapterTrackId } }
            ?: -1
        val meta = if (entry != null && chapterIndex >= 0) {
            getString(
                R.string.audiobook_book_progress,
                chapterIndex + 1,
                TimeUtils.formatDuration(entry.positionMs),
            )
        } else {
            getString(R.string.audiobook_not_started)
        }
        return AudiobookLibraryAdapter.BookRow(
            key = book.key,
            title = book.title,
            meta = meta,
            chapterCountText = getString(R.string.audiobook_book_chapters, book.chapters.size),
        )
    }

    private fun chapterRows(book: AudiobookBook): List<AudiobookLibraryAdapter.ChapterRow> {
        val entry = bookProgressStore.load(book.key)
        val currentId = lastState.currentSong?.takeIf { it.isAudiobook }?.id
        return book.chapters.map { chapter ->
            val label = getString(R.string.audiobook_chapter_label, chapter.position + 1)
            val meta = when {
                chapter.trackId == currentId ->
                    getString(R.string.audiobook_chapter_current, label)
                entry?.chapterTrackId == chapter.trackId ->
                    getString(
                        R.string.audiobook_chapter_progress,
                        label,
                        TimeUtils.formatDuration(entry.positionMs),
                    )
                else -> label
            }
            AudiobookLibraryAdapter.ChapterRow(
                trackId = chapter.trackId,
                indexText = String.format(Locale.US, "%02d", chapter.position + 1),
                title = chapter.title,
                meta = meta,
                durationText = TimeUtils.formatDuration(chapter.durationMs),
                current = chapter.trackId == currentId,
            )
        }
    }

    private fun updateChapterBar(book: AudiobookBook?) {
        val panel = binding.libraryPanel
        val inChapters = book != null
        panel.chapterBar.visibility = if (inChapters) View.VISIBLE else View.GONE
        // 与搜索行同高互换，进出章节层不会改变列表可用高度。
        panel.searchField.visibility = if (inChapters) View.GONE else View.VISIBLE
        if (book != null) {
            panel.textChapterBookTitle.text = book.title
            panel.textChapterLayerCount.text =
                getString(R.string.audiobook_book_chapters, book.chapters.size)
        }
        if (::chapterBackCallback.isInitialized) {
            chapterBackCallback.isEnabled = inChapters && currentTab == Tab.LIBRARY
        }
    }

    private fun openBook(key: String) {
        if (audiobookBooks.none { it.key == key }) return
        // 章节层隐藏搜索行，键盘必须同步收起，避免浮层悬空接管输入。
        if (::keyboardController.isInitialized) keyboardController.hide()
        openBookKey = key
        // 章节层不做搜索：清空搜索词并隐藏搜索行（由 updateChapterBar 完成）。
        binding.libraryPanel.searchLibrary.setText("")
        applyFilter()
        binding.libraryPanel.libraryList.scrollToPosition(0)
    }

    /** 返回书目层；不在章节层时返回 false，交回系统默认返回行为。 */
    private fun closeChapterLayer(): Boolean {
        if (libraryTab != LibraryTab.AUDIOBOOK || openBookKey == null) return false
        openBookKey = null
        applyFilter()
        return true
    }

    private fun onChapterClick(trackId: Long) {
        val book = openBookKey
            ?.let { key -> audiobookBooks.firstOrNull { it.key == key } }
            ?: return
        val index = book.chapters.indexOfFirst { it.trackId == trackId }
        if (index < 0) return
        playChapter(book, index)
    }

    /** v0.9.5：点任意章节都把整本书一次性入队，跨章由 onTrackCompleted 自动续播。 */
    private fun playChapter(book: AudiobookBook, chapterIndex: Int) {
        val chapter = book.chapters.getOrNull(chapterIndex) ?: return
        if (!PermissionUtils.hasAudioPermission(this)) {
            pendingPlayId = chapter.trackId
            requestAudioPermission()
            return
        }
        val byId = songs.associateBy { it.id }
        val tracks = book.chapters.mapNotNull { byId[it.trackId] }
        if (tracks.isEmpty() || tracks.size != book.chapters.size) return
        clearUsbRemovalPauseGuard()
        startPlaybackService()
        withController { ctrl ->
            ctrl.setQueue(tracks, chapterIndex)
            ctrl.playAt(chapterIndex)
        }
        selectTab(Tab.PLAYER)
    }

    private fun cycleSortMode() {
        sortMode = SortMode.entries[(sortMode.ordinal + 1) % SortMode.entries.size]
        stateStore.saveSortMode(sortMode)
        updateSortLabel()
        loadSongs(preservePlayback = true, showScanning = false)
    }

    private fun updateSortLabel() {
        val label = getString(sortMode.labelRes())
        binding.libraryPanel.textSortLabel.text = label
        binding.libraryPanel.btnSort.contentDescription =
            getString(R.string.sort_current_format, label)
    }

    private fun SortMode.labelRes(): Int = when (this) {
        SortMode.RECENT -> R.string.sort_recent
        SortMode.TITLE -> R.string.sort_title
        SortMode.ARTIST -> R.string.sort_artist
        SortMode.DURATION -> R.string.sort_duration
    }

    /**
     * 队列面板唯一数据源：PlaybackController 当前播放队列。
     *
     * 媒体库页签/搜索只影响左侧列表，不能决定队列内容；否则播放有声书时会出现
     * 计数来自 state.queue（2 部）而列表仍提交音乐子集（Funky Stars…）的错位。
     */
    private fun syncQueueList(queue: List<MusicData>) {
        val ids = queue.map { it.id }
        if (ids == renderedQueueIds) return
        renderedQueueIds = ids
        queueAdapter.submitList(queue)
    }

    private fun renderCounts() {
        val queueSize = lastState.queue.size
        binding.textQueueCount.text = getString(R.string.queue_count_format, queueSize)
        binding.textQueueSubtitle.text =
            getString(R.string.queue_subtitle_count, getString(lastState.mode.labelRes), queueSize)

        // v0.9.5：有声书计数按「部 / 章」统计，与音乐页签的「首」分开。
        if (libraryTab == LibraryTab.AUDIOBOOK) {
            renderAudiobookCounts()
            return
        }
        // v0.9.8：电台页签计数用「台」。
        if (libraryTab == LibraryTab.RADIO) {
            renderRadioCounts()
            return
        }

        val searching = searchQuery.isNotBlank()
        val audiobookTab = libraryTab == LibraryTab.AUDIOBOOK
        // 计数只统计当前页签，避免「10 首」里混进有声书。
        val tabCount = songs.count { it.isAudiobook == audiobookTab }
        binding.libraryPanel.textLibraryCount.text = if (searching) {
            getString(
                if (audiobookTab) {
                    R.string.library_count_search_audiobook_format
                } else {
                    R.string.library_count_search_format
                },
                visibleSongs.size,
                tabCount,
            )
        } else {
            getString(
                if (audiobookTab) R.string.library_count_audiobook_format
                else R.string.library_count_format,
                tabCount,
            )
        }
        binding.libraryPanel.textLibrarySubtitle.text = if (searching) {
            getString(
                if (audiobookTab) {
                    R.string.library_subtitle_audiobook_search
                } else {
                    R.string.library_subtitle_search
                },
                visibleSongs.size,
                tabCount,
            )
        } else {
            getString(
                if (audiobookTab) R.string.library_subtitle_audiobook_count
                else R.string.library_subtitle_count,
                tabCount,
            )
        }
    }

    private fun renderAudiobookCounts() {
        val panel = binding.libraryPanel
        val book = openBookKey?.let { key -> audiobookBooks.firstOrNull { it.key == key } }
        if (book != null) {
            panel.textLibraryCount.text =
                getString(R.string.audiobook_book_chapters, book.chapters.size)
            panel.textLibrarySubtitle.text = book.title
            return
        }
        val query = searchQuery.trim()
        val visibleBooks = audiobookBooks.count { query.isEmpty() || matchesBook(it, query) }
        panel.textLibraryCount.text = if (query.isNotEmpty()) {
            getString(
                R.string.library_count_search_audiobook_format,
                visibleBooks,
                audiobookBooks.size,
            )
        } else {
            getString(R.string.library_count_audiobook_format, audiobookBooks.size)
        }
        panel.textLibrarySubtitle.text = if (query.isNotEmpty()) {
            getString(
                R.string.library_subtitle_audiobook_search,
                visibleBooks,
                audiobookBooks.size,
            )
        } else {
            getString(R.string.library_subtitle_audiobook_count, audiobookBooks.size)
        }
    }

    // ---------------------------------------------------------------------
    // State rendering
    // ---------------------------------------------------------------------

    /**
     * 只在绑定完成后收集；Service 内 StateFlow 会立即回放当前状态，
     * 因此从后台返回时不会丢失播放进度。
     */
    /**
     * 重建后直接复用 Service 内的队列渲染列表：不调用 setQueue / playAt，
     * 正在播放的曲目、进度与播放态完全不受主题切换影响。
     */
    private fun adoptServiceQueue(queue: List<MusicData>) {
        // v0.9.8：直播队列不属于媒体库，只接管右侧队列与页签，不能写进 songs
        // （否则切回音乐页签会看到电台，且媒体库重扫会覆盖正在播放的电台）。
        if (queue.firstOrNull()?.isLive == true) {
            libraryTab = LibraryTab.RADIO
            renderLibraryTabs()
            visibleSongs = emptyList()
            applyFilter()
            syncQueueList(queue)
            renderCounts()
            return
        }
        songs = queue
        refreshAudiobookBooks()
        // v0.9.1：重建后跟随正在播放的队列类型，避免有声书队列落在「音乐」页签显示为空。
        queue.firstOrNull()?.let { first ->
            libraryTab = if (first.isAudiobook) LibraryTab.AUDIOBOOK else LibraryTab.MUSIC
        }
        renderLibraryTabs()
        applyFilter()
        syncQueueList(queue)
        if (!searchEmptyShown) hideStatusCard()
        renderCounts()
    }

    private fun startStateCollection(ctrl: PlaybackController) {
        stateJob?.cancel()
        stateJob = lifecycleScope.launch {
            repeatOnLifecycle(Lifecycle.State.STARTED) {
                ctrl.state.collect { state ->
                    lastState = state
                    if (restoreFromService) {
                        restoreFromService = false
                        when {
                            state.queue.isNotEmpty() -> adoptServiceQueue(state.queue)
                            PermissionUtils.hasAudioPermission(this@MainActivity) -> loadSongs()
                            else -> showPermissionState()
                        }
                    }
                    render(state)
                }
            }
        }
    }

    // ---------------------------------------------------------------------
    // Playback service binding
    // ---------------------------------------------------------------------

    /** 播放命令统一入口：仅在 bind 进行中排队，绑定成功后按顺序执行。 */
    private fun withController(action: (PlaybackController) -> Unit) {
        val current = controller
        if (current != null) {
            action(current)
            return
        }
        // onStop 后不再缓存命令：Service 仍持有真实状态，过期命令重放会重新加载并打断播放。
        if (lifecycle.currentState.isAtLeast(Lifecycle.State.STARTED)) {
            pendingActions.add(action)
        }
    }

    /** 首次播放 / 恢复播放前调用：把 Service 拉成前台，并确保绑定。 */
    private fun startPlaybackService() {
        maybeRequestNotificationPermission()
        MusicPlayService.warmUp(this)
        bindPlaybackService()
    }

    private fun bindPlaybackService() {
        if (bindRequested) return
        bindRequested = true
        val bound = runCatching {
            bindService(
                Intent(this, MusicPlayService::class.java),
                serviceConnection,
                Context.BIND_AUTO_CREATE,
            )
        }.getOrDefault(false)
        if (!bound) bindRequested = false
    }

    private fun unbindPlaybackService() {
        stateJob?.cancel()
        stateJob = null
        if (bindRequested) {
            runCatching { unbindService(serviceConnection) }
            bindRequested = false
        }
        controller = null
    }

    // ---------------------------------------------------------------------
    // Innovation: visualizer idle timer (v0.7.0 INN)
    // ---------------------------------------------------------------------

    /**
     * v0.8.0 · UI fix — 让当前曲目始终停在渐隐带上方。
     * 队列底部有 32dp 收口渐隐，若当前行正好落在最后半行，浅色主题下会被
     * 渐隐带压成一条白边。这里在切歌时把当前行对齐到队列顶部，顺带露出后几首。
     */
    private fun scrollQueueToCurrent(state: PlaybackState) {
        val songId = state.currentSong?.id ?: return
        if (songId == queueScrolledSongId) return
        val index = state.queue.indexOfFirst { it.id == songId }
        if (index < 0) return
        queueScrolledSongId = songId
        binding.queueList.post {
            (binding.queueList.layoutManager as? LinearLayoutManager)
                ?.scrollToPositionWithOffset(index, 0)
        }
    }

    /** 触摸 / 按键都会走到这里：先解除”刚从可视化返回“的抑制，再重新计时。 */
    override fun onUserInteraction() {
        super.onUserInteraction()
        idleSuppressed = false
        resetIdleTimer()
    }

    private fun resetIdleTimer() {
        idleHandler.removeCallbacks(idleRunnable)
        // v0.9.0 安全：只有 PARKED 才允许自动进入可视化；v0.9.7 副驾屏不受限。
        if (!DriveSafetyController.canAutoEnterVisualizer(!isOnPassengerDisplay())) return
        if (idleSuppressed) return
        if (!lifecycle.currentState.isAtLeast(Lifecycle.State.RESUMED)) return
        if (!InnovationSettings.isVisualizerEnabled(this)) return
        if (!lastState.isPlaying) return
        idleHandler.postDelayed(idleRunnable, InnovationSettings.visualizerIdleMillis(this))
    }

    private fun cancelIdleTimer() {
        idleHandler.removeCallbacks(idleRunnable)
    }

    private fun openVisualizerIfIdle() {
        if (!DriveSafetyController.canAutoEnterVisualizer(!isOnPassengerDisplay())) return
        if (idleSuppressed || isFinishing || isDestroyed) return
        if (!lifecycle.currentState.isAtLeast(Lifecycle.State.RESUMED)) return
        if (!InnovationSettings.isVisualizerEnabled(this)) return
        if (!lastState.isPlaying) return
        visualizerLaunched = true
        Log.i(TAG, "idle visualizer launch, idleMs=${InnovationSettings.visualizerIdleMillis(this)}")
        runCatching { startActivity(Intent(this, VisualizerActivity::class.java)) }
            .onFailure {
                visualizerLaunched = false
                Log.w(TAG, "idle visualizer launch failed", it)
            }
    }

    // ---------------------------------------------------------------------
    // Passenger display (P5)
    // ---------------------------------------------------------------------

    /**
     * 主屏顶栏「副屏」按钮：唯一允许启动 / 前置副屏的入口。
     *
     * 副屏由真实 Activity [PassengerDisplayActivity] 承载，通过
     * `ActivityOptions.setLaunchDisplayId` 投放到副屏任务栈；不再使用 Presentation、
     * 延迟重投或任何自动展示逻辑。
     */
    private fun showPassengerScreen() {
        if (isOnPassengerDisplay()) return
        autoLaunchPending = false
        val manager = getSystemService(DisplayManager::class.java)
        val display = manager?.let { findPassengerDisplay(it) }
        if (display == null) {
            passengerPolicy.syncDisplayAvailable(false)
            Toast.makeText(this, R.string.passenger_no_display, Toast.LENGTH_SHORT).show()
            return
        }
        passengerPolicy.syncDisplayAvailable(true)
        val allowed = passengerPolicy.onUserOpenPassenger()
        PassengerDisplaySettings.setSuppressed(this, false)
        if (!allowed) {
            Toast.makeText(this, R.string.passenger_no_display, Toast.LENGTH_SHORT).show()
            return
        }
        launchPassengerOnDisplay(display, userInitiated = true)
    }

    /**
     * v1.0.2 默认双屏：冷启动 / 首次打开主界面时自动尝试在副屏启动一次
     * [PassengerDisplayActivity]。用户手动操作（主屏按钮 / 副屏 ×）、Home / 切换应用、
     * 内部页面返回、Registry 释放都不会把副屏任务重新拉回。
     */
    private fun maybeAutoOpenPassengerDisplay() {
        if (!autoLaunchPending) return
        if (isFinishing || isDestroyed) return
        // 不能用 lifecycle.currentState：Activity.onResume 回调期间 Lifecycle 仍是 STARTED
        // （ON_RESUME 在 onActivityPostResumed 才派发），会误拦截冷启动默认双屏。
        if (!mainResumedForPassenger) return
        if (isOnPassengerDisplay()) {
            autoLaunchPending = false
            return
        }
        val manager = getSystemService(DisplayManager::class.java)
        val display = manager?.let { findPassengerDisplay(it) }
        if (display == null) {
            passengerPolicy.syncDisplayAvailable(false)
            // 暂未检测到副屏：保留 pending，等待 onDisplayAdded 且 RESUMED 时再尝试一次。
            Log.i(TAG, "auto-open passenger skipped: no passenger display")
            return
        }
        if (!passengerPolicy.shouldAutoOpenOnLaunch(isOnPassengerDisplay())) {
            // 本次运行用户已点过 ×：本次不再自动拉起，直到显式点主屏按钮。
            autoLaunchPending = false
            Log.i(TAG, "auto-open passenger skipped: closed by user in this process")
            return
        }
        passengerPolicy.syncDisplayAvailable(true)
        autoLaunchPending = false
        val launched = launchPassengerOnDisplay(display, userInitiated = false)
        if (launched) {
            // 新一次运行默认双屏：同步清除上次运行残留的持久化抑制。
            passengerPolicy.onAutoOpened()
            PassengerDisplaySettings.setSuppressed(this, false)
        }
    }

    /**
     * 在主副屏启动 / 前置 [PassengerDisplayActivity]。
     * 自动启动静默只记 Log；用户主动点击才弹 Toast。
     */
    private fun launchPassengerOnDisplay(display: Display, userInitiated: Boolean): Boolean {
        val intent = Intent(this, PassengerDisplayActivity::class.java).apply {
            addFlags(
                Intent.FLAG_ACTIVITY_NEW_TASK or
                    Intent.FLAG_ACTIVITY_SINGLE_TOP or
                    Intent.FLAG_ACTIVITY_CLEAR_TOP,
            )
        }
        val options = ActivityOptions.makeBasic()
            .setLaunchDisplayId(display.displayId)
            .toBundle()
        return runCatching { startActivity(intent, options) }
            .onSuccess {
                Log.i(
                    TAG,
                    "passenger screen launched, displayId=${display.displayId}, userInitiated=$userInitiated",
                )
                if (userInitiated) {
                    Toast.makeText(this, R.string.passenger_opened, Toast.LENGTH_SHORT).show()
                }
            }
            .onFailure { error ->
                Log.w(
                    TAG,
                    "passenger screen launch failed, displayId=${display.displayId}, userInitiated=$userInitiated",
                    error,
                )
                if (userInitiated) {
                    Toast.makeText(this, R.string.passenger_no_display, Toast.LENGTH_SHORT).show()
                }
            }
            .isSuccess
    }

    private fun currentDisplayId(): Int = display?.displayId ?: Display.DEFAULT_DISPLAY

    private fun isOnPassengerDisplay(): Boolean =
        observedDisplayId != Display.DEFAULT_DISPLAY

    private fun findPassengerDisplay(manager: DisplayManager): Display? {
        val presentationDisplays =
            manager.getDisplays(DisplayManager.DISPLAY_CATEGORY_PRESENTATION)
                .filter { it.displayId != Display.DEFAULT_DISPLAY }
        presentationDisplays.firstOrNull()?.let { return it }
        // 部分车机 HDMI 屏未注册 PRESENTATION 类别，退化为任意非默认且可用的显示器。
        return manager.displays.firstOrNull {
            it.displayId != Display.DEFAULT_DISPLAY && it.state == Display.STATE_ON
        }
    }

    /** 只维护副屏显示器可用性，绝不自动启动副屏。 */
    private fun registerPassengerDisplayListener() {
        if (passengerDisplayListener != null) return
        val manager = getSystemService(DisplayManager::class.java) ?: return
        val listener = object : DisplayManager.DisplayListener {
            override fun onDisplayAdded(displayId: Int) {
                if (displayId == Display.DEFAULT_DISPLAY) return
                passengerPolicy.onDisplayAdded()
                // 仅当本实例仍在等待首次自动打开且已 RESUMED 时才会真正拉起。
                maybeAutoOpenPassengerDisplay()
            }

            override fun onDisplayRemoved(displayId: Int) {
                if (displayId == Display.DEFAULT_DISPLAY) return
                passengerPolicy.onDisplayRemoved()
            }

            override fun onDisplayChanged(displayId: Int) = Unit
        }
        runCatching { manager.registerDisplayListener(listener, Handler(Looper.getMainLooper())) }
            .onSuccess { passengerDisplayListener = listener }
            .onFailure { Log.w(TAG, "注册副屏显示器监听失败", it) }
    }

    private fun unregisterPassengerDisplayListener() {
        val listener = passengerDisplayListener ?: return
        passengerDisplayListener = null
        runCatching {
            getSystemService(DisplayManager::class.java)?.unregisterDisplayListener(listener)
        }
    }

    private fun maybeRequestNotificationPermission() {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU) return
        if (notificationPermissionRequested) return
        notificationPermissionRequested = true
        val granted = ContextCompat.checkSelfPermission(
            this,
            Manifest.permission.POST_NOTIFICATIONS,
        ) == PackageManager.PERMISSION_GRANTED
        if (!granted) notificationPermissionLauncher.launch(Manifest.permission.POST_NOTIFICATIONS)
    }

    private fun render(state: PlaybackState) {
        val song = state.currentSong
        val duration = currentDurationMs(state)
        val live = state.isLive
        with(binding.playerPanel) {
            applyMarqueeTitle(textTitle, song?.title ?: getString(R.string.no_song_selected))
            // v0.9.8：直播在数据层不带艺术家，副标题固定显示「网络电台」。
            textArtist.text = when {
                song == null -> getString(R.string.unknown_artist)
                live -> getString(R.string.radio_network)
                else -> song.artist
            }
            textAlbum.text = song?.let { getString(R.string.player_album_suffix, it.album) }
                ?: getString(R.string.unknown_album)
            textCoverGlyph.text =
                song?.title?.trim()?.take(1)?.takeIf { it.isNotBlank() } ?: "♪"
            renderCover(state)
            // v0.9.8：直播没有可信时长，时间码两端都显示「直播」，进度条禁用。
            textDuration.text =
                if (live) getString(R.string.radio_live) else TimeUtils.formatDuration(duration)
            if (!isUserSeeking) {
                textElapsed.text = if (live) {
                    getString(R.string.radio_live)
                } else {
                    TimeUtils.formatDuration(state.positionMs)
                }
                seekProgress.progress =
                    if (live) 0 else progressPercent(state.positionMs, duration)
            }
            seekProgress.isEnabled = !live
            seekProgress.alpha = if (live) 0.45f else 1f

            btnPlayPause.setImageResource(
                if (state.isPlaying) R.drawable.ic_pause else R.drawable.ic_play,
            )
            btnPlayPause.contentDescription =
                getString(if (state.isPlaying) R.string.pause else R.string.play)
            textPlayState.text = playStateLabel(state)
            textPlayState.contentDescription = state.error
                ?.let { getString(R.string.playback_error_format, it) }
                ?: textPlayState.text

            textMode.text = getString(state.mode.labelRes)
            iconMode.setImageResource(
                when (state.mode) {
                    PlayMode.SEQUENCE, PlayMode.LOOP_ALL -> R.drawable.ic_repeat
                    PlayMode.SHUFFLE -> R.drawable.ic_shuffle
                    PlayMode.REPEAT_ONE -> R.drawable.ic_repeat_one
                },
            )
            btnMode.contentDescription =
                getString(R.string.mode_description_format, getString(state.mode.labelRes))
            // v0.9.8：直播不循环、不倍速，两个入口禁用但保留位置，避免布局跳动。
            btnMode.isEnabled = !live
            btnMode.alpha = if (live) 0.45f else 1f

            // v0.9.2：倍速对所有曲目开放；没有当前歌曲 / 直播时不显示入口。
            val hasSong = song != null
            btnSpeed.visibility = if (hasSong && !live) View.VISIBLE else View.GONE
            if (hasSong) {
                val speedLabel = AudiobookSpeed.label(state.speed)
                textSpeed.text = speedLabel
                btnSpeed.contentDescription =
                    getString(R.string.cd_audiobook_speed, speedLabel)
            }

            updateLyricLine(state)
        }

        // v0.9.8：电台列表高亮跟随直播曲目，切页签 / 搜索后仍能对上。
        if (libraryTab == LibraryTab.RADIO || state.isLive) {
            radioAdapter.setSelectedId(song?.takeIf { it.isLive }?.id)
        }

        val hasQueue = state.queue.isNotEmpty()
        // 计数与列表都跟随 Service 队列，保证两者严格一致。
        syncQueueList(state.queue)
        binding.textQueueEmpty.visibility = if (hasQueue) View.GONE else View.VISIBLE
        binding.viewQueueFade.visibility = if (hasQueue) View.VISIBLE else View.GONE
        if (hasQueue) {
            libraryAdapter.setSelectedSongId(state.currentSong?.id)
            queueAdapter.setSelectedSongId(state.currentSong?.id)
            scrollQueueToCurrent(state)
        }
        renderCounts()
        // v0.9.5：章节层/书目层随播放状态刷新（当前章高亮、书断点文案）。
        if (libraryTab == LibraryTab.AUDIOBOOK && currentTab == Tab.LIBRARY &&
            binding.libraryPanel.libraryStatusCard.visibility != View.VISIBLE
        ) {
            applyAudiobookFilter()
        }

        if (state.isPlaying != idleTrackedPlaying) {
            idleTrackedPlaying = state.isPlaying
            if (state.isPlaying) resetIdleTimer() else cancelIdleTimer()
        }
    }

    /**
     * 播放错误 / 自动跳过提示：按状态变化去重，错误清除后允许再次提示。
     *
     * 优先在播放器内状态条展示，同一提示不会重复弹出；状态条 3 秒后自动隐藏。
     */
    private fun renderPlaybackNotices(state: PlaybackState) {
        val skipBumped = state.skipNoticeCount > lastShownSkipCount
        if (skipBumped) lastShownSkipCount = state.skipNoticeCount
        val focusBumped = state.focusNoticeCount > lastShownFocusCount
        if (focusBumped) lastShownFocusCount = state.focusNoticeCount
        // v0.9.1：有声书自动续播的位置提示，只在真正续播（位置 > 0）时出现一次。
        val resumeBumped = state.resumeNoticeCount > lastShownResumeCount
        if (resumeBumped) lastShownResumeCount = state.resumeNoticeCount

        val error = state.error
        val allBrokenNew = state.allBroken && !lastShownAllBroken
        val errorNew = !state.allBroken && error != null && error != lastShownError

        if (state.allBroken) {
            lastShownAllBroken = true
            lastShownError = error
        } else if (error != null) {
            lastShownAllBroken = false
            lastShownError = error
        } else {
            lastShownAllBroken = false
            lastShownError = null
        }

        // 一帧内可能同时收到跳过与错误，按严重程度只展示一条，避免覆盖/叠加。
        val message = when {
            allBrokenNew -> getString(R.string.playback_all_broken)
            errorNew -> getString(R.string.playback_error_format, error)
            resumeBumped && state.resumeNoticePositionMs > 0L -> getString(
                R.string.audiobook_resume_notice,
                TimeUtils.formatDuration(state.resumeNoticePositionMs),
            )
            focusBumped -> focusNoticeMessage(state.focusNotice)
            skipBumped -> getString(R.string.playback_skip_broken)
            else -> null
        }
        if (message != null) showPlaybackNotice(message)
    }

    private fun showPlaybackNotice(message: String) {
        val notice = binding.playerPanel.textPlaybackNotice
        // 警告与歌词共用固定 32dp 行：交替显示，不增加/减少高度
        binding.playerPanel.textLyricPreview.visibility = View.GONE
        notice.text = message
        notice.visibility = View.VISIBLE
        noticeHandler.removeCallbacks(hideNoticeRunnable)
        noticeHandler.postDelayed(hideNoticeRunnable, NOTICE_DURATION_MS)
    }

    /**
     * v0.9.2 · 标题固定单行 marquee。
     *
     * 只有文案真的变化才重设 text 并重新选中，避免状态流逐帧刷新时把滚动位置反复归零。
     */
    private fun applyMarqueeTitle(view: TextView, text: String) {
        if (view.text.toString() != text) {
            view.text = text
            view.isSelected = false
            view.isSelected = true
        } else if (!view.isSelected) {
            view.isSelected = true
        }
    }

    /**
     * v0.9.2 · 主屏单行歌词预览。
     *
     * 切歌时异步加载同名 `.lrc`；加载中先留空，避免先闪「暂无歌词」。
     * 只有当前行变化才写 text，播放位置每帧刷新不会重绘。
     */
    private fun updateLyricLine(state: PlaybackState) {
        val song = state.currentSong ?: state.queue.getOrNull(state.currentIndex)
        if (song == null) {
            lyricLoadJob?.cancel()
            lyricLoadJob = null
            lyricSongId = null
            currentLyrics = null
            currentLyricIndex = Int.MIN_VALUE
            setLyricText("")
            return
        }
        // v0.9.8：直播没有本地 LRC，也不该按 http 地址去找文件；固定占位文案。
        if (song.isLive) {
            lyricLoadJob?.cancel()
            lyricLoadJob = null
            lyricSongId = song.id
            currentLyrics = null
            currentLyricIndex = Int.MIN_VALUE
            setLyricText(getString(R.string.radio_lyric_placeholder))
            return
        }
        if (song.id != lyricSongId) {
            lyricSongId = song.id
            currentLyrics = null
            currentLyricIndex = Int.MIN_VALUE
            currentLyricText = null
            setLyricText("")
            startLyricLoad(song)
            return
        }
        val lyrics = currentLyrics
        if (lyrics == null) {
            // 仍在加载：留空；确认无歌词时由 startLyricLoad 收尾写「暂无歌词」
            if (lyricLoadJob?.isActive != true) {
                setLyricText(if (song.isAudiobook) getString(R.string.lyrics_empty) else "")
            }
            return
        }
        val index = LrcParser.findLineIndex(lyrics.lines, state.positionMs)
        if (index == currentLyricIndex) return
        currentLyricIndex = index
        setLyricText(lyrics.lines.getOrNull(index)?.text.orEmpty())
    }

    private fun startLyricLoad(song: MusicData) {
        lyricLoadJob?.cancel()
        lyricLoadJob = lifecycleScope.launch {
            val lyrics = runCatching { lyricsRepository.load(song) }.getOrNull()
            if (song.id != lyricSongId) return@launch
            currentLyrics = lyrics
            currentLyricIndex = Int.MIN_VALUE
            currentLyricText = null
            if (lyrics == null) {
                setLyricText(if (song.isAudiobook) getString(R.string.lyrics_empty) else "")
            } else {
                updateLyricLine(lastState)
            }
        }
    }

    private fun setLyricText(text: String) {
        val view = binding.playerPanel.textLyricPreview
        if (currentLyricText == text && view.text.toString() == text) return
        currentLyricText = text
        view.text = text
    }

    /** P5：把音频焦点事件映射为提示条文案；null 表示本帧没有需要展示的事件。 */
    private fun focusNoticeMessage(notice: AudioFocusNotice?): String? = when (notice) {
        AudioFocusNotice.DENIED -> getString(R.string.focus_denied)
        AudioFocusNotice.LOST -> getString(R.string.focus_lost)
        AudioFocusNotice.TRANSIENT_PAUSED -> getString(R.string.focus_paused)
        AudioFocusNotice.DUCKED -> getString(R.string.focus_ducked)
        AudioFocusNotice.RESUMED -> getString(R.string.focus_resumed)
        null -> null
    }

    /**
     * 有内嵌封面时显示真实封面，无封面时保留首字占位（不改变现有布局与 ID）。
     * 只有「封面所属曲目」变化才重设位图，进度刷新时不做无谓重绘。
     */
    private fun renderCover(state: PlaybackState) {
        val panel = binding.playerPanel
        val art = state.albumArt
        val songId = state.currentSong?.id
        val key = if (art != null) songId else null
        if (key == shownCoverSongId) return
        shownCoverSongId = key

        if (art != null && songId != null) {
            panel.imageCover.setImageBitmap(art)
            panel.imageCover.visibility = View.VISIBLE
            panel.textCoverGlyph.visibility = View.GONE
            Motion.crossFade(panel.imageCover)
        } else {
            panel.imageCover.setImageDrawable(null)
            panel.imageCover.visibility = View.GONE
            panel.textCoverGlyph.visibility = View.VISIBLE
            Motion.crossFade(panel.textCoverGlyph)
        }
    }

    private fun playStateLabel(state: PlaybackState): String = when {
        // v0.9.8：直播的连接 / 播放用专门文案，与本地文件区分。
        state.isLive && state.error != null -> getString(R.string.radio_connect_failed)
        state.isLive && state.isLoading -> getString(R.string.radio_connecting)
        state.isLive && state.isPlaying -> getString(R.string.radio_playing)
        state.isLive && state.isPrepared -> getString(R.string.radio_live)
        state.error != null -> getString(R.string.play_state_failed)
        state.isLoading -> getString(R.string.play_state_loading)
        state.isPlaying -> getString(R.string.play_state_playing)
        state.isPrepared -> getString(R.string.play_state_paused)
        else -> getString(R.string.play_state_ready)
    }

    private fun currentDurationMs(state: PlaybackState = lastState): Long =
        state.durationMs.takeIf { it > 0L }
            ?: state.currentSong?.duration
            ?: 0L

    private fun progressPercent(positionMs: Long, durationMs: Long): Int {
        if (durationMs <= 0L) return 0
        return ((positionMs.coerceAtLeast(0L) * 100) / durationMs).toInt().coerceIn(0, 100)
    }

    // ---------------------------------------------------------------------
    // Library status card
    // ---------------------------------------------------------------------

    private fun showScanningState() {
        val panel = binding.libraryPanel
        searchEmptyShown = false
        panel.libraryStatusCard.visibility = View.VISIBLE
        panel.progressLibrary.visibility = View.VISIBLE
        panel.libraryList.visibility = View.GONE
        panel.libraryStatusIcon.setImageResource(R.drawable.ic_search)
        panel.libraryStatusIcon.imageTintList = infoTint()
        panel.textLibraryStatusTitle.text = getString(R.string.library_status_scanning_title)
        panel.textLibraryStatusMessage.text = getString(R.string.library_status_scanning_message)
        panel.btnPermission.visibility = View.GONE
        panel.btnRetry.visibility = View.GONE
    }

    private fun showPermissionState() {
        val panel = binding.libraryPanel
        searchEmptyShown = false
        panel.libraryStatusCard.visibility = View.VISIBLE
        panel.progressLibrary.visibility = View.GONE
        panel.libraryList.visibility = View.GONE
        panel.libraryStatusIcon.setImageResource(R.drawable.ic_lock)
        panel.libraryStatusIcon.imageTintList = infoTint()
        panel.textLibraryStatusTitle.text = getString(R.string.status_title_permission)
        panel.textLibraryStatusMessage.text = getString(R.string.status_message_permission)
        panel.btnPermission.text = getString(R.string.library_status_permission_action)
        panel.btnPermission.visibility = View.VISIBLE
        panel.btnRetry.visibility = View.GONE
        selectTab(Tab.LIBRARY)
    }

    private fun showEmptyState() {
        val panel = binding.libraryPanel
        searchEmptyShown = false
        panel.libraryStatusCard.visibility = View.VISIBLE
        panel.progressLibrary.visibility = View.GONE
        panel.libraryList.visibility = View.GONE
        panel.libraryStatusIcon.setImageResource(R.drawable.ic_folder)
        panel.libraryStatusIcon.imageTintList = infoTint()
        panel.textLibraryStatusTitle.text = getString(R.string.library_status_empty_title)
        panel.textLibraryStatusMessage.text = getString(R.string.library_status_empty_message)
        panel.btnPermission.visibility = View.GONE
        panel.btnRetry.text = getString(R.string.library_status_rescan_action)
        panel.btnRetry.visibility = View.VISIBLE
        selectTab(Tab.LIBRARY)
    }

    /**
     * v0.9.1：当前页签没有内容（例如还没有有声书）时的空态，
     * 复用同一张状态卡，标题 / 文案按页签切换。
     */
    private fun showTabEmptyState() {
        val panel = binding.libraryPanel
        val audiobook = libraryTab == LibraryTab.AUDIOBOOK
        searchEmptyShown = false
        panel.libraryStatusCard.visibility = View.VISIBLE
        panel.progressLibrary.visibility = View.GONE
        panel.libraryList.visibility = View.GONE
        panel.libraryStatusIcon.setImageResource(R.drawable.ic_folder)
        panel.libraryStatusIcon.imageTintList = infoTint()
        panel.textLibraryStatusTitle.text = getString(
            if (audiobook) {
                R.string.library_status_audiobook_empty_title
            } else {
                R.string.library_status_music_empty_title
            },
        )
        panel.textLibraryStatusMessage.text = getString(
            if (audiobook) {
                R.string.library_status_audiobook_empty_message
            } else {
                R.string.library_status_music_empty_message
            },
        )
        panel.btnPermission.visibility = View.GONE
        panel.btnRetry.text = getString(R.string.library_status_rescan_action)
        panel.btnRetry.visibility = View.VISIBLE
        selectTab(Tab.LIBRARY)
    }

    private fun showSearchEmptyState(query: String) {
        val panel = binding.libraryPanel
        searchEmptyShown = true
        panel.libraryStatusCard.visibility = View.VISIBLE
        panel.progressLibrary.visibility = View.GONE
        panel.libraryList.visibility = View.GONE
        panel.libraryStatusIcon.setImageResource(R.drawable.ic_search)
        panel.libraryStatusIcon.imageTintList = infoTint()
        panel.textLibraryStatusTitle.text = getString(R.string.library_status_search_empty_title)
        panel.textLibraryStatusMessage.text =
            getString(R.string.library_status_search_empty_message, query)
        panel.btnPermission.visibility = View.GONE
        panel.btnRetry.visibility = View.GONE
    }

    private fun showErrorState(reason: String) {
        val panel = binding.libraryPanel
        searchEmptyShown = false
        panel.libraryStatusCard.visibility = View.VISIBLE
        panel.progressLibrary.visibility = View.GONE
        panel.libraryList.visibility = View.GONE
        panel.libraryStatusIcon.setImageResource(R.drawable.ic_alert)
        panel.libraryStatusIcon.imageTintList = ColorStateList.valueOf(
            ContextCompat.getColor(this, R.color.danger),
        )
        panel.textLibraryStatusTitle.text = getString(R.string.library_status_error_title)
        panel.textLibraryStatusMessage.text = reason
        panel.btnPermission.visibility = View.GONE
        panel.btnRetry.text = getString(R.string.library_status_rescan_action)
        panel.btnRetry.visibility = View.VISIBLE
        selectTab(Tab.LIBRARY)
    }

    private fun hideStatusCard() {
        val panel = binding.libraryPanel
        searchEmptyShown = false
        panel.libraryStatusCard.visibility = View.GONE
        panel.progressLibrary.visibility = View.GONE
        panel.libraryList.visibility = View.VISIBLE
    }

    private fun infoTint(): ColorStateList =
        ColorStateList.valueOf(ContextCompat.getColor(this, R.color.blue))

    // ---------------------------------------------------------------------
    // Navigation / shell
    // ---------------------------------------------------------------------

    private fun selectTab(tab: Tab) {
        // 切主 Tab 一律收起键盘，避免浮层跨页残留。
        if (::keyboardController.isInitialized) keyboardController.hide()
        currentTab = tab
        val playerSelected = tab == Tab.PLAYER
        if (playerSelected) {
            Motion.switchTo(binding.libraryPanel.root, binding.playerPanel.root)
        } else {
            Motion.switchTo(binding.playerPanel.root, binding.libraryPanel.root)
        }

        styleNavItem(binding.navPlay, binding.navPlayIcon, binding.navPlayLabel, playerSelected)
        styleNavItem(
            binding.navLibrary,
            binding.navLibraryIcon,
            binding.navLibraryLabel,
            !playerSelected,
        )
        styleNavItem(binding.navSettings, binding.navSettingsIcon, binding.navSettingsLabel, false)
        if (::chapterBackCallback.isInitialized) {
            chapterBackCallback.isEnabled =
                tab == Tab.LIBRARY &&
                libraryTab == LibraryTab.AUDIOBOOK &&
                openBookKey != null
        }
    }

    private fun styleNavItem(
        item: View,
        icon: ImageView,
        label: TextView,
        selected: Boolean,
    ) {
        item.isSelected = selected
        val labelColor = ContextCompat.getColor(
            this,
            if (selected) R.color.text_primary else R.color.text_secondary,
        )
        val iconColor = ContextCompat.getColor(
            this,
            if (selected) R.color.accent else R.color.text_secondary,
        )
        label.setTextColor(labelColor)
        icon.imageTintList = ColorStateList.valueOf(iconColor)
    }

    /** 主题切换重建 Activity 前保存搜索词与页签，避免用户输入被清空。 */
    private fun restoreUiState(state: Bundle?) {
        if (state == null) return
        val query = state.getString(KEY_SEARCH_QUERY).orEmpty()
        if (query.isNotEmpty()) {
            binding.libraryPanel.searchLibrary.setText(query)
            binding.libraryPanel.searchLibrary.setSelection(query.length)
        }
        if (state.getInt(KEY_TAB, Tab.PLAYER.ordinal) == Tab.LIBRARY.ordinal) {
            selectTab(Tab.LIBRARY)
        }
        // v0.9.8：三页签通用恢复；旧版本只存过 0/1，ordinal 语义向后兼容。
        val restoredTab = LibraryTab.entries
            .getOrNull(state.getInt(KEY_LIBRARY_TAB, LibraryTab.MUSIC.ordinal))
            ?: LibraryTab.MUSIC
        if (restoredTab != LibraryTab.MUSIC) {
            libraryTab = restoredTab
            renderLibraryTabs()
            applyFilter()
        }
    }

    private fun enableImmersiveMode() {
        WindowCompat.setDecorFitsSystemWindows(window, false)
        WindowInsetsControllerCompat(window, window.decorView).apply {
            hide(WindowInsetsCompat.Type.systemBars())
            systemBarsBehavior =
                WindowInsetsControllerCompat.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
        }
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
    }

    override fun onStart() {
        super.onStart()
        // v0.9.7：副屏实例登记占用，默认屏据此停止向该屏投放副驾卡片。
        observedDisplayId = currentDisplayId()
        passengerPolicy.syncSuppressed(PassengerDisplaySettings.isSuppressed(this))
        if (isOnPassengerDisplay()) {
            PassengerDisplayRegistry.occupy(observedDisplayId)
        }
        // v0.9.0 安全：与可视化/设置页共享同一份车速状态（引用计数）。
        DriveSafetyController.start(this)
        // 只建立 UI 与 Service 的连接；暂停态返回时也能拿到最新状态。
        bindPlaybackService()
        registerPassengerDisplayListener()
    }

    override fun onResume() {
        super.onResume()
        mainResumedForPassenger = true
        clockTicker.run()
        // v0.8.0 · UI fix — 从可视化返回后先压住自动进入：否则返回瞬间
        // onUserInteraction 解除抑制，5s/15s 后立刻又弹一次，形成循环。
        if (visualizerLaunched) {
            visualizerLaunched = false
            idleSuppressed = true
            cancelIdleTimer()
        }
        if (libraryObserver == null) {
            libraryObserver = repository.registerObserver {
                if (PermissionUtils.hasAudioPermission(this)) {
                    loadSongs(preservePlayback = true, showScanning = false)
                }
            }
        }
        startUsbMonitor()
        // onPause 前被取消的 USB 挂载/拔出/扫描刷新在回到前台后补做（保留 pending）
        if (usbRefreshPending && PermissionUtils.hasAudioPermission(this)) {
            scheduleUsbRefresh(0L, fromRemoval = usbPendingRemovalRefresh)
        }
        // 从可视化返回：等下一次用户操作再重新计时，避免无操作时反复自弹。
        if (visualizerLaunched) {
            visualizerLaunched = false
            idleSuppressed = true
        }
        resetIdleTimer()
        // v1.0.2 冷启动 / 首次打开主界面默认双屏（仅新建主实例自动尝试一次）。
        maybeAutoOpenPassengerDisplay()
    }

    override fun onPause() {
        super.onPause()
        mainResumedForPassenger = false
        // 进入后台 / 跳转设置、可视化、副驾设置时收起键盘。
        if (::keyboardController.isInitialized) keyboardController.hide()
        clockHandler.removeCallbacks(clockTicker)
        cancelIdleTimer()
        libraryObserver?.close()
        libraryObserver = null
        stopUsbMonitor()
    }

    override fun onStop() {
        super.onStop()
        DriveSafetyController.stop(this)
        // v0.9.2 · 停掉歌词 IO；下次 STARTED 重新收集状态时会按缓存重新加载
        lyricLoadJob?.cancel()
        lyricLoadJob = null
        lyricSongId = null
        // 退后台前落盘当前进度；随后仅解除 UI 绑定，Service 与 MediaPlayer 继续存活。
        controller?.savePlaybackState()
        if (isOnPassengerDisplay() && !isChangingConfigurations) {
            PassengerDisplayRegistry.release(observedDisplayId)
            if (isFinishing) {
                PassengerChildReturn.notifyChildFinished(observedDisplayId)
            }
        }
        unregisterPassengerDisplayListener()
        unbindPlaybackService()
    }

    override fun onSaveInstanceState(outState: Bundle) {
        if (::binding.isInitialized) {
            outState.putString(KEY_SEARCH_QUERY, searchQuery)
            val tab = if (binding.libraryPanel.root.visibility == View.VISIBLE) {
                Tab.LIBRARY
            } else {
                Tab.PLAYER
            }
            outState.putInt(KEY_TAB, tab.ordinal)
            outState.putInt(KEY_LIBRARY_TAB, libraryTab.ordinal)
        }
        super.onSaveInstanceState(outState)
    }

    override fun onDestroy() {
        super.onDestroy()
        if (isOnPassengerDisplay() && !isChangingConfigurations) {
            PassengerDisplayRegistry.release(observedDisplayId)
        }
        clockHandler.removeCallbacksAndMessages(null)
        noticeHandler.removeCallbacks(hideNoticeRunnable)
        idleHandler.removeCallbacksAndMessages(null)
        libraryObserver?.close()
        libraryObserver = null
        stopUsbMonitor()
        loadJob?.cancel()
        radioLoadJob?.cancel()
        lyricLoadJob?.cancel()
        pendingActions.clear()
        unbindPlaybackService()
    }

    private companion object {
        const val TAG = "MainActivity"
        const val NOTICE_DURATION_MS = 3_000L
        /** v1.0.0：USB 挂载后的静默快速刷新时间点（立即 + 900ms + 3.5s）。 */
        const val USB_REFRESH_MOUNT_SECOND_MS = 900L
        const val USB_REFRESH_MOUNT_THIRD_MS = 3_500L
        /** v1.0.0：U 盘媒体扫描结束 / 拔出后的静默刷新延迟。 */
        const val USB_REFRESH_SCAN_FINISHED_MS = 600L
        const val USB_REFRESH_REMOVE_FIRST_MS = 600L
        const val USB_REFRESH_REMOVE_SECOND_MS = 2_500L
        const val KEY_SEARCH_QUERY = "ui_state_search_query"
        const val KEY_TAB = "ui_state_tab"
        const val KEY_LIBRARY_TAB = "ui_state_library_tab"
    }
}