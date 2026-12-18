package dev.forgesworn.kithmoot.protocol

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.assertThrows
import org.junit.Test

class UpdateManifestTest {

    private val id = "dev.forgesworn.kithmoot"

    private fun manifest(vararg overrides: Pair<String, String?>): ByteArray {
        val fields = linkedMapOf(
            "schemaVersion" to "1",
            "channel" to "\"production\"",
            "applicationId" to "\"$id\"",
            "versionName" to "\"0.7.0\"",
            "versionCode" to "80",
            "apkBytes" to "2000",
            "apkSha256" to "\"${"cd".repeat(32)}\"",
            "downloadFilename" to "\"kithmoot-0.7.0-production.apk\"",
        )
        for ((key, value) in overrides) if (value == null) fields.remove(key) else fields[key] = value
        return fields.entries.joinToString(",\n", "{\n", "\n}\n") { (k, v) -> "  \"$k\": $v" }.encodeToByteArray()
    }

    private fun refused(vararg overrides: Pair<String, String?>) {
        assertThrows(UpdateManifest.MalformedManifest::class.java) { UpdateManifest.androidUpdate(manifest(*overrides), id, 76) }
    }

    @Test
    fun aNewerReleaseIsOffered() {
        val update = UpdateManifest.androidUpdate(manifest(), id, 76)!!
        assertEquals(80L, update.versionCode)
        assertEquals("0.7.0", update.versionName)
        assertEquals(2000L, update.apkBytes)
        assertEquals("cd".repeat(32), update.apkSha256)
        assertEquals("kithmoot-0.7.0-production.apk", update.downloadFilename)
        assertNull(update.certificateSha256)
        assertEquals(emptyList<String>(), update.releaseNotes)
    }

    @Test
    fun twoOrThreeReleaseNotesAreOfferedInOrder() {
        assertEquals(listOf("First improvement", "Second improvement"),
            UpdateManifest.androidUpdate(manifest("releaseNotes" to """["First improvement", "Second improvement"]"""), id, 76)!!.releaseNotes)
        assertEquals(listOf("One", "Two", "Three"),
            UpdateManifest.androidUpdate(manifest("releaseNotes" to """["One", "Two", "Three"]"""), id, 76)!!.releaseNotes)
    }

    @Test
    fun malformedReleaseNotesAreRefused() {
        refused("releaseNotes" to "null")
        refused("releaseNotes" to "\"two\"")
        refused("releaseNotes" to "[]")
        refused("releaseNotes" to """["Only one"]""")
        refused("releaseNotes" to """["One", "Two", "Three", "Four"]""")
        refused("releaseNotes" to """[1, 2]""")
        refused("releaseNotes" to """["", "Two"]""")
        refused("releaseNotes" to """[" leading", "Two"]""")
        refused("releaseNotes" to """[" trailing ", "Two"]""")
        refused("releaseNotes" to "[\"first" + Char(92) + "u000Asecond\", \"Two\"]")
        refused("releaseNotes" to """["${"x".repeat(141)}", "Two"]""")
    }

    @Test
    fun unrelatedUnknownFieldsRemainCompatible() {
        assertEquals(80L, UpdateManifest.androidUpdate(manifest("futureField" to """{"new":true}"""), id, 76)!!.versionCode)
    }

    private val published = java.time.Instant.parse("2026-12-18T10:00:00.000Z").toEpochMilli()
    private val day = UpdateManifest.SOAK_MS

    private fun offered(vararg overrides: Pair<String, String?>) = UpdateManifest.androidUpdate(manifest(*overrides), id, 76)!!

    @Test
    fun withoutTheNewFieldsThereIsOnlyTheNotice() {
        val update = offered()
        assertNull(update.published)
        assertFalse(update.applyWhenIdle)
        assertFalse(update.mayApplyAutomatically(published + 365 * day))
    }

    @Test
    fun aTrueFlagAndAPublishedTimeAtLeastADayOldAllowAnAutomaticInstall() {
        val update = offered("published" to "\"2026-12-18T10:00:00.000Z\"", "applyWhenIdle" to "true")
        assertEquals(published, update.published)
        assertTrue(update.applyWhenIdle)
        assertFalse(update.mayApplyAutomatically(published))
        assertFalse(update.mayApplyAutomatically(published + day - 1))
        assertTrue(update.mayApplyAutomatically(published + day))
        assertTrue(update.mayApplyAutomatically(published + 30 * day))
    }

    @Test
    fun aPublishedTimeInTheFutureNeverAllowsIt() {
        val update = offered("published" to "\"2026-12-18T10:00:00Z\"", "applyWhenIdle" to "true")
        assertFalse(update.mayApplyAutomatically(published - 5 * day))
    }

    @Test
    fun theFlagWithoutAPublishedTimeIsTheNoticeOnly() {
        val update = offered("applyWhenIdle" to "true")
        assertTrue(update.applyWhenIdle)
        assertFalse(update.mayApplyAutomatically(published + 365 * day))
    }

    @Test
    fun aPublishedTimeWithoutTheFlagOrWithItFalseIsTheNoticeOnly() {
        assertFalse(offered("published" to "\"2026-12-18T10:00:00.000Z\"").mayApplyAutomatically(published + 9 * day))
        assertFalse(offered("published" to "\"2026-12-18T10:00:00.000Z\"", "applyWhenIdle" to "false").mayApplyAutomatically(published + 9 * day))
    }

    @Test
    fun onlyAJsonTrueSetsTheFlag() {
        for (wrong in listOf("\"true\"", "1", "null", "\"yes\"", "[true]", "{}", "\"TRUE\"")) {
            val update = offered("published" to "\"2026-12-18T10:00:00.000Z\"", "applyWhenIdle" to wrong)
            assertFalse(wrong, update.applyWhenIdle)
            assertFalse(wrong, update.mayApplyAutomatically(published + 9 * day))
        }
    }

    @Test
    fun anUnreadablePublishedTimeIsTheNoticeOnlyAndTheReleaseStaysInstallable() {
        for (wrong in listOf("\"yesterday\"", "\"2026-12-18\"", "\"2026-12-18T10:00:00+00:00\"", "\"2026-12-18T10:00:00\"",
            "\"2026-13-18T10:00:00Z\"", "\"2026-02-30T10:00:00Z\"", "1766052000", "null", "\" 2026-12-18T10:00:00Z\"", "\"2026-12-18t10:00:00z\"")) {
            val update = offered("published" to wrong, "applyWhenIdle" to "true")
            assertNull(wrong, update.published)
            assertFalse(wrong, update.mayApplyAutomatically(published + 9 * day))
            assertEquals(80L, update.versionCode)
        }
    }

    @Test
    fun theSignatureCoversTheNewFields() {
        // The signed message is the served bytes whole, so a changed `applyWhenIdle` or `published` fails verification.
        val key = org.bouncycastle.crypto.params.Ed25519PrivateKeyParameters(ByteArray(32) { 7 }, 0)
        val keys = listOf(key.generatePublicKey().encoded.joinToString("") { "%02x".format(it) })
        val signed = manifest("published" to "\"2026-12-18T10:00:00.000Z\"", "applyWhenIdle" to "false")
        val message = UpdateManifest.signedMessage(UpdateManifest.ANDROID, signed)
        val sig = org.bouncycastle.crypto.signers.Ed25519Signer().run { init(true, key); update(message, 0, message.size); generateSignature() }
        val signature = java.util.Base64.getEncoder().encodeToString(sig).encodeToByteArray()
        assertTrue(UpdateManifest.verify(UpdateManifest.ANDROID, signed, signature, keys))
        val flipped = String(signed).replace("\"applyWhenIdle\": false", "\"applyWhenIdle\": true").encodeToByteArray()
        assertFalse(String(flipped) == String(signed))
        assertFalse(UpdateManifest.verify(UpdateManifest.ANDROID, flipped, signature, keys))
        val older = String(signed).replace("2026-12-18", "2026-12-01").encodeToByteArray()
        assertFalse(UpdateManifest.verify(UpdateManifest.ANDROID, older, signature, keys))
    }

    @Test
    fun theSameOrAnOlderReleaseIsNot() {
        assertNull(UpdateManifest.androidUpdate(manifest(), id, 80))
        assertNull(UpdateManifest.androidUpdate(manifest(), id, 81))
    }

    @Test
    fun anythingNotForThisAppOrNotWellFormedIsRefused() {
        refused("schemaVersion" to "2")
        refused("schemaVersion" to "\"1\"")
        refused("schemaVersion" to null)
        refused("applicationId" to "\"dev.forgesworn.kithmoot.debug\"")
        refused("versionCode" to "\"80\"")
        refused("versionCode" to "80.0")
        refused("versionCode" to "8e1")
        refused("downloadFilename" to "\"../kithmoot.apk\"")
        refused("downloadFilename" to "\"kithmoot.apk/x\"")
        refused("downloadFilename" to "\".kithmoot.apk\"")
        refused("downloadFilename" to "\"kithmoot.zip\"")
        refused("apkSha256" to "\"${"CD".repeat(32)}\"")
        refused("apkSha256" to "\"${"cd".repeat(31)}\"")
        refused("apkBytes" to "0")
        refused("apkBytes" to "-1")
        refused("apkBytes" to "2000.5")
        refused("apkBytes" to "${UpdateManifest.MAX_APK_BYTES + 1}")
        refused("currentCertificateSha256" to "\"nope\"")
        assertThrows(UpdateManifest.MalformedManifest::class.java) { UpdateManifest.androidUpdate("[]".encodeToByteArray(), id, 1) }
        assertThrows(UpdateManifest.MalformedManifest::class.java) { UpdateManifest.androidUpdate("{".encodeToByteArray(), id, 1) }
    }

    @Test
    fun theLargestAllowedApkIsAccepted() {
        assertEquals(UpdateManifest.MAX_APK_BYTES, UpdateManifest.androidUpdate(manifest("apkBytes" to "${UpdateManifest.MAX_APK_BYTES}"), id, 76)!!.apkBytes)
    }

    @Test
    fun aBoundedDigestStopsAtItsLimit() {
        val digest = BoundedDigest(3)
        digest.update(byteArrayOf(1, 2))
        digest.update(byteArrayOf(3))
        assertThrows(BoundedDigest.TooLong::class.java) { digest.update(byteArrayOf(4)) }
        // SHA-256 of 01 02 03.
        assertEquals("039058c6f2c0cb492c533b0a4d14ef77cc0f78abccced5287d84a1a2011cfb81", BoundedDigest(3).apply { update(byteArrayOf(1, 2, 3)) }.finish())
    }
}
