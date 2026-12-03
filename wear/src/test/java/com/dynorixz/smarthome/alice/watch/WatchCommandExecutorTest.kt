package com.dynorixz.smarthome.alice.watch

import android.Manifest
import android.content.ContentProvider
import android.content.ContentValues
import android.content.Intent
import android.content.pm.ActivityInfo
import android.content.pm.ApplicationInfo
import android.content.pm.ResolveInfo
import android.database.Cursor
import android.database.MatrixCursor
import android.net.Uri
import android.provider.ContactsContract.CommonDataKinds.Phone
import kotlin.test.*
import kotlinx.coroutines.test.runTest
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowContentResolver

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class WatchCommandExecutorTest {
    private val context get() = RuntimeEnvironment.getApplication()

    private fun dialHandler(number: String) {
        val intent = Intent(Intent.ACTION_DIAL, Uri.fromParts("tel", number, null))
        val resolve = ResolveInfo().apply { activityInfo = ActivityInfo().apply {
            name = "DialActivity"; packageName = "test.dialer"; exported = true; enabled = true
            applicationInfo = ApplicationInfo().apply { packageName = "test.dialer"; enabled = true }
        } }
        Shadows.shadowOf(context.packageManager).addResolveInfoForIntent(intent, resolve)
    }

    @Test fun numberCommandPreparesDialScreenWithoutPlacingACallOrNeedingContacts() = runTest {
        Shadows.shadowOf(context).denyPermissions(Manifest.permission.READ_CONTACTS)
        dialHandler("+79001112233")
        val result = WatchCommandExecutor(context).prepare(WatchCommand.Call("+7 (900) 111-22-33"))
        assertEquals(Intent.ACTION_DIAL, result.launch?.action)
        assertEquals("+79001112233", result.launch?.data?.schemeSpecificPart)
        assertNull(result.permission)
        assertTrue(result.choices.isEmpty())
        assertFalse(result.text.contains("79001112233"))
        assertNull(Shadows.shadowOf(context).nextStartedActivity)
    }

    @Test fun namedContactRequiresRuntimePermissionWithoutLaunchingAnything() = runTest {
        Shadows.shadowOf(context).denyPermissions(Manifest.permission.READ_CONTACTS)
        val result = WatchCommandExecutor(context).prepare(WatchCommand.Call("маме"))
        assertEquals(Manifest.permission.READ_CONTACTS, result.permission)
        assertNull(result.launch)
        assertTrue(result.choices.isEmpty())
    }

    @Test fun multipleNumbersStayLocalAndRequireAChoice() = runTest {
        Shadows.shadowOf(context).grantPermissions(Manifest.permission.READ_CONTACTS)
        val numbers = listOf("+79001112233", "+74951112233")
        numbers.forEach(::dialHandler)
        val provider = object : ContentProvider() {
            override fun onCreate() = true
            override fun query(uri: Uri, projection: Array<out String>?, selection: String?, selectionArgs: Array<out String>?, sortOrder: String?): Cursor {
                val columns = projection ?: arrayOf(Phone.CONTACT_ID, Phone.DISPLAY_NAME_PRIMARY, Phone.NUMBER, Phone.TYPE, Phone.LABEL)
                return MatrixCursor(columns).apply {
                    numbers.forEachIndexed { index, number -> addRow(columns.map { key -> when (key) {
                        Phone.CONTACT_ID -> "1"
                        Phone.DISPLAY_NAME_PRIMARY -> "Мама"
                        Phone.NUMBER -> number
                        Phone.TYPE -> if (index == 0) Phone.TYPE_MOBILE else Phone.TYPE_HOME
                        else -> null
                    } }) }
                }
            }
            override fun getType(uri: Uri): String? = null
            override fun insert(uri: Uri, values: ContentValues?): Uri? = null
            override fun delete(uri: Uri, selection: String?, selectionArgs: Array<out String>?) = 0
            override fun update(uri: Uri, values: ContentValues?, selection: String?, selectionArgs: Array<out String>?) = 0
        }
        ShadowContentResolver.registerProviderInternal("com.android.contacts", provider)
        val result = WatchCommandExecutor(context).prepare(WatchCommand.Call("маме"))
        assertNull(result.launch)
        assertEquals(2, result.choices.size)
        assertTrue(result.choices.all { it.title == "Мама" && it.launch.action == Intent.ACTION_DIAL })
        assertFalse(result.text.contains("Мама"))
        assertTrue(result.choices.all { choice -> numbers.none { it in choice.spokenText } && "Мама" !in choice.spokenText })
        assertNull(Shadows.shadowOf(context).nextStartedActivity)
    }

    @Test fun unsupportedIntentDoesNotReportAnActionAsCompleted() = runTest {
        val result = WatchCommandExecutor(context).prepare(WatchCommand.Call("+79998887766"))
        assertNull(result.launch)
        assertTrue(result.text.contains("нет приложения"))
    }
}
