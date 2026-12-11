package de.mm20.launcher2.contacts

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class WhatsAppContactsTest {
    @Test
    fun kinds() {
        val p = "vnd.android.cursor.item/vnd.com.whatsapp"
        assertEquals(WhatsAppContacts.Kind.Chat, WhatsAppContacts.kindOf("$p.profile"))
        assertEquals(WhatsAppContacts.Kind.Voice, WhatsAppContacts.kindOf("$p.voip.call"))
        assertEquals(WhatsAppContacts.Kind.Video, WhatsAppContacts.kindOf("$p.w4b.video.call"))
        assertNull(WhatsAppContacts.kindOf("vnd.android.cursor.item/other"))
    }

    @Test
    fun jid() {
        assertEquals("919876543210", WhatsAppContacts.jidToDigits("919876543210@s.whatsapp.net"))
        assertEquals("919876543210", WhatsAppContacts.jidToDigits("+91 98765-43210"))
        assertNull(WhatsAppContacts.jidToDigits("abc@x"))
    }
}
