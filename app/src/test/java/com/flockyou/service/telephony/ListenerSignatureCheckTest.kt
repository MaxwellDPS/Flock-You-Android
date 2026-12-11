package com.flockyou.service.telephony

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class ListenerSignatureCheckTest {

    interface Expected { fun onThingChanged(value: String) }
    interface Renamed { fun onThingUpdated(value: String) }
    interface OtherParameter { fun onThingChanged(value: Int) }
    interface NoMethods

    open class Callback : Expected {
        override fun onThingChanged(value: String) {}
    }

    abstract class AbstractCallback : Expected

    @Test
    fun `matching interface reports nothing missing`() {
        assertTrue(ListenerSignatureCheck.unimplemented(Callback::class.java, listOf(Expected::class.java)).isEmpty())
    }

    @Test
    fun `renamed platform method is reported`() {
        val missing = ListenerSignatureCheck.unimplemented(Callback::class.java, listOf(Renamed::class.java))
        assertEquals(1, missing.size)
        assertTrue(missing[0], missing[0].endsWith("Renamed#onThingUpdated(String)"))
    }

    @Test
    fun `same name with another parameter type is reported`() {
        val missing = ListenerSignatureCheck.unimplemented(Callback::class.java, listOf(OtherParameter::class.java))
        assertEquals(1, missing.size)
    }

    @Test
    fun `abstract inherited method does not count as implemented`() {
        val missing = ListenerSignatureCheck.unimplemented(AbstractCallback::class.java, listOf(Expected::class.java))
        assertEquals(1, missing.size)
    }

    @Test
    fun `interface with no visible methods cannot be checked and reports nothing`() {
        assertTrue(ListenerSignatureCheck.unimplemented(Callback::class.java, listOf(NoMethods::class.java)).isEmpty())
    }

    @Test
    fun `only the mismatching interface of several is reported`() {
        val missing = ListenerSignatureCheck.unimplemented(
            Callback::class.java, listOf(Expected::class.java, Renamed::class.java, NoMethods::class.java)
        )
        assertEquals(1, missing.size)
    }

    @Test
    fun `the shipped callback implements its own compile-time stubs`() {
        val callback = Class.forName("com.flockyou.service.telephony.OemSecurityCallback")
        val stubs = listOf(
            "android.telephony.TelephonyCallback\$SecurityAlgorithmsListener",
            "android.telephony.TelephonyCallback\$SecurityAlgorithmUpdateListener",
            "android.telephony.TelephonyCallback\$CellularIdentifierDisclosedListener"
        ).map { Class.forName(it) }
        assertEquals(emptyList<String>(), ListenerSignatureCheck.unimplemented(callback, stubs))
    }
}
