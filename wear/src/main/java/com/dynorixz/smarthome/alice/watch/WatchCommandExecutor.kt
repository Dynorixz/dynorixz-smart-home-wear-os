package com.dynorixz.smarthome.alice.watch

import android.Manifest
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.PackageManager
import android.net.Uri
import android.os.BatteryManager
import android.provider.AlarmClock
import android.provider.ContactsContract.CommonDataKinds.Phone
import android.provider.Settings
import androidx.core.content.ContextCompat
import java.time.ZonedDateTime
import java.time.format.DateTimeFormatter
import java.util.Locale
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

internal data class WatchChoice(
    val id: String,
    val title: String,
    val subtitle: String,
    val launch: Intent,
    val spokenText: String,
)

internal data class WatchCommandResult(
    val text: String,
    val launch: Intent? = null,
    val choices: List<WatchChoice> = emptyList(),
    val permission: String? = null,
)

/** Prepares local actions only. The foreground Activity launches them after a user command/choice. */
internal class WatchCommandExecutor(private val context: Context) {
    suspend fun prepare(command: WatchCommand): WatchCommandResult = when (command) {
        is WatchCommand.Call -> call(command.query)
        is WatchCommand.OpenApp -> withContext(Dispatchers.IO) { app(command.query) }
        WatchCommand.OpenHome -> launch(Intent().setClassName(context.packageName, "com.dynorixz.smarthome.MainActivity"), "Открываю Home.")
        WatchCommand.OpenHomeSettings -> launch(Intent().setClassName(context.packageName, "com.dynorixz.smarthome.alice.AliceSettingsActivity"), "Открываю настройки Алисы в Home.")
        is WatchCommand.Timer -> if (command.seconds != null && command.seconds !in 1..604800)
            WatchCommandResult("Укажите положительную длительность таймера не больше семи дней.") else launch(Intent(AlarmClock.ACTION_SET_TIMER).apply {
            command.seconds?.let { putExtra(AlarmClock.EXTRA_LENGTH, it) }
            putExtra(AlarmClock.EXTRA_SKIP_UI, false)
        }, if (command.seconds == null) "Открываю настройку таймера." else "Открываю таймер на ${duration(command.seconds)}.",
            "На часах нет приложения, поддерживающего голосовую установку таймера.")
        is WatchCommand.Alarm -> if (command.hour != null && (command.hour !in 0..23 || command.minute !in 0..59))
            WatchCommandResult("Укажите время от 00:00 до 23:59.") else launch(Intent(AlarmClock.ACTION_SET_ALARM).apply {
            command.hour?.let { putExtra(AlarmClock.EXTRA_HOUR, it); putExtra(AlarmClock.EXTRA_MINUTES, command.minute) }
            putExtra(AlarmClock.EXTRA_SKIP_UI, false)
        }, if (command.hour == null) "Открываю настройку будильника." else "Открываю будильник на ${command.hour}:${command.minute.toString().padStart(2, '0')}.",
            "На часах нет приложения, поддерживающего установку будильника.")
        is WatchCommand.Settings -> settings(command)
        WatchCommand.Battery -> {
            val battery = context.registerReceiver(null, IntentFilter(Intent.ACTION_BATTERY_CHANGED))
            val level = battery?.getIntExtra(BatteryManager.EXTRA_LEVEL, -1) ?: -1
            val scale = battery?.getIntExtra(BatteryManager.EXTRA_SCALE, -1) ?: -1
            WatchCommandResult(if (level >= 0 && scale > 0) "Заряд часов: ${(level.toDouble() / scale * 100).toInt().coerceIn(0, 100)} процентов."
                else "Заряд часов сейчас недоступен.")
        }
        WatchCommand.Time -> WatchCommandResult("Сейчас ${ZonedDateTime.now().format(DateTimeFormatter.ofPattern("HH:mm", RUSSIAN))}.")
        WatchCommand.Date -> WatchCommandResult("Сегодня ${ZonedDateTime.now().format(DateTimeFormatter.ofPattern("EEEE, d MMMM", RUSSIAN))}.")
        is WatchCommand.Invalid -> WatchCommandResult(command.message)
    }

    private suspend fun call(query: String): WatchCommandResult {
        WatchMatching.phoneNumber(query)?.let { return launch(dial(it), "Открываю набор номера.", NO_DIALER) }
        if (ContextCompat.checkSelfPermission(context, Manifest.permission.READ_CONTACTS) != PackageManager.PERMISSION_GRANTED) {
            return WatchCommandResult("Разрешите доступ к контактам часов, чтобы найти человека по имени.", permission = Manifest.permission.READ_CONTACTS)
        }
        return withContext(Dispatchers.IO) {
            val contacts = try { readContacts() }
            catch (denied: SecurityException) {
                return@withContext WatchCommandResult("Разрешите доступ к контактам часов.", permission = Manifest.permission.READ_CONTACTS)
            } catch (unavailable: RuntimeException) {
                return@withContext WatchCommandResult("Контакты часов сейчас недоступны. Можно назвать номер телефона.")
            }
            val matching = WatchMatching.contacts(query, contacts)
            when {
                matching.isEmpty() -> WatchCommandResult("Не нашла человека в контактах часов. Назовите имя и фамилию или номер телефона.")
                matching.size > 20 -> WatchCommandResult("Нашла много контактов. Уточните имя и фамилию.")
                matching.size == 1 -> launch(dial(matching.single().number), "Открываю набор номера.", NO_DIALER)
                else -> {
                    val choices = matching.mapNotNull { contact ->
                        val number = WatchMatching.phoneNumber(contact.number) ?: return@mapNotNull null
                        val intent = dial(number)
                        if (intent.resolveActivity(context.packageManager) == null) return@mapNotNull null
                        WatchChoice("contact:${contact.id}:$number", contact.name, listOf(contact.label, number).filter(String::isNotBlank).joinToString(" · "), intent, "Открываю набор номера.")
                    }
                    if (choices.isEmpty()) WatchCommandResult(NO_DIALER)
                    else WatchCommandResult("Кому позвонить? Выберите контакт и номер на экране.", choices = choices)
                }
            }
        }
    }

    private fun readContacts(): List<WatchContact> {
        val contacts = mutableListOf<WatchContact>()
        val projection = arrayOf(Phone.CONTACT_ID, Phone.DISPLAY_NAME_PRIMARY, Phone.NUMBER, Phone.TYPE, Phone.LABEL)
        context.contentResolver.query(Phone.CONTENT_URI, projection, null, null, null)?.use { cursor ->
            val id = cursor.getColumnIndexOrThrow(Phone.CONTACT_ID)
            val name = cursor.getColumnIndexOrThrow(Phone.DISPLAY_NAME_PRIMARY)
            val number = cursor.getColumnIndexOrThrow(Phone.NUMBER)
            val type = cursor.getColumnIndexOrThrow(Phone.TYPE)
            val custom = cursor.getColumnIndexOrThrow(Phone.LABEL)
            while (cursor.moveToNext()) {
                val raw = cursor.getString(number).orEmpty()
                if (WatchMatching.phoneNumber(raw) == null) continue
                val label = Phone.getTypeLabel(context.resources, cursor.getInt(type), cursor.getString(custom)).toString()
                contacts += WatchContact(cursor.getString(id).orEmpty(), cursor.getString(name).orEmpty(), raw, label)
                // Never silently select from an incomplete phonebook.
                if (contacts.size > 20_000) throw IllegalStateException("Contacts limit")
            }
        }
        return contacts
    }

    @Suppress("DEPRECATION")
    private fun app(query: String): WatchCommandResult {
        val pm = context.packageManager
        val installed = pm.queryIntentActivities(Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER), 0)
            .filter { it.activityInfo != null && it.activityInfo.enabled && it.activityInfo.exported && it.activityInfo.applicationInfo.enabled }
            .map { info ->
                val activity = info.activityInfo
                WatchApp("${activity.packageName}/${activity.name}", activity.packageName, activity.name, info.loadLabel(pm).toString(), aliases(activity.packageName))
            }
        val matching = WatchMatching.apps(query, installed)
        if (matching.isEmpty()) return WatchCommandResult("Не нашла такое приложение на часах. Назовите его так, как в списке приложений.")
        if (matching.size > 20) return WatchCommandResult("Нашла много приложений. Уточните название.")
        fun intent(app: WatchApp) = Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER)
            .setComponent(ComponentName(app.packageName, app.className))
        if (matching.size == 1) return launch(intent(matching.single()), "Открываю приложение.")
        return WatchCommandResult("Какое приложение открыть?", choices = matching.map {
            WatchChoice("app:${it.id}", it.label, it.packageName, intent(it), "Открываю приложение.")
        })
    }

    private fun settings(command: WatchCommand.Settings): WatchCommandResult {
        val action = when (command.page) {
            WatchSettingsPage.GENERAL -> Settings.ACTION_SETTINGS
            WatchSettingsPage.WIFI -> Settings.ACTION_WIFI_SETTINGS
            WatchSettingsPage.BLUETOOTH -> Settings.ACTION_BLUETOOTH_SETTINGS
            WatchSettingsPage.SOUND -> Settings.ACTION_SOUND_SETTINGS
            WatchSettingsPage.DISPLAY -> Settings.ACTION_DISPLAY_SETTINGS
            WatchSettingsPage.BATTERY -> Settings.ACTION_BATTERY_SAVER_SETTINGS
        }
        val intent = Intent(action)
        val message = if (command.changeRequested) "Измените переключатель в настройках часов." else "Открываю настройки часов."
        return if (intent.resolveActivity(context.packageManager) != null) launch(intent, message)
            else launch(Intent(Settings.ACTION_SETTINGS), "Открываю настройки часов: выберите нужный раздел.", "Не удалось открыть настройки часов.")
    }

    private fun launch(intent: Intent, text: String, missing: String = "На часах нет приложения для этого действия."): WatchCommandResult =
        if (intent.resolveActivity(context.packageManager) == null) WatchCommandResult(missing)
        else WatchCommandResult(text, launch = intent)

    private fun dial(number: String) = Intent(Intent.ACTION_DIAL, Uri.fromParts("tel", number, null))

    private fun aliases(packageName: String): Set<String> = when {
        packageName.contains("telegram") -> setOf("телеграм", "телеграмм", "telegram")
        packageName.contains("whatsapp") -> setOf("ватсап", "ватсапп", "whatsapp")
        packageName.contains("spotify") -> setOf("спотифай", "spotify")
        packageName == "com.google.android.apps.maps" -> setOf("карты", "гугл карты", "google maps")
        packageName.contains("shealth") -> setOf("здоровье", "самсунг хелс", "samsung health")
        packageName.contains("youtube.music") -> setOf("ютуб музыка", "ютуб мьюзик", "youtube music")
        packageName.contains("calculator") -> setOf("калькулятор")
        packageName.contains("calendar") -> setOf("календарь")
        packageName.contains("weather") -> setOf("погода")
        else -> emptySet()
    }

    private fun duration(seconds: Int): String = when {
        seconds % 3600 == 0 -> "${seconds / 3600} часов"
        seconds % 60 == 0 -> "${seconds / 60} минут"
        else -> "$seconds секунд"
    }

    companion object {
        private const val NO_DIALER = "На часах нет приложения для звонков. Откройте телефон на часах и проверьте соединение."
        private val RUSSIAN = Locale.forLanguageTag("ru-RU")
    }
}
