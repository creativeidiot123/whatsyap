package com.ankit.whatsyap

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class SenderPhoneTest {
    private val pn = "15551234567@s.whatsapp.net"
    private val lid = "42@lid"
    private fun phone(contact: Contact, author: String = pn) = ContactBook(listOf(contact)).unsavedPhone(author)

    @Test fun someoneWhoIsNotSavedHasTheirNumberBesideTheirName() {
        val ali = Contact(pn, lid, pushName = "Ali")
        assertEquals("+15551234567", phone(ali))
        assertEquals("+15551234567", phone(ali, lid))
        assertEquals("+15551234567", phone(Contact(pn, verifiedName = "Shop")))
        // Taken out of the contacts again.
        assertEquals("+15551234567", phone(Contact(pn, pushName = "Ali", saved = false, savedAt = 9)))
    }

    @Test fun aSavedContactHasNone() {
        assertNull(phone(Contact(pn, lid, savedName = "Alice", pushName = "Ali", saved = true)))
        assertNull(phone(Contact(pn, lid, savedName = "Alice", saved = true), lid))
    }

    @Test fun aNumberThatIsAlreadyTheNameIsNotRepeated() {
        assertNull(phone(Contact(pn, lid), lid))
        assertNull(ContactBook.Empty.unsavedPhone(pn))
        // Some people use their number as their name.
        assertNull(phone(Contact(pn, pushName = "+1 555-123-4567")))
        assertEquals("+15551234567", phone(Contact(pn, pushName = "Ali 7")))
    }

    @Test fun aHiddenNumberStaysHidden() {
        assertNull(phone(Contact(lid, pushName = "Ali"), lid))
        assertNull(phone(Contact(lid, pushName = "+49\u2219\u2219\u221912"), lid))
        assertNull(ContactBook.Empty.unsavedPhone(lid))
        assertNull(ContactBook.Empty.unsavedPhone("Grace Hopper"))
    }
}
