package com.example.automediaplayer.safety

import android.os.IBinder

/**
 * v0.9.9 · 真车兼容探测。
 *
 * 第三方车控 `caradapter.jar` 基于较新的 android.car 编译；真车（Android 12 / API 32）的
 * `/system/framework/android.car.jar` 中 `ICarProperty$Stub` 没有 `asInterface(IBinder)`。
 * 一旦调用 `CarAdapterManager`，jar 会在主线程 binder 回调里抛 `NoSuchMethodError`，
 * 这是 Error，外层的 runCatching 捕不到，进程直接崩溃。
 *
 * 所以在触碰该 SDK 之前先做一次反射探测：缺 `ICarProperty$Stub.asInterface` 就判定不兼容，
 * 完全跳过车控，只用 GPS 兜底，绝不伪造车速。
 */
object CarAdapterCompat {

    private const val CAR_CLASS = "android.car.Car"
    private const val ICAR_PROPERTY_STUB = "android.car.hardware.property.ICarProperty\$Stub"

    fun isSupported(): Boolean = isSupported { name ->
        runCatching { Class.forName(name) }.getOrNull()
    }

    fun isSupported(loadClass: (String) -> Class<*>?): Boolean {
        val car = loadClass(CAR_CLASS) ?: return false
        val stub = loadClass(ICAR_PROPERTY_STUB) ?: return false
        return runCatching {
            car
            stub.getMethod("asInterface", IBinder::class.java)
        }.isSuccess
    }
}
