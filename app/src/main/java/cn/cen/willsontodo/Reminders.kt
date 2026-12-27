package cn.cen.willsontodo

import android.Manifest
import android.annotation.SuppressLint
import android.app.AlarmManager
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import androidx.core.app.NotificationCompat
import androidx.core.content.ContextCompat
import org.json.JSONArray
import org.json.JSONObject
import java.time.Instant
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.OffsetDateTime
import java.time.ZoneId
import java.time.ZonedDateTime
import java.time.format.DateTimeFormatter
import java.time.temporal.ChronoUnit
import java.util.Locale

/**
 * 本地待办闹钟提醒调度器与持久化存储（仅保存 id/title/remindAt/repeatRule，不保存任何令牌）。
 *
 * 闹钟策略：
 * - API 31+ 且 canScheduleExactAlarms() 为 true 时使用 setExactAndAllowWhileIdle(RTC_WAKEUP)；
 *   API 26..30 无需精确闹钟特殊权限，同样使用 setExactAndAllowWhileIdle(RTC_WAKEUP)；
 *   其余情况或触发 SecurityException 时回落 setAndAllowWhileIdle(RTC_WAKEUP)。
 * - 已过期的一次性提醒不补发；已过期的重复提醒（daily/weekly/monthly）推进至未来再排。
 */
object ReminderScheduler {
    const val CHANNEL_ID = "todo_reminders"
    private const val CHANNEL_NAME = "待办提醒"

    private const val PREFS_NAME = "todo_reminders"
    private const val KEY_REMINDERS = "scheduled_reminders"

    internal const val ACTION_REMINDER = "cn.cen.willsontodo.ACTION_TODO_REMINDER"
    internal const val EXTRA_TASK_ID = "taskId"
    internal const val EXTRA_TITLE = "title"
    internal const val EXTRA_REMIND_AT = "remindAt"
    internal const val EXTRA_REPEAT_RULE = "repeatRule"

    private val FLEX_PREFIX_REGEX =
        Regex("^(\\d{4})-(\\d{1,2})-(\\d{1,2})[tT\\s]+(\\d{1,2}):(\\d{2})")
    private val SPACE_BEFORE_OFFSET_REGEX =
        Regex("([0-9])\\s+([zZ]|[+-]\\d{2}(?::?\\d{2})?(?:\\[.+])?)$")
    private val COMPACT_OFFSET_HHMM_REGEX =
        Regex("(T[0-9:.]+)([+-])(\\d{2})(\\d{2})(?=\\[|$)")
    private val COMPACT_OFFSET_HH_REGEX =
        Regex("(T[0-9:.]+)([+-])(\\d{2})(?=\\[|$)")
    private val COLON_OFFSET_REGEX =
        Regex("T[0-9:.]+[+-]\\d{2}:\\d{2}(?::\\d{2})?$")

    private val FMT_STORAGE_MINUTE: DateTimeFormatter =
        DateTimeFormatter.ofPattern("yyyy-MM-dd'T'HH:mm", Locale.US)
    private val FMT_STORAGE_SECOND: DateTimeFormatter =
        DateTimeFormatter.ofPattern("yyyy-MM-dd'T'HH:mm:ss", Locale.US)

    private val lock = Any()

    internal data class StoredReminder(
        val id: String,
        val title: String,
        val remindAt: String,
        val repeatRule: String
    )

    /**
     * 全量对账：为未完成、未删除、remindAt 可解析的任务排闹钟；
     * 取消已不存在/已完成/已删除/无提醒/已过期一次性任务的旧闹钟；
     * 将当前有效提醒清单持久化到 SharedPreferences 供开机重排。
     */
    fun sync(context: Context, tasks: List<TodoTask>) {
        try {
            val appCtx = context.applicationContext
            synchronized(lock) {
                val previous = loadStoredLocked(appCtx)
                val next = LinkedHashMap<String, StoredReminder>()
                val nowMillis = System.currentTimeMillis()
                val zone = ZoneId.systemDefault()

                // 去重（同 id 以最后一条为准）
                val deduped = LinkedHashMap<String, TodoTask>()
                for (task in tasks) {
                    val id = task.id.trim()
                    if (id.isNotEmpty()) {
                        deduped[id] = task
                    }
                }

                for ((id, task) in deduped) {
                    if (task.done || task.deletedAt.isNotBlank()) continue
                    val parsedBase = parseRemindAt(task.remindAt) ?: continue
                    val rule = normalizeRepeatRule(task.repeatRule)
                    val targetDt = nextTriggerTime(
                        base = parsedBase,
                        repeatRule = rule,
                        nowMillis = nowMillis,
                        zone = zone,
                        mustAdvance = false
                    ) ?: continue

                    val cleanTitle = task.title.trim().ifEmpty { CHANNEL_NAME }
                    val storedRemindAt = formatForStorage(targetDt)
                    val triggerMillis = toTriggerMillis(targetDt, zone)

                    scheduleAlarm(
                        context = appCtx,
                        taskId = id,
                        title = cleanTitle,
                        remindAt = storedRemindAt,
                        repeatRule = rule,
                        triggerAtMillis = triggerMillis
                    )
                    next[id] = StoredReminder(
                        id = id,
                        title = cleanTitle,
                        remindAt = storedRemindAt,
                        repeatRule = rule
                    )
                }

                // 取消已不在有效清单里的旧闹钟
                for (oldId in previous.keys) {
                    if (oldId !in next) {
                        cancelAlarmOnly(appCtx, oldId)
                    }
                }

                saveStoredLocked(appCtx, next)
            }
        } catch (_: Throwable) {
            // 绝不因脏数据或系统异常崩溃
        }
    }

    /** 取消单个任务的闹钟并从持久化清单中移除。 */
    fun cancel(context: Context, taskId: String) {
        try {
            val cleanId = taskId.trim()
            if (cleanId.isEmpty()) return
            val appCtx = context.applicationContext
            synchronized(lock) {
                cancelAlarmOnly(appCtx, cleanId)
                dismissNotificationQuietly(appCtx, cleanId)
                val current = loadStoredLocked(appCtx)
                if (current.remove(cleanId) != null) {
                    saveStoredLocked(appCtx, current)
                }
            }
        } catch (_: Throwable) {
            // 兜底，不崩溃
        }
    }

    /** 从持久化清单重排全部有效提醒（开机 / 时区变更 / 覆盖更新后调用）。 */
    fun rescheduleAll(context: Context) {
        try {
            val appCtx = context.applicationContext
            synchronized(lock) {
                val stored = loadStoredLocked(appCtx)
                if (stored.isEmpty()) return
                val nowMillis = System.currentTimeMillis()
                val zone = ZoneId.systemDefault()
                val updated = LinkedHashMap<String, StoredReminder>()
                var changed = false

                for ((id, item) in stored) {
                    val base = parseRemindAt(item.remindAt)
                    if (base == null) {
                        cancelAlarmOnly(appCtx, id)
                        changed = true
                        continue
                    }
                    val rule = normalizeRepeatRule(item.repeatRule)
                    val targetDt = nextTriggerTime(
                        base = base,
                        repeatRule = rule,
                        nowMillis = nowMillis,
                        zone = zone,
                        mustAdvance = false
                    )
                    if (targetDt == null) {
                        // 关机期间已过期的一次性提醒：不补发并清理
                        cancelAlarmOnly(appCtx, id)
                        changed = true
                        continue
                    }
                    val cleanTitle = item.title.trim().ifEmpty { CHANNEL_NAME }
                    val storedRemindAt = formatForStorage(targetDt)
                    val triggerMillis = toTriggerMillis(targetDt, zone)
                    scheduleAlarm(
                        context = appCtx,
                        taskId = id,
                        title = cleanTitle,
                        remindAt = storedRemindAt,
                        repeatRule = rule,
                        triggerAtMillis = triggerMillis
                    )
                    val nextItem = StoredReminder(
                        id = id,
                        title = cleanTitle,
                        remindAt = storedRemindAt,
                        repeatRule = rule
                    )
                    updated[id] = nextItem
                    if (nextItem != item) changed = true
                }

                if (changed || updated.size != stored.size) {
                    saveStoredLocked(appCtx, updated)
                }
            }
        } catch (_: Throwable) {
            // 兜底，不崩溃
        }
    }

    /**
     * 容错解析提醒时间：
     * - 2026-12-28T09:00 / 带秒 / 带小数秒
     * - 空格分隔（2026-12-28 09:00）
     * - 带 Z 或时区偏移（+08:00 / +0800 / +08 / [ZoneId]，自动按本地时区换算）
     * 解析失败返回 null，不抛异常。
     */
    fun parseRemindAt(raw: String): LocalDateTime? {
        return try {
            val trimmed = raw.trim()
            if (trimmed.isEmpty() || trimmed.equals("null", ignoreCase = true)) return null

            var s = trimmed
            val prefixMatch = FLEX_PREFIX_REGEX.find(s)
            if (prefixMatch != null) {
                val y = prefixMatch.groupValues[1]
                val mo = prefixMatch.groupValues[2].padStart(2, '0')
                val d = prefixMatch.groupValues[3].padStart(2, '0')
                val h = prefixMatch.groupValues[4].padStart(2, '0')
                val mi = prefixMatch.groupValues[5]
                s = "$y-$mo-${d}T$h:$mi" + s.substring(prefixMatch.range.last + 1)
            }

            s = s.replaceFirst(SPACE_BEFORE_OFFSET_REGEX, "\$1\$2")
            if (s.endsWith("z")) {
                s = s.dropLast(1) + "Z"
            }
            s = s.replaceFirst(COMPACT_OFFSET_HHMM_REGEX, "\$1\$2\$3:\$4")
            s = s.replaceFirst(COMPACT_OFFSET_HH_REGEX, "\$1\$2\$3:00")

            val zone = ZoneId.systemDefault()
            when {
                s.contains('[') -> {
                    ZonedDateTime.parse(s, DateTimeFormatter.ISO_ZONED_DATE_TIME)
                        .withZoneSameInstant(zone)
                        .toLocalDateTime()
                }
                s.endsWith("Z") || COLON_OFFSET_REGEX.containsMatchIn(s) -> {
                    OffsetDateTime.parse(s, DateTimeFormatter.ISO_OFFSET_DATE_TIME)
                        .atZoneSameInstant(zone)
                        .toLocalDateTime()
                }
                else -> {
                    LocalDateTime.parse(s, DateTimeFormatter.ISO_LOCAL_DATE_TIME)
                }
            }
        } catch (_: Throwable) {
            null
        }
    }

    /**
     * 任务行提醒标记文案：
     * 今天 ->「今天 09:00」，明天 ->「明天 09:00」，同年其它日期 ->「12月28日 09:00」，
     * 跨年 ->「2027年1月5日 09:00」；解析不了返回空串。
     */
    fun formatRemindLabel(raw: String): String {
        return try {
            val dt = parseRemindAt(raw) ?: return ""
            val today = LocalDate.now()
            val date = dt.toLocalDate()
            val timePart = String.format(Locale.US, "%02d:%02d", dt.hour, dt.minute)
            val datePart = when {
                date == today -> "今天"
                date == today.plusDays(1) -> "明天"
                date.year != today.year -> "${date.year}年${date.monthValue}月${date.dayOfMonth}日"
                else -> "${date.monthValue}月${date.dayOfMonth}日"
            }
            "$datePart $timePart"
        } catch (_: Throwable) {
            ""
        }
    }

    /** 重复规则文案：daily->每天，weekly->每周，monthly->每月，其它->空串。 */
    fun repeatLabel(rule: String): String {
        return try {
            when (normalizeRepeatRule(rule)) {
                "daily" -> "每天"
                "weekly" -> "每周"
                "monthly" -> "每月"
                else -> ""
            }
        } catch (_: Throwable) {
            ""
        }
    }

    /** 确保提醒通知渠道已创建（幂等，minSdk 26+）。 */
    fun ensureNotificationChannel(context: Context) {
        try {
            val nm = context.applicationContext.getSystemService(Context.NOTIFICATION_SERVICE)
                as? NotificationManager ?: return
            val channel = NotificationChannel(
                CHANNEL_ID,
                CHANNEL_NAME,
                NotificationManager.IMPORTANCE_HIGH
            ).apply {
                description = "待办事项定时提醒"
                enableVibration(true)
            }
            nm.createNotificationChannel(channel)
        } catch (_: Throwable) {
            // 兜底，不崩溃
        }
    }

    internal fun findStored(context: Context, taskId: String): StoredReminder? {
        return try {
            val cleanId = taskId.trim()
            if (cleanId.isEmpty()) return null
            synchronized(lock) {
                loadStoredLocked(context.applicationContext)[cleanId]
            }
        } catch (_: Throwable) {
            null
        }
    }

    /**
     * 闹钟触发后的状态收尾：
     * - 若 repeatRule 有效且时间可解析，推进至少 1 个周期直到未来并重排、更新持久化清单；
     * - 否则从持久化清单移除该条。
     */
    internal fun onReminderFired(
        context: Context,
        taskId: String,
        title: String,
        remindAt: String,
        repeatRule: String
    ) {
        try {
            val cleanId = taskId.trim()
            if (cleanId.isEmpty()) return
            val appCtx = context.applicationContext
            synchronized(lock) {
                val current = loadStoredLocked(appCtx)
                val rule = normalizeRepeatRule(repeatRule)
                val base = parseRemindAt(remindAt)
                if (rule.isNotEmpty() && base != null) {
                    val nowMillis = System.currentTimeMillis()
                    val zone = ZoneId.systemDefault()
                    val nextDt = nextTriggerTime(
                        base = base,
                        repeatRule = rule,
                        nowMillis = nowMillis,
                        zone = zone,
                        mustAdvance = true
                    )
                    if (nextDt != null) {
                        val cleanTitle = title.trim().ifEmpty { CHANNEL_NAME }
                        val nextRemindAt = formatForStorage(nextDt)
                        val triggerMillis = toTriggerMillis(nextDt, zone)
                        scheduleAlarm(
                            context = appCtx,
                            taskId = cleanId,
                            title = cleanTitle,
                            remindAt = nextRemindAt,
                            repeatRule = rule,
                            triggerAtMillis = triggerMillis
                        )
                        current[cleanId] = StoredReminder(
                            id = cleanId,
                            title = cleanTitle,
                            remindAt = nextRemindAt,
                            repeatRule = rule
                        )
                        saveStoredLocked(appCtx, current)
                        return
                    }
                }
                if (current.remove(cleanId) != null) {
                    saveStoredLocked(appCtx, current)
                }
            }
        } catch (_: Throwable) {
            // 兜底，不崩溃
        }
    }

    /** FNV-1a 32-bit 稳定正整数哈希，供 PendingIntent requestCode 与通知 id 共用。 */
    internal fun stableId(taskId: String): Int {
        var h = 0x811c9dc5.toInt()
        for (b in taskId.toByteArray(Charsets.UTF_8)) {
            h = h xor (b.toInt() and 0xff)
            h *= 0x01000193
        }
        val positive = h and 0x7fffffff
        return if (positive == 0) 1 else positive
    }

    private fun normalizeRepeatRule(rule: String): String =
        when (rule.trim().lowercase(Locale.US)) {
            "daily" -> "daily"
            "weekly" -> "weekly"
            "monthly" -> "monthly"
            else -> ""
        }

    private fun formatForStorage(dt: LocalDateTime): String {
        val clean = dt.withNano(0)
        return if (clean.second == 0) {
            clean.format(FMT_STORAGE_MINUTE)
        } else {
            clean.format(FMT_STORAGE_SECOND)
        }
    }

    private fun toTriggerMillis(dt: LocalDateTime, zone: ZoneId): Long =
        dt.atZone(zone).toInstant().toEpochMilli()

    /**
     * 计算下一次有效触发时间：
     * - mustAdvance = false（sync/开机重排）：base 已在未来则保留；已过期且无重复返回 null；已过期且有重复推进至未来。
     * - mustAdvance = true（闹钟刚触发）：强制至少推进 1 个周期并保证严格在未来，防早触发几十毫秒导致重复响铃。
     */
    private fun nextTriggerTime(
        base: LocalDateTime,
        repeatRule: String,
        nowMillis: Long,
        zone: ZoneId,
        mustAdvance: Boolean
    ): LocalDateTime? {
        return try {
            val rule = normalizeRepeatRule(repeatRule)
            if (!mustAdvance && toTriggerMillis(base, zone) > nowMillis) {
                return base
            }
            if (rule.isEmpty()) return null

            val nowLocal = Instant.ofEpochMilli(nowMillis).atZone(zone).toLocalDateTime()
            var step: Long = when (rule) {
                "daily" -> ChronoUnit.DAYS.between(base.toLocalDate(), nowLocal.toLocalDate())
                "weekly" -> ChronoUnit.WEEKS.between(base.toLocalDate(), nowLocal.toLocalDate())
                "monthly" -> ChronoUnit.MONTHS.between(base.toLocalDate(), nowLocal.toLocalDate())
                else -> return null
            }.coerceAtLeast(0L)

            if (mustAdvance && step < 1L) step = 1L

            var candidate = addRepeatStep(base, rule, step)
            var guard = 0
            while (toTriggerMillis(candidate, zone) <= nowMillis && guard < 16) {
                step += 1L
                candidate = addRepeatStep(base, rule, step)
                guard++
            }
            if (toTriggerMillis(candidate, zone) > nowMillis) candidate else null
        } catch (_: Throwable) {
            null
        }
    }

    private fun addRepeatStep(base: LocalDateTime, rule: String, step: Long): LocalDateTime =
        when (rule) {
            "daily" -> base.plusDays(step)
            "weekly" -> base.plusWeeks(step)
            "monthly" -> base.plusMonths(step)
            else -> base
        }

    private fun buildAlarmPendingIntent(
        context: Context,
        taskId: String,
        title: String,
        remindAt: String,
        repeatRule: String
    ): PendingIntent? {
        val appCtx = context.applicationContext
        val intent = Intent(appCtx, ReminderReceiver::class.java).apply {
            action = ACTION_REMINDER
            data = Uri.Builder()
                .scheme("willsontodo")
                .authority("reminder")
                .appendPath(taskId)
                .build()
            putExtra(EXTRA_TASK_ID, taskId)
            putExtra(EXTRA_TITLE, title)
            putExtra(EXTRA_REMIND_AT, remindAt)
            putExtra(EXTRA_REPEAT_RULE, repeatRule)
        }
        return PendingIntent.getBroadcast(
            appCtx,
            stableId(taskId),
            intent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
    }

    @SuppressLint("ScheduleExactAlarm")
    private fun scheduleAlarm(
        context: Context,
        taskId: String,
        title: String,
        remindAt: String,
        repeatRule: String,
        triggerAtMillis: Long
    ) {
        try {
            val am = context.applicationContext.getSystemService(Context.ALARM_SERVICE)
                as? AlarmManager ?: return
            val pi = buildAlarmPendingIntent(
                context = context,
                taskId = taskId,
                title = title,
                remindAt = remindAt,
                repeatRule = repeatRule
            ) ?: return

            val canExact = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                am.canScheduleExactAlarms()
            } else {
                true
            }
            if (canExact) {
                try {
                    am.setExactAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, triggerAtMillis, pi)
                    return
                } catch (_: SecurityException) {
                    // 权限状态并发变化时兜底到非精确闹钟
                }
            }
            am.setAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, triggerAtMillis, pi)
        } catch (_: Throwable) {
            // 兜底，不崩溃
        }
    }

    private fun cancelAlarmOnly(context: Context, taskId: String) {
        try {
            val am = context.applicationContext.getSystemService(Context.ALARM_SERVICE)
                as? AlarmManager ?: return
            val pi = buildAlarmPendingIntent(
                context = context,
                taskId = taskId,
                title = "",
                remindAt = "",
                repeatRule = ""
            ) ?: return
            am.cancel(pi)
            pi.cancel()
        } catch (_: Throwable) {
            // 兜底，不崩溃
        }
    }

    private fun dismissNotificationQuietly(context: Context, taskId: String) {
        try {
            val nm = context.applicationContext.getSystemService(Context.NOTIFICATION_SERVICE)
                as? NotificationManager ?: return
            nm.cancel(stableId(taskId))
        } catch (_: Throwable) {
            // 忽略
        }
    }

    private fun prefs(context: Context) =
        context.applicationContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)

    private fun loadStoredLocked(context: Context): LinkedHashMap<String, StoredReminder> {
        val result = LinkedHashMap<String, StoredReminder>()
        val raw = try {
            prefs(context).getString(KEY_REMINDERS, null)
        } catch (_: Throwable) {
            null
        } ?: return result
        if (raw.isBlank()) return result

        try {
            val arr = JSONArray(raw)
            for (i in 0 until arr.length()) {
                val obj = arr.optJSONObject(i) ?: continue
                val id = obj.optString("id").trim()
                if (id.isEmpty()) continue
                val title = obj.optString("title")
                val remindAt = obj.optString("remindAt")
                val repeatRule = obj.optString("repeatRule")
                result[id] = StoredReminder(
                    id = id,
                    title = title,
                    remindAt = remindAt,
                    repeatRule = repeatRule
                )
            }
        } catch (_: Throwable) {
            // 损坏的缓存直接忽略，后续 sync 会覆盖恢复
        }
        return result
    }

    private fun saveStoredLocked(context: Context, items: Map<String, StoredReminder>) {
        try {
            val arr = JSONArray()
            for (item in items.values) {
                arr.put(
                    JSONObject()
                        .put("id", item.id)
                        .put("title", item.title)
                        .put("remindAt", item.remindAt)
                        .put("repeatRule", item.repeatRule)
                )
            }
            prefs(context).edit().putString(KEY_REMINDERS, arr.toString()).commit()
        } catch (_: Throwable) {
            // 兜底，不崩溃
        }
    }
}

/**
 * 闹钟触发接收器：发系统通知（Android 13+ 无 POST_NOTIFICATIONS 权限时静默跳过），
 * 并推进重复提醒到下一次未来时间或移除已完成的一次性提醒。
 */
class ReminderReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context?, intent: Intent?) {
        if (context == null || intent == null) return
        try {
            val appCtx = context.applicationContext
            val taskId = intent.getStringExtra(ReminderScheduler.EXTRA_TASK_ID)?.trim().orEmpty()
            if (taskId.isEmpty()) return

            val persisted = ReminderScheduler.findStored(appCtx, taskId)
            val title = intent.getStringExtra(ReminderScheduler.EXTRA_TITLE)?.trim().orEmpty()
                .ifEmpty { persisted?.title?.trim().orEmpty() }
                .ifEmpty { "待办提醒" }
            val remindAt = intent.getStringExtra(ReminderScheduler.EXTRA_REMIND_AT)?.trim().orEmpty()
                .ifEmpty { persisted?.remindAt?.trim().orEmpty() }
            val repeatRule = intent.getStringExtra(ReminderScheduler.EXTRA_REPEAT_RULE)?.trim().orEmpty()
                .ifEmpty { persisted?.repeatRule?.trim().orEmpty() }

            // 1. 发通知（无权限时静默跳过，异常隔离以免阻塞重复推进）
            try {
                postNotificationIfPermitted(appCtx, taskId, title, remindAt, repeatRule)
            } catch (_: Throwable) {
                // 静默兜底
            }

            // 2. 处理重复推进或清理持久化清单
            ReminderScheduler.onReminderFired(appCtx, taskId, title, remindAt, repeatRule)
        } catch (_: Throwable) {
            // 绝不崩溃
        }
    }

    private fun postNotificationIfPermitted(
        context: Context,
        taskId: String,
        title: String,
        remindAt: String,
        repeatRule: String
    ) {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            val granted = ContextCompat.checkSelfPermission(
                context,
                Manifest.permission.POST_NOTIFICATIONS
            ) == PackageManager.PERMISSION_GRANTED
            if (!granted) return
        }

        val nm = context.getSystemService(Context.NOTIFICATION_SERVICE) as? NotificationManager
            ?: return
        if (!nm.areNotificationsEnabled()) return

        ReminderScheduler.ensureNotificationChannel(context)

        val notifId = ReminderScheduler.stableId(taskId)
        val openIntent = Intent(context, MainActivity::class.java).apply {
            flags = Intent.FLAG_ACTIVITY_NEW_TASK or
                Intent.FLAG_ACTIVITY_CLEAR_TOP or
                Intent.FLAG_ACTIVITY_SINGLE_TOP
            putExtra(ReminderScheduler.EXTRA_TASK_ID, taskId)
        }
        val contentPi = PendingIntent.getActivity(
            context,
            notifId,
            openIntent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )

        val bodyParts = ArrayList<String>(3)
        bodyParts.add("待办提醒")
        ReminderScheduler.parseRemindAt(remindAt)?.let { dt ->
            bodyParts.add(String.format(Locale.US, "%02d:%02d", dt.hour, dt.minute))
        }
        val rep = ReminderScheduler.repeatLabel(repeatRule)
        if (rep.isNotEmpty()) {
            bodyParts.add(rep)
        }
        val bodyText = bodyParts.joinToString(" · ")

        val notification = NotificationCompat.Builder(context, ReminderScheduler.CHANNEL_ID)
            .setSmallIcon(R.drawable.ic_bell)
            .setContentTitle(title)
            .setContentText(bodyText)
            .setPriority(NotificationCompat.PRIORITY_HIGH)
            .setCategory(NotificationCompat.CATEGORY_REMINDER)
            .setAutoCancel(true)
            .setShowWhen(true)
            .setContentIntent(contentPi)
            .build()

        nm.notify(notifId, notification)
    }
}

/**
 * 开机（以及时区/系统时间变更、App 覆盖更新、精确闹钟权限恢复）后重排本地持久化提醒。
 */
class BootReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context?, intent: Intent?) {
        if (context == null || intent == null) return
        try {
            when (intent.action) {
                Intent.ACTION_BOOT_COMPLETED,
                "android.intent.action.QUICKBOOT_POWERON",
                Intent.ACTION_MY_PACKAGE_REPLACED,
                Intent.ACTION_TIME_CHANGED,
                Intent.ACTION_TIMEZONE_CHANGED,
                "android.app.action.SCHEDULE_EXACT_ALARM_PERMISSION_STATE_CHANGED" -> {
                    ReminderScheduler.rescheduleAll(context.applicationContext)
                }
            }
        } catch (_: Throwable) {
            // 兜底，不崩溃
        }
    }
}
