package com.example.automediaplayer.ui

import android.content.Intent
import android.graphics.Typeface
import android.os.Build
import android.os.Bundle
import android.provider.MediaStore
import android.provider.Settings
import android.util.Log
import android.view.Display
import android.view.View
import android.view.WindowManager
import android.widget.ImageView
import android.widget.SeekBar
import android.widget.TextView
import android.widget.Toast
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity
import androidx.appcompat.app.AppCompatDelegate
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowInsetsControllerCompat
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.lifecycleScope
import androidx.lifecycle.repeatOnLifecycle
import com.example.automediaplayer.R
import com.example.automediaplayer.databinding.ActivitySettingsBinding
import com.example.automediaplayer.innovation.InnovationSettings
import com.example.automediaplayer.playback.AudioTuner
import com.example.automediaplayer.playback.EqConfig
import com.example.automediaplayer.playback.EqPreset
import com.example.automediaplayer.playback.EqSettings
import com.example.automediaplayer.safety.DriveMode
import com.example.automediaplayer.safety.DriveSafetyController
import kotlinx.coroutines.launch

/**
 * 设置页（v0.7.0 INN）：外观 / 创新功能开关 / 均衡器 / 关于。
 *
 * 主题写入 `ui_settings.ui_theme_mode` 后由 AppCompat 重建界面；
 * 创新开关（`inn_*`）由可视化 / 副驾歌姬读取；
 * 均衡器写 `audio_settings.eq_*`，播放服务监听这些键并实时下发到当前 MediaPlayer。
 */
class SettingsActivity : AppCompatActivity() {

    private lateinit var binding: ActivitySettingsBinding

    private var currentPreset = EqPreset.OFF
    /** 设备是否支持系统均衡器；不支持时禁用整组控件并给出提示。 */
    private var eqSupported = true

    /** v0.9.0 安全：行驶中设置页不可用，提示只弹一次。 */
    private var driveBlockToastShown = false

    /** v0.9.4：左侧导航的 5 个分类；顺序即导航顺序，prefValue 落盘到 ui_settings。 */
    private enum class SettingsCategory(val prefValue: String) {
        APPEARANCE("appearance"),
        AUDIO("audio"),
        LANGUAGE("language"),
        INNOVATION("innovation"),
        ABOUT("about"),
        ;

        companion object {
            fun fromPref(raw: String?): SettingsCategory =
                entries.firstOrNull { it.prefValue == raw } ?: APPEARANCE
        }
    }

    private val categoryEntries: List<Triple<SettingsCategory, TextView, View>> by lazy {
        listOf(
            Triple(SettingsCategory.APPEARANCE, binding.navAppearance, binding.pageAppearance),
            Triple(SettingsCategory.AUDIO, binding.navAudio, binding.pageAudio),
            Triple(SettingsCategory.LANGUAGE, binding.navLanguage, binding.pageLanguage),
            Triple(SettingsCategory.INNOVATION, binding.navInnovation, binding.pageInnovation),
            Triple(SettingsCategory.ABOUT, binding.navAbout, binding.pageAbout),
        )
    }

    private val themeRows: List<Triple<ThemeMode, View, ImageView>> by lazy {
        listOf(
            Triple(ThemeMode.LIGHT, binding.rowThemeLight, binding.checkThemeLight),
            Triple(ThemeMode.DARK, binding.rowThemeDark, binding.checkThemeDark),
            Triple(ThemeMode.SYSTEM, binding.rowThemeSystem, binding.checkThemeSystem),
        )
    }

    private val languageRows: List<Triple<AppLanguage, View, ImageView>> by lazy {
        listOf(
            Triple(AppLanguage.SYSTEM, binding.rowLanguageSystem, binding.checkLanguageSystem),
            Triple(AppLanguage.CHINESE, binding.rowLanguageZh, binding.checkLanguageZh),
            Triple(AppLanguage.ENGLISH, binding.rowLanguageEn, binding.checkLanguageEn),
        )
    }

    private val presetChips: List<Pair<EqPreset, TextView>> by lazy {
        listOf(
            EqPreset.OFF to binding.chipEqOff,
            EqPreset.POP to binding.chipEqPop,
            EqPreset.ROCK to binding.chipEqRock,
            EqPreset.VOCAL to binding.chipEqVocal,
            EqPreset.BASS_BOOST to binding.chipEqBass,
        )
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        // 主题必须早于 super.onCreate，避免首帧使用旧配色。
        ThemeSettings.apply(this)
        super.onCreate(savedInstanceState)
        binding = ActivitySettingsBinding.inflate(layoutInflater)
        setContentView(binding.root)

        val displayId = currentDisplayId()
        Log.i(
            TAG,
            "SettingsActivity onCreate displayId=$displayId " +
                "passenger=${displayId != Display.DEFAULT_DISPLAY}",
        )

        enableImmersiveMode()
        setupTopBar()
        setupCategoryNav()
        setupResetAll()
        setupThemeRows()
        setupLanguageRows()
        setupInnovationSwitches()
        setupEqualizer()
        setupBluetoothEntry()
        renderThemeSelection()
        renderLanguageSelection()
        renderAbout()
        renderEq(AudioTuner.isSupported() ?: AudioTuner.probeSupport(this))
        observeDriveSafety()
    }

    /**
     * v0.9.0 安全：订阅车速状态；行驶中直接关闭设置页。
     *
     * v0.9.4：副驾屏豁免——设置页落在非默认 display 时，行驶中也不关闭，
     * 由副驾乘客操作；主屏行为保持不变。
     */
    private fun observeDriveSafety() {
        if (isOnPassengerDisplay()) {
            Log.i(TAG, "drive-safety: secondary display, skip finishForDriving")
            return
        }
        lifecycleScope.launch {
            repeatOnLifecycle(Lifecycle.State.STARTED) {
                DriveSafetyController.state.collect { state ->
                    if (state.mode == DriveMode.DRIVING) finishForDriving()
                }
            }
        }
    }

    private fun currentDisplayId(): Int = display?.displayId ?: Display.DEFAULT_DISPLAY

    private fun isOnPassengerDisplay(): Boolean = currentDisplayId() != Display.DEFAULT_DISPLAY

    private fun finishForDriving() {
        if (isFinishing || isDestroyed) return
        if (!driveBlockToastShown) {
            driveBlockToastShown = true
            Toast.makeText(this, R.string.drive_settings_blocked, Toast.LENGTH_SHORT).show()
        }
        finish()
    }

    override fun onDestroy() {
        if (isOnPassengerDisplay() && isFinishing && !isChangingConfigurations) {
            Log.i(TAG, "SettingsActivity onDestroy, displayId=${currentDisplayId()} -> restore passenger")
            PassengerChildReturn.notifyChildFinished(currentDisplayId())
        }
        super.onDestroy()
    }

    override fun onStart() {
        super.onStart()
        DriveSafetyController.start(this)
    }

    override fun onStop() {
        super.onStop()
        DriveSafetyController.stop(this)
    }

    override fun onResume() {
        super.onResume()
        renderThemeSelection()
        renderLanguageSelection()
        renderAbout()
        // 回到设置页时同步创新功能开关状态（id 沿用旧名，行为已切到副驾歌姬）。
        binding.switchVisualizer.isChecked = InnovationSettings.isVisualizerEnabled(this)
        binding.switchPet.isChecked = InnovationSettings.isMascotEnabled(this)
    }

    // ---------------------------------------------------------------------
    // Top bar
    // ---------------------------------------------------------------------

    private fun setupTopBar() {
        binding.btnBack.setOnClickListener { finish() }
    }

    // ---------------------------------------------------------------------
    // v0.9.4 · 左侧分类导航 + 恢复默认设置
    // ---------------------------------------------------------------------

    private fun setupCategoryNav() {
        categoryEntries.forEach { (category, nav, _) ->
            nav.setOnClickListener { showCategory(category) }
        }
        // 记住上次停留的分类，下次进入直接恢复；非法值回落到外观页。
        showCategory(SettingsCategory.fromPref(readLastCategory()))
    }

    private fun showCategory(category: SettingsCategory) {
        categoryEntries.forEach { (entry, nav, page) ->
            val selected = entry == category
            nav.isSelected = selected
            page.visibility = if (selected) View.VISIBLE else View.GONE
            nav.setTextColor(getColor(if (selected) R.color.accent else R.color.text_secondary))
            nav.setTypeface(
                nav.typeface,
                if (selected) Typeface.BOLD else Typeface.NORMAL,
            )
        }
        writeLastCategory(category.prefValue)
    }

    private fun uiPrefs() = applicationContext.getSharedPreferences(
        ThemeSettings.PREFS_NAME,
        MODE_PRIVATE,
    )

    private fun readLastCategory(): String? =
        runCatching { uiPrefs().getString(KEY_LAST_CATEGORY, null) }.getOrNull()

    private fun writeLastCategory(value: String) {
        uiPrefs().edit().putString(KEY_LAST_CATEGORY, value).apply()
    }

    private fun setupResetAll() {
        binding.btnResetAllSettings.setOnClickListener { confirmResetAll() }
    }

    private fun confirmResetAll() {
        AlertDialog.Builder(this)
            .setTitle(R.string.settings_reset_all_confirm_title)
            .setMessage(R.string.settings_reset_all_confirm_message)
            .setNegativeButton(R.string.settings_theme_cancel, null)
            .setPositiveButton(R.string.settings_reset_all) { _, _ -> resetAllSettings() }
            .show()
    }

    /**
     * 只重置四类偏好：主题 / 语言 / 均衡器 / 创新开关。
     * 播放队列与进度在 `playback_state` 中，完全不动。
     */
    private fun resetAllSettings() {
        ThemeSettings.reset(this)
        AppLanguageSettings.reset()
        EqSettings.reset(this)
        InnovationSettings.reset(this)
        // 主题 store 清空后必须重新下发默认夜间模式，否则 recreate 仍用旧 uiMode。
        ThemeSettings.apply(this)
        Toast.makeText(this, R.string.settings_reset_all_done, Toast.LENGTH_SHORT).show()
        recreate()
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

    // ---------------------------------------------------------------------
    // Appearance
    // ---------------------------------------------------------------------

    private fun setupThemeRows() {
        themeRows.forEach { (mode, row, _) ->
            row.setOnClickListener { applyThemeMode(mode) }
        }
    }

    private fun renderThemeSelection() {
        val current = ThemeSettings.load(this)
        themeRows.forEach { (mode, row, check) ->
            val selected = mode == current
            row.isSelected = selected
            check.visibility = if (selected) View.VISIBLE else View.INVISIBLE
        }
    }

    /** 选中立即生效并持久化；AppCompat 会重建界面，播放由 Service 继续持有。 */
    private fun applyThemeMode(mode: ThemeMode) {
        val current = ThemeSettings.load(this)
        if (current == mode) return
        ThemeSettings.save(this, mode)
        renderThemeSelection()
        AppCompatDelegate.setDefaultNightMode(mode.nightMode)
    }

    private fun themeLabel(mode: ThemeMode): String = getString(
        when (mode) {
            ThemeMode.LIGHT -> R.string.settings_theme_light
            ThemeMode.DARK -> R.string.settings_theme_dark
            ThemeMode.SYSTEM -> R.string.settings_theme_system
        },
    )

    // ---------------------------------------------------------------------
    // Language (AppCompat per-app locales; no ui_settings key)
    // ---------------------------------------------------------------------

    private fun setupLanguageRows() {
        languageRows.forEach { (language, row, _) ->
            row.setOnClickListener { applyLanguage(language) }
        }
    }

    private fun renderLanguageSelection() {
        val current = AppLanguageSettings.current()
        languageRows.forEach { (language, row, check) ->
            val selected = language == current
            row.isSelected = selected
            check.visibility = if (selected) View.VISIBLE else View.INVISIBLE
        }
    }

    /**
     * 选中即交给 AppCompat；locale 列表变化后 AppCompat 会重建当前 Activity，
     * 因此这里不额外调用 recreate()，避免重复重建。
     */
    private fun applyLanguage(language: AppLanguage) {
        if (AppLanguageSettings.current() == language) return
        AppLanguageSettings.set(this, language)
        renderLanguageSelection()
    }

    // ---------------------------------------------------------------------
    // Innovation switches (persist only for now)
    // ---------------------------------------------------------------------

    private fun setupInnovationSwitches() {
        binding.switchVisualizer.isChecked = InnovationSettings.isVisualizerEnabled(this)
        // 视图 id 仍为 switchPet / rowPet（避免大改布局），实际绑定“副驾歌姬”开关。
        binding.switchPet.isChecked = InnovationSettings.isMascotEnabled(this)

        binding.switchVisualizer.setOnCheckedChangeListener { _, checked ->
            InnovationSettings.setVisualizerEnabled(this, checked)
        }
        binding.switchPet.setOnCheckedChangeListener { _, checked ->
            InnovationSettings.setMascotEnabled(this, checked)
        }
        // 整行可点，避免车机上只点得中开关本体。
        binding.rowVisualizer.setOnClickListener {
            binding.switchVisualizer.toggle()
        }
        binding.rowPet.setOnClickListener {
            binding.switchPet.toggle()
        }

        // v0.7.0 INN：预览直接打开全屏可视化；Service 未运行时页面会自行关闭。
        binding.btnVisualizerPreview.setOnClickListener {
            startActivity(Intent(this, VisualizerActivity::class.java))
        }
    }

    // ---------------------------------------------------------------------
    // Audio tuning
    // ---------------------------------------------------------------------

    private fun setupEqualizer() {
        val config = EqSettings.load(this)
        currentPreset = config.preset

        presetChips.forEach { (preset, chip) ->
            chip.setOnClickListener { selectPreset(preset) }
        }

        binding.seekBass.progress = config.bass + SLIDER_OFFSET
        binding.seekTreble.progress = config.treble + SLIDER_OFFSET
        bindSlider(binding.seekBass, binding.textBassValue)
        bindSlider(binding.seekTreble, binding.textTrebleValue)

        binding.btnEqReset.setOnClickListener {
            currentPreset = EqPreset.OFF
            binding.seekBass.progress = EqSettings.SLIDER_DEFAULT + SLIDER_OFFSET
            binding.seekTreble.progress = EqSettings.SLIDER_DEFAULT + SLIDER_OFFSET
            persistEq()
            renderPresetState()
            Toast.makeText(this, R.string.settings_eq_reset_done, Toast.LENGTH_SHORT).show()
        }
    }

    private fun bindSlider(seekBar: SeekBar, valueLabel: TextView) {
        seekBar.setOnSeekBarChangeListener(
            object : SeekBar.OnSeekBarChangeListener {
                override fun onProgressChanged(seekBar: SeekBar?, progress: Int, fromUser: Boolean) {
                    valueLabel.text =
                        getString(R.string.settings_eq_value_format, progress - SLIDER_OFFSET)
                }

                override fun onStartTrackingTouch(seekBar: SeekBar?) = Unit

                override fun onStopTrackingTouch(seekBar: SeekBar?) {
                    persistEq()
                }
            },
        )
        valueLabel.text = getString(
            R.string.settings_eq_value_format,
            seekBar.progress - SLIDER_OFFSET,
        )
    }

    private fun selectPreset(preset: EqPreset) {
        // 设备不支持时也照常保存与高亮：至少让用户看到点击有反应，
        // 再由 Toast / 状态文案说明“仅保存、不会生效”。
        currentPreset = preset
        persistEq()
        renderPresetState()

        val label = getString(presetLabelRes(preset))
        if (eqSupported) {
            binding.textEqStatus.text = getString(R.string.settings_eq_status_saved)
            binding.textEqStatus.setTextColor(getColor(R.color.text_tertiary))
            Toast.makeText(
                this,
                getString(R.string.settings_eq_applied_toast, label),
                Toast.LENGTH_SHORT,
            ).show()
        } else {
            binding.textEqStatus.text = getString(R.string.settings_eq_status_saved_unsupported)
            binding.textEqStatus.setTextColor(getColor(R.color.danger))
            Toast.makeText(this, R.string.settings_eq_unsupported_toast, Toast.LENGTH_SHORT).show()
        }
    }

    private fun persistEq() {
        EqSettings.save(
            this,
            EqConfig(
                preset = currentPreset,
                bass = bassValue(),
                treble = trebleValue(),
            ),
        )
    }

    private fun bassValue(): Int = binding.seekBass.progress - SLIDER_OFFSET

    private fun trebleValue(): Int = binding.seekTreble.progress - SLIDER_OFFSET

    private fun renderEq(supported: Boolean) {
        eqSupported = supported
        binding.textEqStatus.text = getString(
            if (supported) R.string.settings_eq_status_ok
            else R.string.settings_eq_status_unsupported,
        )
        binding.textEqStatus.setTextColor(
            getColor(if (supported) R.color.text_tertiary else R.color.danger),
        )
        // 不支持时滑杆 / 复位禁用，但预设 chip 保持可点：点击仍会保存并给出说明，
        // 绝不出现“点了完全没反应”的静默失败。
        presetChips.forEach { (_, chip) ->
            chip.alpha = 1f
            chip.isClickable = true
        }
        binding.seekBass.isEnabled = supported
        binding.seekTreble.isEnabled = supported
        binding.btnEqReset.isEnabled = supported
        val disabledAlpha = if (supported) 1f else DISABLED_ALPHA
        binding.btnEqReset.alpha = disabledAlpha
        binding.seekBass.alpha = disabledAlpha
        binding.seekTreble.alpha = disabledAlpha
        binding.textBassValue.alpha = disabledAlpha
        binding.textTrebleValue.alpha = disabledAlpha
        renderPresetState()
    }

    private fun renderPresetState() {
        presetChips.forEach { (preset, chip) ->
            val selected = preset == currentPreset
            chip.isSelected = selected
            // 选中态底色是 chip_selected_fill（红），文字必须用白色；
            // 未选中用正文色，避免浅底深字以外出现低对比组合。
            chip.setTextColor(
                getColor(if (selected) R.color.text_on_accent else R.color.text_primary),
            )
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
                chip.stateDescription = getString(
                    if (selected) R.string.settings_eq_state_selected
                    else R.string.settings_eq_state_unselected,
                )
            }
        }
        binding.textEqPreset.text =
            getString(R.string.settings_eq_current_format, getString(presetLabelRes(currentPreset)))
    }

    private fun presetLabelRes(preset: EqPreset): Int = when (preset) {
        EqPreset.OFF -> R.string.eq_preset_off
        EqPreset.POP -> R.string.eq_preset_pop
        EqPreset.ROCK -> R.string.eq_preset_rock
        EqPreset.VOCAL -> R.string.eq_preset_vocal
        EqPreset.BASS_BOOST -> R.string.eq_preset_bass
    }

    // ---------------------------------------------------------------------
    // Bluetooth (system entry only, no in-app A2DP)
    // ---------------------------------------------------------------------

    /**
     * 只做系统设置入口：配对与输出路由交给系统，App 内不做 A2DP 接收。
     * 设备没有蓝牙设置页（模拟器 / 精简 ROM）时给 Toast，不崩溃。
     */
    private fun setupBluetoothEntry() {
        binding.rowBluetooth.setOnClickListener {
            val intent = Intent(Settings.ACTION_BLUETOOTH_SETTINGS)
            val target = runCatching { intent.resolveActivity(packageManager) }.getOrNull()
            if (target == null) {
                toastBluetoothUnavailable()
                return@setOnClickListener
            }
            runCatching { startActivity(intent) }.onFailure { toastBluetoothUnavailable() }
        }
    }

    private fun toastBluetoothUnavailable() {
        Toast.makeText(this, R.string.settings_bluetooth_open_failed, Toast.LENGTH_SHORT).show()
    }

    // ---------------------------------------------------------------------
    // About
    // ---------------------------------------------------------------------

    private fun renderAbout() {
        val theme = ThemeSettings.load(this)
        binding.textAboutTheme.text =
            getString(R.string.settings_about_theme_format, themeLabel(theme))
        binding.textAboutDevice.text = getString(
            R.string.settings_about_device_format,
            "${Build.MANUFACTURER} ${Build.MODEL}".trim(),
            Build.VERSION.RELEASE ?: "",
        )
        binding.textAboutStorage.text =
            getString(R.string.settings_about_storage_format, countSongs())
    }

    private fun countSongs(): Int = runCatching {
        contentResolver.query(
            MediaStore.Audio.Media.EXTERNAL_CONTENT_URI,
            arrayOf(MediaStore.Audio.Media._ID),
            null,
            null,
            null,
        )?.use { it.count } ?: 0
    }.getOrDefault(0)

    private companion object {
        const val TAG = "SettingsActivity"
        /** v0.9.4：设置页最后停留的分类（存 `ui_settings`，与主题共用 prefs 文件）。 */
        const val KEY_LAST_CATEGORY = "settings_last_category"
        /** SeekBar 从 0 开始：0..20 对应 -10..+10。 */
        const val SLIDER_OFFSET = -EqSettings.SLIDER_MIN
        const val DISABLED_ALPHA = 0.45f
    }
}