package com.example.automediaplayer.ui

import android.app.ActivityOptions
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.ServiceConnection
import android.hardware.display.DisplayManager
import android.os.Bundle
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.util.Log
import android.view.Display
import android.widget.Toast
import androidx.appcompat.app.AppCompatActivity
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowInsetsControllerCompat
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.lifecycleScope
import com.example.automediaplayer.R
import com.example.automediaplayer.databinding.PresentationPassengerBinding
import com.example.automediaplayer.playback.MusicPlayService
import com.example.automediaplayer.playback.PlaybackController

/**
 * 副驾屏真实 Activity：运行在副屏（display 2）的系统任务栈里，由系统管理前后台。
 *
 * 取代原先挂在主屏 MainActivity 上的 `PassengerPresentation`（TYPE_PRESENTATION 窗口）。
 * 因为 Presentation 不在副屏任务栈中，用户按 Home 或打开其他应用时它仍会盖在最上层；
 * 改为真实 Activity 后，Home / 其他应用会自然覆盖它，不再需要任何自动 dismiss 逻辑。
 *
 * 生命周期与职责：
 * - 只由主屏「副屏」按钮（[MainActivity.showPassengerScreen]）通过
 *   `setLaunchDisplayId` 显式启动/前置；
 * - onStart 绑定 [MusicPlayService]（BIND_AUTO_CREATE，主屏未播放时也能连接显示空态）；
 * - onResume 才登记 [PassengerDisplayRegistry] 占用，onStop 释放占用但不 finish、
 *   不写永久抑制，保证按 Home 后任务仍在、可被主屏按钮重新前置；
 * - ×：写 suppressed=true 并 finishAndRemoveTask()，之后只能由主屏按钮重新打开；
 * - 设置 / 点歌：在同一个 displayId 启动对应 Activity，子页面正常返回后回到本页。
 */
class PassengerDisplayActivity : AppCompatActivity() {

    private lateinit var binding: PresentationPassengerBinding
    private var controller: PassengerScreenController? = null
    private var boundService: MusicPlayService? = null
    private var bindRequested = false
    private var observedDisplayId: Int = Display.DEFAULT_DISPLAY
    /** 上一次 controller 已销毁歌姬 WebView；再次 onStart 时需要重新 inflate 布局。 */
    private var bindingUsedByController = false
    /** 通过本页跳转到设置 / 点歌后记录目标 displayId；仅用于内部子页面 finish 返回。 */
    private var awaitingInternalReturnDisplayId: Int = -1
    private var displayListener: DisplayManager.DisplayListener? = null

    private val childFinishedListener: (Int) -> Unit = { displayId ->
        onInternalChildFinished(displayId)
    }

    private val serviceConnection = object : ServiceConnection {
        override fun onServiceConnected(name: ComponentName?, service: IBinder?) {
            val bound = (service as? MusicPlayService.LocalBinder)?.getService() ?: return
            if (!lifecycle.currentState.isAtLeast(Lifecycle.State.STARTED)) {
                unbindPlaybackService()
                return
            }
            boundService = bound
            attachController(bound.controller)
        }

        override fun onServiceDisconnected(name: ComponentName?) {
            bindRequested = false
            boundService = null
            detachController()
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        ThemeSettings.apply(this)
        super.onCreate(savedInstanceState)
        binding = PresentationPassengerBinding.inflate(layoutInflater)
        setContentView(binding.root)
        enableImmersiveMode()
        observedDisplayId = currentDisplayId()

        PassengerChildReturn.onChildFinished = childFinishedListener
        registerDisplayRemovalListener()
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        observedDisplayId = currentDisplayId()
        awaitingInternalReturnDisplayId = -1
    }

    override fun onStart() {
        super.onStart()
        observedDisplayId = currentDisplayId()
        bindPlaybackService()
    }

    override fun onResume() {
        super.onResume()
        observedDisplayId = currentDisplayId()
        // 用户主动重新打开 / 从内部子页面自然返回：清除等待标记，避免多余的前置调用。
        awaitingInternalReturnDisplayId = -1
        PassengerDisplayRegistry.occupy(observedDisplayId)
        enableImmersiveMode()
    }

    override fun onStop() {
        super.onStop()
        // 只释放占用，不 finish、不写永久抑制：按 Home 后任务保留，主屏按钮可再次前置。
        PassengerDisplayRegistry.release(observedDisplayId)
        detachController()
        unbindPlaybackService()
    }

    override fun onDestroy() {
        detachController()
        unbindPlaybackService()
        unregisterDisplayRemovalListener()
        if (PassengerChildReturn.onChildFinished === childFinishedListener) {
            PassengerChildReturn.onChildFinished = null
        }
        super.onDestroy()
    }

    // ---------------------------------------------------------------------
    // Service 绑定 / 控制器生命周期
    // ---------------------------------------------------------------------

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
        if (!bound) {
            bindRequested = false
            Log.w(TAG, "无法绑定播放服务")
        }
    }

    private fun unbindPlaybackService() {
        if (bindRequested) {
            runCatching { unbindService(serviceConnection) }
            bindRequested = false
        }
        boundService = null
    }

    private fun attachController(playbackController: PlaybackController) {
        if (controller != null) return
        if (bindingUsedByController) {
            // 上一次 onStop 已 destroy 歌姬 WebView，重建整棵视图确保歌姬与回调都是新实例。
            binding = PresentationPassengerBinding.inflate(layoutInflater)
            setContentView(binding.root)
            enableImmersiveMode()
        }
        bindingUsedByController = true
        val created = PassengerScreenController(
            context = this,
            binding = binding,
            scope = lifecycleScope,
            playbackController = playbackController,
            onOpenSettings = { openSettingsOnDisplay() },
            onOpenMain = { openMainOnDisplay() },
            onClose = { closeByUser() },
        )
        controller = created
        created.start()
    }

    private fun detachController() {
        val current = controller ?: return
        controller = null
        runCatching { current.release() }
            .onFailure { Log.w(TAG, "释放副驾控制器失败", it) }
    }

    // ---------------------------------------------------------------------
    // 用户操作：关闭 × / 设置 / 点歌
    // ---------------------------------------------------------------------

    private fun closeByUser() {
        awaitingInternalReturnDisplayId = -1
        PassengerDisplaySettings.setSuppressed(this, true)
        // v1.0.2：记录「本次进程运行用户已手动关闭 ×」，阻止主屏 onResume/onDisplayAdded/重建后自动重投。
        PassengerDisplayPolicy.forProcess().onUserClosePassenger()
        PassengerDisplayRegistry.release(observedDisplayId)
        Toast.makeText(this, R.string.passenger_released, Toast.LENGTH_SHORT).show()
        finishAndRemoveTask()
    }

    private fun openSettingsOnDisplay() {
        launchChildOnDisplay(SettingsActivity::class.java, R.string.passenger_settings_unavailable)
    }

    private fun openMainOnDisplay() {
        launchChildOnDisplay(MainActivity::class.java, R.string.passenger_main_unavailable)
    }

    private fun launchChildOnDisplay(target: Class<*>, failureRes: Int) {
        val displayId = currentDisplayId()
        val intent = Intent(this, target).apply {
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_MULTIPLE_TASK)
        }
        val options = ActivityOptions.makeBasic()
            .setLaunchDisplayId(displayId)
            .toBundle()
        runCatching { startActivity(intent, options) }
            .onSuccess {
                awaitingInternalReturnDisplayId = displayId
                Log.i(TAG, "launched ${target.simpleName} on displayId=$displayId")
            }
            .onFailure { error ->
                awaitingInternalReturnDisplayId = -1
                Log.w(TAG, "launch ${target.simpleName} failed on displayId=$displayId", error)
                Toast.makeText(this, failureRes, Toast.LENGTH_SHORT).show()
            }
    }

    /**
     * 仅处理本页主动跳出的内部子页面（副屏设置 / 副屏点歌）正常 finish 的返回：
     * 若子页面在独立 task 中关闭后没有自然露出本页，则把本页任务带回副屏前台。
     * 绝不响应 Home / 切换其他应用。
     */
    private fun onInternalChildFinished(displayId: Int) {
        if (isFinishing || isDestroyed) return
        if (displayId == Display.DEFAULT_DISPLAY) return
        if (displayId != observedDisplayId && displayId != currentDisplayId()) return
        if (awaitingInternalReturnDisplayId != displayId) return
        awaitingInternalReturnDisplayId = -1
        val intent = Intent(this, PassengerDisplayActivity::class.java).apply {
            addFlags(
                Intent.FLAG_ACTIVITY_NEW_TASK or
                    Intent.FLAG_ACTIVITY_SINGLE_TOP or
                    Intent.FLAG_ACTIVITY_CLEAR_TOP,
            )
        }
        val options = ActivityOptions.makeBasic()
            .setLaunchDisplayId(displayId)
            .toBundle()
        runCatching { startActivity(intent, options) }
            .onFailure { Log.w(TAG, "bring passenger screen to front failed, displayId=$displayId", it) }
    }

    // ---------------------------------------------------------------------
    // 显示器移除 / 沉浸式
    // ---------------------------------------------------------------------

    private fun registerDisplayRemovalListener() {
        if (displayListener != null) return
        val manager = getSystemService(DisplayManager::class.java) ?: return
        val listener = object : DisplayManager.DisplayListener {
            override fun onDisplayAdded(displayId: Int) = Unit
            override fun onDisplayChanged(displayId: Int) = Unit
            override fun onDisplayRemoved(displayId: Int) {
                if (displayId != observedDisplayId || displayId == Display.DEFAULT_DISPLAY) return
                Log.i(TAG, "display $displayId removed, finishing passenger screen")
                awaitingInternalReturnDisplayId = -1
                PassengerDisplayRegistry.release(displayId)
                if (!isFinishing && !isDestroyed) finishAndRemoveTask()
            }
        }
        runCatching { manager.registerDisplayListener(listener, Handler(Looper.getMainLooper())) }
            .onSuccess { displayListener = listener }
            .onFailure { Log.w(TAG, "注册副屏移除监听失败", it) }
    }

    private fun unregisterDisplayRemovalListener() {
        val listener = displayListener ?: return
        displayListener = null
        runCatching {
            getSystemService(DisplayManager::class.java)?.unregisterDisplayListener(listener)
        }
    }

    private fun currentDisplayId(): Int = display?.displayId ?: Display.DEFAULT_DISPLAY

    private fun enableImmersiveMode() {
        WindowCompat.setDecorFitsSystemWindows(window, false)
        WindowInsetsControllerCompat(window, window.decorView).apply {
            hide(WindowInsetsCompat.Type.systemBars())
            systemBarsBehavior =
                WindowInsetsControllerCompat.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
        }
    }

    private companion object {
        const val TAG = "PassengerDisplay"
    }
}
