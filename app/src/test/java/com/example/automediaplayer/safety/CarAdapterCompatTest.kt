package com.example.automediaplayer.safety

import android.os.IBinder
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class CarAdapterCompatTest {

    private class FakeCar

    private class FakeStubMissing

    private class FakeStubOk {
        companion object {
            @JvmStatic
            fun asInterface(binder: IBinder?): Any = binder ?: Any()
        }
    }

    private fun loader(vararg pairs: Pair<String, Class<*>>): (String) -> Class<*>? {
        val map = pairs.toMap()
        return { name -> map[name] }
    }

    @Test
    fun supported_whenCarAndStubWithAsInterfaceExist() {
        val load = loader(
            "android.car.Car" to FakeCar::class.java,
            "android.car.hardware.property.ICarProperty\$Stub" to FakeStubOk::class.java,
        )
        assertTrue(CarAdapterCompat.isSupported(load))
    }

    @Test
    fun unsupported_whenStubLacksAsInterface() {
        val load = loader(
            "android.car.Car" to FakeCar::class.java,
            "android.car.hardware.property.ICarProperty\$Stub" to FakeStubMissing::class.java,
        )
        assertFalse(CarAdapterCompat.isSupported(load))
    }

    @Test
    fun unsupported_whenCarClassMissing() {
        val load = loader(
            "android.car.hardware.property.ICarProperty\$Stub" to FakeStubOk::class.java,
        )
        assertFalse(CarAdapterCompat.isSupported(load))
    }

    @Test
    fun unsupported_whenStubClassMissingOrLoaderThrows() {
        assertFalse(
            CarAdapterCompat.isSupported(
                loader("android.car.Car" to FakeCar::class.java),
            ),
        )
        assertFalse(CarAdapterCompat.isSupported { null })
    }
}
