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
        assertTrue(store.saveResponse(p, parsed, now))
        assertEquals(payload, store.get(p.id)!!.result)
        assertEquals(now, store.get(p.id)!!.resultTime)
        assertEquals("", store.get(p.id)!!.outstanding)
        assertEquals(1, store.locations(p.id).size)
        assertEquals(now - 2, store.locations(p.id).single().measured)
        assertFalse(store.saveResponse(p, parsed, now))
        assertEquals(1, store.locations(p.id).size)
    }

    @Test fun legacyResponseUpdatesLatestWithoutHistory() {
        assertTrue(store.saveResponse(p, packet("LOC"), now))
        assertEquals(payload, store.get(p.id)!!.result)
        assertTrue(store.locations(p.id).isEmpty())
    }

    @Test fun errorKeepsLastKnownPositionButReportsFailure() {
        store.save(p.copy(result = payload, resultTime = now - 2400))
        assertTrue(store.saveResponse(p, packet("ERR", "NO_FIX"), now))
        val current = store.get(p.id)!!
        assertEquals(now - 2400, current.resultTime)
        assertTrue(current.event.contains("GPS nie ustalił"))
        assertTrue(store.locations(p.id).isEmpty())
    }

    @Test fun wrongNonceCannotChangeState() {
        assertFalse(store.saveResponse(p, packet("LOH", nonce = PairProtocol.randomHex(12)), now))
        assertEquals(p.outstanding, store.get(p.id)!!.outstanding)
        assertTrue(store.locations(p.id).isEmpty())
    }

    @Test fun originalTextProtocolAndSignatureRemainCompatible() {
        val request = packet("GPS", "-")
        assertEquals(request, PairProtocol.parse(request.encode(), now))
        assertTrue(PairProtocol.verify(request, p.key))
        assertFalse(PairProtocol.verify(request.copy(payload = "bad"), p.key))
        assertNull(PairProtocol.parse(request.encode(), now + 301))
        assertTrue(PairProtocol.allows("SHARE", "GPS"))
        assertFalse(PairProtocol.allows("VIEW", "GPS"))
    }

    @Test fun historyRequiresExplicitlyAuthorizedResponse() {
        val normal = packet("LOC")
        val history = packet("LOH")
        assertTrue(PairProtocol.verify(normal, p.key))
        assertFalse(PairProtocol.verify(normal.copy(kind = "LOH"), p.key))
        assertTrue(PairProtocol.verify(history, p.key))
        assertFalse(PairProtocol.allows("SHARE", "LOH"))
    }

    @Test fun removePairErasesHistory() {
        assertTrue(store.saveResponse(p, packet("LOH"), now))
        assertTrue(store.remove(p.id))
        assertTrue(store.locations(p.id).isEmpty())
        assertFalse(store.prefs.contains("locations_${p.id}"))
    }
    @Test fun approximateLocationIsUsableAndNotAnEarlyExit() {
        val approximate = LocationSelection.Candidate(3_000, 850f)
        assertTrue(LocationSelection.valid(approximate))
        assertFalse(LocationSelection.goodEnough(approximate))
        assertTrue(LocationSelection.prefer(approximate, null))
        assertTrue(LocationSelection.prefer(approximate, LocationSelection.Candidate(200_000, 5f)))
        assertTrue(LocationSelection.prefer(LocationSelection.Candidate(1_000, 39f), approximate))
        assertTrue(LocationSelection.goodEnough(LocationSelection.Candidate(1_000, 39f)))
        assertFalse(LocationSelection.valid(LocationSelection.Candidate(901_000, 1f)))
        assertFalse(LocationSelection.goodEnough(LocationSelection.Candidate(1_000, null)))
    }

    @Test fun approximateResponseIsSavedWithActualAccuracy() {
        val wire = packet("LOH", "52.123456,21.123456,850,3,70")
        assertTrue(store.saveResponse(p, wire, now))
        assertEquals(850, store.locations(p.id).single().fix.accuracy)
        assertTrue(store.get(p.id)!!.event.contains("przybliżoną"))
    }
    @Test fun measurementDiagnosticsDistinguishesActiveAndInterrupted() {
        val running = MeasurementDiagnostics.Snapshot(1000L, 0L, "RUNNING", true)
        assertEquals("RUNNING", MeasurementDiagnostics.status(running, true, 2000L))
        assertEquals("OVERDUE", MeasurementDiagnostics.status(running, true, 62000L))
        assertEquals("INTERRUPTED", MeasurementDiagnostics.status(running.copy(sameProcess = false), false, 2000L))
        assertEquals("INTERRUPTED", MeasurementDiagnostics.status(running, false, 2000L))
        assertEquals("RESPONSE_SUBMITTED", MeasurementDiagnostics.status(running.copy(state = "RESPONSE_SUBMITTED", finished = 2000L), false, 3000L))
    }

    @Test fun systemReportIncludesProblemsAndAllSections() {
        val ok = SystemDiagnostics.Check("SMS", SystemDiagnostics.Level.OK, "dostępne")
        val bad = SystemDiagnostics.Check("GPS", SystemDiagnostics.Level.PROBLEM, "brak uprawnienia")
        val report = SystemDiagnostics.Report("SafeGPS", listOf(ok, bad), listOf("pomiar"), listOf("proces"), listOf("zdarzenie"))
        assertEquals(listOf(bad), report.problems)
        for (part in listOf("SMS", "GPS", "pomiar", "proces", "zdarzenie", "PROBLEMY")) assertTrue(report.asText().contains(part))
    }

    // Synthetic 3GPP SMS-DELIVER. No live SMS, SIM or personal data.
    private fun deliverPdu(body: String): ByteArray {
        require(body.length <= 160)
        require(body.all { it in ' '..'z' && it !in listOf('@', '$', '[', ']', '\\', '^', '`', '_') })
        val packed = ByteArray((body.length * 7 + 7) / 8)
        body.forEachIndexed { index, char ->
            val bit = index * 7
            val offset = bit / 8
            val shift = bit % 8
            packed[offset] = (packed[offset].toInt() or (char.code shl shift)).toByte()
            if (shift > 1) packed[offset + 1] = (packed[offset + 1].toInt() or (char.code ushr (8 - shift))).toByte()
        }
        // SMSC length, SMS-DELIVER, originating address +48500100200, PID, DCS,
        // service centre timestamp and user data length (septets).
        val prefix = byteArrayOf(0, 0, 11, 0x91.toByte(), 0x84.toByte(), 0x05, 0x10,
            0x00, 0x02, 0xf0.toByte(), 0, 0, 0x62, 0x21, 0x31, 0x61, 0x00, 0x00, 0x00,
            body.length.toByte())
        return prefix + packed
    }

    private fun incoming(body: String): android.content.Intent =
        android.content.Intent(android.provider.Telephony.Sms.Intents.SMS_RECEIVED_ACTION)
            .putExtra("format", "3gpp").putExtra("pdus", arrayOf(deliverPdu(body)))

    @Test fun receiverProcessesRealTextPduAndStoresHistoryWithoutSendPermission() {
        val app = RuntimeEnvironment.getApplication()
        org.robolectric.Shadows.shadowOf(app).grantPermissions(android.Manifest.permission.RECEIVE_SMS)
        org.robolectric.Shadows.shadowOf(app).denyPermissions(android.Manifest.permission.SEND_SMS)
        val message = packet("LOH").encode()
        val intent = incoming(message)
        val decoded = android.provider.Telephony.Sms.Intents.getMessagesFromIntent(intent)
        assertEquals(p.number, decoded.single().originatingAddress)
        assertEquals(message, decoded.single().messageBody)
        SmsReceiver().onReceive(app, intent)
        assertEquals(payload, store.get(p.id)!!.result)
        assertEquals(1, store.locations(p.id).size)
        assertTrue(store.diagnostics().any { it.contains("RX LOH: zapisano wynik") })
    }

    @Test fun receiverRejectsForgedSmsPduWithoutChangingHistory() {
        val app = RuntimeEnvironment.getApplication()
        org.robolectric.Shadows.shadowOf(app).grantPermissions(android.Manifest.permission.RECEIVE_SMS)
        val forged = packet("LOH").copy(signature = "0".repeat(32))
        SmsReceiver().onReceive(app, incoming(forged.encode()))
        assertEquals(p.outstanding, store.get(p.id)!!.outstanding)
        assertTrue(store.locations(p.id).isEmpty())
        assertTrue(store.diagnostics().any { it.contains("nieprawidłowy podpis") })
    }
    @Test fun smsSendResultDistinguishesSentFromFailure() {
        assertTrue(SmsSendResultReceiver.describe(android.app.Activity.RESULT_OK).contains("nie dostarczenie"))
        assertTrue(SmsSendResultReceiver.describe(android.telephony.SmsManager.RESULT_ERROR_NO_SERVICE).contains("brak usługi"))
        assertTrue(SmsSendResultReceiver.describe(android.telephony.SmsManager.RESULT_ERROR_RADIO_OFF).contains("modem"))
        assertTrue(SmsSendResultReceiver.describe(999).contains("999"))
    }
}
