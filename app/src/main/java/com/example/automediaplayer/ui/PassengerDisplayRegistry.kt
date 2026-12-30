package com.example.automediaplayer.ui

/**
 * v0.9.7 · 副驾屏占用登记表。
 *
 * 车机的第二块屏幕既可能被本应用的 [PassengerPresentation] 占用，也可能被用户
 * 或系统拉起一个完整的 [MainActivity]。两者同时存在时 Presentation 会盖住主界面，
 * 因此需要一个进程内的占用登记：
 *
 * - 副屏上的 Activity 在 `onStart` [occupy]、退出时 [release]；
 * - 默认屏投放前用 [isOccupied] 判断，被占用时跳过（并 dismiss 残留窗口）；
 * - 副屏退出后通过 [addListener] 通知默认屏延迟恢复投放。
 *
 * 刻意不依赖 Android 类型（默认屏 id 以常量表达），便于纯 JVM 单测。
 * 所有方法线程安全；监听回调在锁外触发，回调里可以安全地再次调用本对象。
 */
object PassengerDisplayRegistry {

    /** 与 `android.view.Display.DEFAULT_DISPLAY` 相同；默认屏（驾驶员）永不登记。 */
    const val DEFAULT_DISPLAY_ID: Int = 0

    private val lock = Any()
    private val occupiedDisplays = LinkedHashSet<Int>()
    private val listeners = ArrayList<(Int, Boolean) -> Unit>()

    /**
     * 登记某块屏幕已被本应用的完整界面占用。
     *
     * @return true 表示本次调用产生了状态变化；默认屏或重复登记返回 false。
     */
    fun occupy(displayId: Int): Boolean = change(displayId, occupied = true)

    /**
     * 释放某块屏幕。
     *
     * @return true 表示本次调用产生了状态变化；默认屏或未登记返回 false。
     */
    fun release(displayId: Int): Boolean = change(displayId, occupied = false)

    fun isOccupied(displayId: Int): Boolean = synchronized(lock) {
        displayId != DEFAULT_DISPLAY_ID && occupiedDisplays.contains(displayId)
    }

    /** 当前被占用的屏幕快照（默认屏永不出现）。 */
    fun occupiedDisplayIds(): Set<Int> = synchronized(lock) { occupiedDisplays.toSet() }

    /**
     * 注册占用变化回调：`(displayId, occupied)`。
     *
     * 同一实例重复注册会被忽略，保证宿主 onStart 多次调用不会重复回调。
     */
    fun addListener(listener: (Int, Boolean) -> Unit) {
        synchronized(lock) {
            if (listeners.any { it === listener }) return
            listeners += listener
        }
    }

    fun removeListener(listener: (Int, Boolean) -> Unit) {
        synchronized(lock) { listeners.removeAll { it === listener } }
    }

    /** 仅供测试复位；运行期不调用。 */
    fun reset() {
        synchronized(lock) {
            occupiedDisplays.clear()
            listeners.clear()
        }
    }

    private fun change(displayId: Int, occupied: Boolean): Boolean {
        if (displayId == DEFAULT_DISPLAY_ID) return false
        val changed: Boolean
        val snapshot: List<(Int, Boolean) -> Unit>
        synchronized(lock) {
            changed = if (occupied) {
                occupiedDisplays.add(displayId)
            } else {
                occupiedDisplays.remove(displayId)
            }
            if (!changed) return false
            // 复制后遍历：回调里增删监听不会触发 ConcurrentModificationException。
            snapshot = ArrayList(listeners)
        }
        snapshot.forEach { listener -> runCatching { listener(displayId, occupied) } }
        return true
    }
}
