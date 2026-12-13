package pl.safegps.app

import android.app.Application
import org.junit.Assert.*
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [28], manifest = Config.NONE, application = Application::class)
class SmsRegressionTest {
    private lateinit var store: PairStore
    private lateinit var p: PairStore.Pair
    private val now = PairProtocol.now()
    private val payload = "52.123456,21.123456,8,2,70"

    @Before fun init() {
        store = PairStore(RuntimeEnvironment.getApplication())
        store.prefs.edit().clear().commit()
        p = PairStore.Pair(PairProtocol.randomHex(12), PairProtocol.randomHex(32), "VIEW",
            "+48500100200", "Test", outstanding = PairProtocol.randomHex(12), requested = now)
        assertTrue(store.save(p))
    }

    private fun packet(kind: String, value: String = payload, nonce: String = p.outstanding) =
        PairProtocol.packet(kind, p.id, nonce, now, value, p.key)

    @Test fun normalHistoryResponseUpdatesLatestAndHistoryOnce() {
        val wire = packet("LOH")
        val parsed = PairProtocol.parse(wire.encode(), now)!!
        assertTrue(PairProtocol.verify(parsed, p.key))
        assertTrue(store.saveResponse(p, parsed, SmsChannel.NORMAL, now))
        assertEquals(payload, store.get(p.id)!!.result)
        assertEquals(now, store.get(p.id)!!.resultTime)
        assertEquals("", store.get(p.id)!!.outstanding)
        assertEquals(1, store.locations(p.id).size)
        assertEquals(now - 2, store.locations(p.id).single().measured)
        assertFalse(store.saveResponse(p, parsed, SmsChannel.NORMAL, now))
        assertEquals(1, store.locations(p.id).size)
    }

    @Test fun legacyResponseUpdatesLatestWithoutHistory() {
        assertTrue(store.saveResponse(p, packet("LOC"), SmsChannel.NORMAL, now))
        assertEquals(payload, store.get(p.id)!!.result)
        assertTrue(store.locations(p.id).isEmpty())
    }

    @Test fun errorKeepsLastKnownPositionButReportsFailure() {
        store.save(p.copy(result = payload, resultTime = now - 2400))
        assertTrue(store.saveResponse(p, packet("ERR", "NO_FIX"), SmsChannel.NORMAL, now))
        val current = store.get(p.id)!!
        assertEquals(now - 2400, current.resultTime)
        assertTrue(current.event.contains("GPS nie ustalił"))
        assertTrue(store.locations(p.id).isEmpty())
    }

    @Test fun wrongNonceCannotChangeState() {
        assertFalse(store.saveResponse(p, packet("LOH", nonce = PairProtocol.randomHex(12)), SmsChannel.NORMAL, now))
        assertEquals(p.outstanding, store.get(p.id)!!.outstanding)
        assertTrue(store.locations(p.id).isEmpty())
    }

    @Test fun dataCodecRoundTripAndAuthenticatedHistory() {
        val wire = packet("LOH")
        val parsed = DataSmsCodec.decode(DataSmsCodec.encode(wire)!!, now)!!
        assertEquals(wire, parsed)
        assertTrue(PairProtocol.verify(parsed, p.key))
        assertTrue(store.saveResponse(p, parsed, SmsChannel.DATA, now))
        assertEquals(1, store.locations(p.id).size)
    }

    @Test fun fallbackOnlyForCurrentAutoRequestAndOnce() {
        val armed = p.copy(autoFallbackFor = p.outstanding)
        assertFalse(SmsFallback.due(armed, SmsMode.AUTO, p.outstanding, now+89))
        assertTrue(SmsFallback.due(armed, SmsMode.AUTO, p.outstanding, now+90))
        assertFalse(SmsFallback.due(armed, SmsMode.DATA, p.outstanding, now+90))
        assertFalse(SmsFallback.due(armed, SmsMode.NORMAL, p.outstanding, now+90))
        assertFalse(SmsFallback.due(armed.copy(fallbackSentFor = p.outstanding), SmsMode.AUTO, p.outstanding, now+90))
        assertFalse(SmsFallback.due(armed.copy(outstanding = ""), SmsMode.AUTO, p.outstanding, now+90))
        assertFalse(SmsFallback.due(armed, SmsMode.AUTO, p.outstanding, now+301))
    }

    @Test fun removePairErasesHistory() {
        assertTrue(store.saveResponse(p, packet("LOH"), SmsChannel.NORMAL, now))
        assertTrue(store.remove(p.id))
        assertTrue(store.locations(p.id).isEmpty())
        assertFalse(store.prefs.contains("locations_${p.id}"))
    }
}
