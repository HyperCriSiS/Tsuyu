package moe.shizuku.manager.adb

import android.security.keystore.KeyPermanentlyInvalidatedException
import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Test
import java.security.InvalidKeyException
import java.security.ProviderException
import javax.crypto.AEADBadTagException

class AdbKeyLoadTest {

    private var created = 0
    private val create = { created++; "new" }

    @Test
    fun createsAKeyWhenNothingIsStored() {
        assertEquals("new", loadOrCreate(null, false, { "old" }, create))
    }

    @Test
    fun usesTheStoredKey() {
        assertEquals("old", loadOrCreate(byteArrayOf(1), false, { "old" }, create))
        assertEquals(0, created)
    }

    @Test
    fun keepsTheStoredKeyWhenReadingItFails() {
        val e = assertThrows(AdbKeyException::class.java) {
            loadOrCreate(byteArrayOf(1), false, { throw ProviderException("Keystore busy") }, create)
        }
        assertEquals(ProviderException::class.java, e.cause!!.javaClass)
        assertEquals(0, created)
    }

    @Test
    fun replacesAKeyWhoseEncryptionKeyIsGone() {
        assertEquals("new", loadOrCreate(byteArrayOf(1), false, { throw AEADBadTagException() }, create))
    }

    @Test
    fun keepsTheStoredKeyWhenTheKeystoreServiceFails() {
        assertThrows(AdbKeyException::class.java) {
            loadOrCreate(byteArrayOf(1), false, { throw InvalidKeyException("Keystore operation failed") }, create)
        }
        assertEquals(0, created)
    }

    @Test
    fun pairingReplacesAKeyThatTheKeystoreServiceCannotRead() {
        assertEquals("new", loadOrCreate(byteArrayOf(1), true, { throw InvalidKeyException("Keystore operation failed") }, create))
    }

    @Test
    fun replacesAKeyWhoseEncryptionKeyIsInvalidated() {
        assertEquals("new", loadOrCreate(byteArrayOf(1), false, { throw KeyPermanentlyInvalidatedException() }, create))
    }
}
