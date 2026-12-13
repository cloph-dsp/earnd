package com.earnd.app.data

import com.earnd.app.data.entity.ListDensity
import com.earnd.app.data.entity.PuzzleKind
import com.earnd.app.data.entity.ResetPeriod
import com.earnd.app.data.entity.RewardMode
import com.earnd.app.data.entity.ThemeMode
import com.earnd.app.domain.DateFormatPref
import com.earnd.app.domain.TimeFormatPref
import com.earnd.app.domain.UnlockCap
import java.time.DayOfWeek
import java.time.LocalDate

/** Maps [Settings] to and from flat string key/values stored in the `setting` table. */
internal object SettingsCodec {
    fun encode(s: Settings): Map<String, String> = buildMap {
        put("resetPeriod", s.resetPeriod.name)
        put("rollingExpiryHours", s.rollingExpiryHours.toString())
        put("weekStartsOn", s.weekStartsOn.name)
        put("allDoneUnlock", s.allDoneUnlock.toString())
        put("hardMode", s.hardMode.toString())
        put("weakenCooldownMin", s.weakenCooldownMin.toString())
        put("bedtimeEnabled", s.bedtimeEnabled.toString())
        put("bedtimeStartMin", s.bedtimeStartMin.toString())
        put("bedtimeEndMin", s.bedtimeEndMin.toString())
        put("bedtimeGraceMin", s.bedtimeGraceMin.toString())
        put("vacationFromDay", s.vacationFromDay?.toString() ?: "")
        put("vacationToDay", s.vacationToDay?.toString() ?: "")
        put("defaultTaskRewardMin", s.defaultTaskRewardMin?.toString() ?: "")
        put("quietStartMin", s.quietStartMin.toString())
        put("quietEndMin", s.quietEndMin.toString())
        put("blockingEnabled", s.blockingEnabled.toString())
        put("segmentMode", s.segmentMode.toString())
        put("morningStartMin", s.morningStartMin.toString())
        put("afternoonStartMin", s.afternoonStartMin.toString())
        put("eveningStartMin", s.eveningStartMin.toString())
        put("rewardMode", s.rewardMode.name)
        put("defaultHabitRewardMin", s.defaultHabitRewardMin.toString())
        put("photoRequiredDefault", s.photoRequiredDefault.toString())
        put("morningNudgeEnabled", s.morningNudgeEnabled.toString())
        put("morningNudgeMin", s.morningNudgeMin.toString())
        put("dailyReportEnabled", s.dailyReportEnabled.toString())
        put("dailyReportMin", s.dailyReportMin.toString())
        put("windDownEnabled", s.windDownEnabled.toString())
        put("themeMode", s.themeMode.name)
        put("unlockCapMin", s.unlockCapMin?.toString() ?: "")
        put("borrowCapMin", s.borrowCapMin.toString())
        put("reserveMax", s.reserveMax.toString())
        put("removalPuzzle", s.removalPuzzle.name)
        put("listDensity", s.listDensity.name)
        put("dateFormat", s.dateFormat.name)
        put("timeFormat", s.timeFormat.name)
        put("comebackBonus", s.comebackBonus.toString())
        put("dayStartWeekdayMin", s.dayStartWeekdayMin.toString())
        put("dayStartWeekendMin", s.dayStartWeekendMin.toString())
        put("laterWeekendStart", s.laterWeekendStart.toString())
        put("ringSec", s.ringSec.toString())
        put("alarmVolumePct", s.alarmVolumePct.toString())
        put("gentleStart", s.gentleStart.toString())
        put("offDayEpochDay", s.offDayEpochDay?.toString() ?: "")
        put("offDayWeekdays", s.offDayWeekdays.sorted().joinToString(","))
        put("nagCapPerDay", s.nagCapPerDay?.toString() ?: "")
        put("wakeStartDay", s.wakeStartDay?.toString() ?: "")
        put("wakeStartedAt", s.wakeStartedAt?.toString() ?: "")
        put("wakeGate", s.wakeGate.toString())
        put("passes", s.passes.toString())
    }

    fun decode(m: Map<String, String>): Settings {
        val d = Settings()
        fun int(k: String, def: Int) = m[k]?.toIntOrNull() ?: def
        fun bool(k: String, def: Boolean) = when (m[k]?.lowercase()) {
            "true", "1" -> true
            "false", "0" -> false
            else -> def
        }
        fun optLong(k: String, def: Long?) = m[k]?.let { it.toLongOrNull() } ?: if (k in m) null else def
        fun optInt(k: String, def: Int?) = m[k]?.let { it.toIntOrNull() } ?: if (k in m) null else def
        // A day that cannot be formatted must not be stored; drop it to null.
        fun saneDay(v: Long?) = v?.takeIf { it in LocalDate.MIN.toEpochDay()..LocalDate.MAX.toEpochDay() }
        return Settings(
            resetPeriod = m["resetPeriod"]?.let { v -> ResetPeriod.entries.find { it.name == v } } ?: d.resetPeriod,
            rollingExpiryHours = int("rollingExpiryHours", d.rollingExpiryHours).coerceIn(1, Settings.MAX_ROLLING_EXPIRY_HOURS),
            weekStartsOn = m["weekStartsOn"]?.let { v -> DayOfWeek.entries.find { it.name == v } }?.takeIf { it in setOf(DayOfWeek.MONDAY, DayOfWeek.SATURDAY, DayOfWeek.SUNDAY) } ?: d.weekStartsOn,   // only the chips the UI offers
            allDoneUnlock = bool("allDoneUnlock", d.allDoneUnlock),
            hardMode = bool("hardMode", d.hardMode),
            weakenCooldownMin = int("weakenCooldownMin", d.weakenCooldownMin).coerceIn(1, 1440),
            bedtimeEnabled = bool("bedtimeEnabled", d.bedtimeEnabled),
            bedtimeStartMin = int("bedtimeStartMin", d.bedtimeStartMin).coerceIn(0, 1439),
            bedtimeEndMin = int("bedtimeEndMin", d.bedtimeEndMin).coerceIn(0, 1439),
            bedtimeGraceMin = int("bedtimeGraceMin", d.bedtimeGraceMin).coerceIn(0, 15),
            vacationFromDay = saneDay(optLong("vacationFromDay", d.vacationFromDay)),
            vacationToDay = saneDay(optLong("vacationToDay", d.vacationToDay)),
            // 600 here clamps a setting, not a mint: HabitProgress.MAX_REWARD_MINUTES bounds payouts — conscious non-dedup.
            defaultTaskRewardMin = optInt("defaultTaskRewardMin", d.defaultTaskRewardMin)?.coerceIn(0, 600),
            quietStartMin = int("quietStartMin", d.quietStartMin).coerceIn(0, 1439),
            quietEndMin = int("quietEndMin", d.quietEndMin).coerceIn(0, 1439),
            blockingEnabled = bool("blockingEnabled", d.blockingEnabled),
            segmentMode = bool("segmentMode", d.segmentMode),
            morningStartMin = int("morningStartMin", d.morningStartMin).coerceIn(0, 1439),
            afternoonStartMin = int("afternoonStartMin", d.afternoonStartMin).coerceIn(0, 1439),
            eveningStartMin = int("eveningStartMin", d.eveningStartMin).coerceIn(0, 1439),
            rewardMode = m["rewardMode"]?.let { v -> RewardMode.entries.find { it.name == v } } ?: d.rewardMode,
            defaultHabitRewardMin = int("defaultHabitRewardMin", d.defaultHabitRewardMin).coerceIn(0, 600),
            photoRequiredDefault = bool("photoRequiredDefault", d.photoRequiredDefault),
            morningNudgeEnabled = bool("morningNudgeEnabled", d.morningNudgeEnabled),
            morningNudgeMin = int("morningNudgeMin", d.morningNudgeMin).coerceIn(0, 1439),
            dailyReportEnabled = bool("dailyReportEnabled", d.dailyReportEnabled),
            dailyReportMin = int("dailyReportMin", d.dailyReportMin).coerceIn(0, 1439),
            windDownEnabled = bool("windDownEnabled", d.windDownEnabled),
            themeMode = m["themeMode"]?.let { v -> ThemeMode.entries.find { it.name == v } } ?: d.themeMode,
            unlockCapMin = UnlockCap.canonical(optInt("unlockCapMin", d.unlockCapMin)),
            // Fresh installs default on; a legacy document predating the key stays off until opted in.
            borrowCapMin = int("borrowCapMin", if (m.isEmpty()) d.borrowCapMin else 0).coerceIn(0, 120),
            // The purse keeps minutes rather than granting them, so it defaults on for existing installs.
            reserveMax = int("reserveMax", d.reserveMax).coerceIn(0, 30),
            removalPuzzle = m["removalPuzzle"]?.let { v -> PuzzleKind.entries.find { it.name == v } } ?: d.removalPuzzle,
            listDensity = m["listDensity"]?.let { v -> ListDensity.entries.find { it.name == v } } ?: d.listDensity,
            dateFormat = m["dateFormat"]?.let { v -> DateFormatPref.entries.find { it.name == v } } ?: d.dateFormat,
            timeFormat = m["timeFormat"]?.let { v -> TimeFormatPref.entries.find { it.name == v } } ?: d.timeFormat,
            comebackBonus = bool("comebackBonus", d.comebackBonus),
            dayStartWeekdayMin = int("dayStartWeekdayMin", d.dayStartWeekdayMin).coerceIn(0, 1439),
            dayStartWeekendMin = int("dayStartWeekendMin", d.dayStartWeekendMin).coerceIn(0, 1439),
            laterWeekendStart = bool("laterWeekendStart", d.laterWeekendStart),
            ringSec = int("ringSec", d.ringSec).coerceIn(1, 600),
            alarmVolumePct = int("alarmVolumePct", d.alarmVolumePct).coerceIn(10, 100),
            gentleStart = bool("gentleStart", d.gentleStart),
            offDayEpochDay = saneDay(optLong("offDayEpochDay", d.offDayEpochDay)),
            offDayWeekdays = m["offDayWeekdays"]?.split(",")?.mapNotNull { it.toIntOrNull() }?.filter { it in 1..7 }?.toSet() ?: d.offDayWeekdays,
            nagCapPerDay = optInt("nagCapPerDay", d.nagCapPerDay)?.coerceIn(0, 20),
            wakeStartDay = saneDay(optLong("wakeStartDay", d.wakeStartDay)),
            wakeStartedAt = optLong("wakeStartedAt", d.wakeStartedAt)?.takeIf { it in 946_684_800_000L..4_102_444_800_000L },
            // An absent key means the document predates the gate (a new install saves nothing): an
            // upgrade must not put a full-screen question in front of someone who never chose it.
            wakeGate = bool("wakeGate", if (m.isEmpty()) d.wakeGate else false),
            passes = bool("passes", d.passes),
        )
    }
}
