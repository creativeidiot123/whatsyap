package com.ankit.whatsyap

import android.Manifest
import android.app.Application
import android.content.ContextWrapper
import android.content.Intent
import android.content.pm.PackageManager
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class CallHandoffTest {
    private val app: Application = RuntimeEnvironment.getApplication()

    /** Android refuses an undeclared permission without asking, so every call ended in the chat. */
    @Test fun everythingADirectCallNeedsIsInTheManifest() {
        val declared = app.packageManager
            .getPackageInfo(app.packageName, PackageManager.GET_PERMISSIONS).requestedPermissions.orEmpty().toList()
        assertTrue(Manifest.permission.READ_CONTACTS in declared)
        assertTrue(Manifest.permission.CALL_PHONE in declared)
        assertTrue(declared.containsAll(CALL_PERMISSIONS.toList()))
    }

    @Test fun aDirectCallNeedsBothPermissions() {
        val shadow = shadowOf(app)
        shadow.denyPermissions(*CALL_PERMISSIONS)
        assertFalse(canCallDirectly(app))
        shadow.grantPermissions(Manifest.permission.READ_CONTACTS)
        assertFalse(canCallDirectly(app))
        shadow.grantPermissions(Manifest.permission.CALL_PHONE)
        assertTrue(canCallDirectly(app))
    }

    @Test fun aKnownCallEntryOpensTheCallAndNotTheChat() {
        val result = launchWhatsAppCall(app, WhatsAppApp.Standard, CallKind.Voice, "4915112345678", 42)
        val sent = shadowOf(app).nextStartedActivity
        assertEquals(CallLaunchResult.DirectCall, result)
        assertEquals("content://com.android.contacts/data/42", sent.dataString)
        assertEquals("vnd.android.cursor.item/vnd.com.whatsapp.voip.call", sent.type)
        assertEquals("com.whatsapp", sent.`package`)
        assertNull(shadowOf(app).nextStartedActivity)
    }

    @Test fun aRefusedCallOpensTheChat() {
        val refusing = object : ContextWrapper(app) {
            override fun startActivity(intent: Intent) {
                if (intent.type != null) throw SecurityException("no") else super.startActivity(intent)
            }
        }
        val result = launchWhatsAppCall(refusing, WhatsAppApp.Standard, CallKind.Voice, "4915112345678", 42)
        assertEquals(CallLaunchResult.ChatFallback, result)
        assertEquals("https://wa.me/4915112345678", shadowOf(app).nextStartedActivity.dataString)
    }

    @Test fun aTapThatStartsNoCallAlwaysSaysSo() {
        assertNull(callNotice(CallLaunchResult.DirectCall, hasNumber = true, hasAccess = true))
        assertNull("The error dialog covers this one", callNotice(CallLaunchResult.Failed, hasNumber = true, hasAccess = true))
        assertEquals(R.string.call_needs_access, callNotice(CallLaunchResult.ChatFallback, hasNumber = true, hasAccess = false))
        assertEquals(R.string.call_not_started, callNotice(CallLaunchResult.ChatFallback, hasNumber = true, hasAccess = true))
        // Access would not help when there is no number to look up.
        assertEquals(R.string.call_not_started, callNotice(CallLaunchResult.AppFallback, hasNumber = false, hasAccess = false))
    }
}
