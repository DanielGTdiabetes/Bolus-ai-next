package org.bolusai.backup

import kotlin.test.Test
import kotlin.test.assertEquals

class Sha256Test {
    @Test fun knownVectorsOfFips180() {
        assertEquals("e3b0c44298fc1c149afbf4c8996fb92427ae41e4649b934ca495991b7852b855", Sha256.hex(""))
        assertEquals("ba7816bf8f01cfea414140de5dae2223b00361a396177a9cb410ff61f20015ad", Sha256.hex("abc"))
        assertEquals("248d6a61d20638b8e5c026930c3e6039a33ce45964ff2167f6ecedd419db06c1",
            Sha256.hex("abcdbcdecdefdefgefghfghighijhijkijkljklmklmnlmnomnopnopq"))
    }

    @Test fun incrementalUpdatesEqualOneUpdate() {
        val text = "x".repeat(1000) + "ñ€😀"
        val split = Sha256()
        text.encodeToByteArray().toList().chunked(37).forEach { split.update(it.toByteArray()) }
        assertEquals(Sha256.hex(text), split.hex())
    }

    @Test fun millionAs() {
        val sha = Sha256()
        val chunk = ByteArray(1000) { 'a'.code.toByte() }
        repeat(1000) { sha.update(chunk) }
        assertEquals("cdc76e5c9914fb9281a1c7e284d73e67f1809a48a497200e046d39ccc7112cd0", sha.hex())
    }

    @Test fun utcOfTheHeader() {
        assertEquals("1970-01-01T00:00:00Z", BackupFormat.utc(0))
        assertEquals("1969-12-31T23:59:59Z", BackupFormat.utc(-1))
        assertEquals("2024-12-05T12:00:00Z", BackupFormat.utc(1_733_400_000_000))
        assertEquals("2024-02-29T23:59:59Z", BackupFormat.utc(1_709_251_199_000))
    }
}
