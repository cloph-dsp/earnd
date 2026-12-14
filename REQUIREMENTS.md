# Earnd — product requirements (clean-room source of truth)

This document is the ONLY behavioral input for the open-source Earnd codebase. It is written from the
author's own needs and decisions. Implementers must not consult decompiled code, specs derived from
other apps, or any third-party proprietary material. Ideas below are described in our own words; all
names, constants, data layouts and code structure are to be designed independently.

## 1. Purpose
Earnd is an open-source (GPL-3.0) Android app for people with ADHD/executive dysfunction. It does not
just remind; it makes doing the boring thing the path of least resistance by putting a tangible,
immediate consequence on leisure apps. Local-first, offline, no account, no cloud, no analytics, no paid
tier.

## 2. Core mechanism: earned screen time
- The user picks "leisure" apps (and optionally websites). By default these are locked.
- Completing habits and tasks earns minutes of leisure time. The user spends earned minutes by starting
  an unlock session; while a session runs, leisure apps are open; when it ends, they lock again.
- Earned balance resets on a period the user picks (daily, weekly, or rolling expiry — the default). Balance never carries past the
  reset.
- "All done today" reward: when every habit scheduled for today is complete, leisure apps unlock for a
  bounded window from the completion instant: the all-done fallback window (60 minutes by default) or until midnight,
  whichever comes first (configurable on/off). Overflow check-ins after completion do not extend it.
- Hard mode: stricter rules, more resistance to impulsive changes (e.g. cannot spend minutes manually; leisure opens only via an all-done, segment,
  nothing-scheduled or bedtime-grace unlock; settings that weaken blocking require a cooldown/confirmation delay).
- Bedtime lock: a configurable nightly window during which leisure apps are locked regardless of
  balance; a short one-off grace (couple of minutes) is allowed.
- Vacation mode: pauses blocking and streak accounting between two dates.
- Days with nothing scheduled do not lock the phone, except during bedtime or while a focus session runs.
- Essential apps are NEVER blockable: phone/dialer, SMS/messaging defaults, emergency, maps/navigation
  defaults, system settings, this app, launcher, system UI, permission controller. Provide a whitelist
  UI the user can extend.
- Blocking is implemented with an AccessibilityService that detects the foreground app (and browser
  address bar for websites) and shows a full-screen "locked" screen listing what can be done to earn
  time, with a one-tap path into check-in. Exit goes to the home screen.
- Metering is the default charging model for ALL leisure apps and sites: each is metered at 0/25/50/75/100 %
  (default 100 %; former FULL apps migrated to 100 %). The balance is debited only while that app is in the
  foreground AND the screen is on and unlocked AND no call is in progress (telephony state or in-call /
  in-communication audio mode). Notification shade and keyboard over the app keep counting; a picture-in-picture
  window of a leisure app counts at its rate; in split-screen a visible leisure window counts (one charge at a
  time: the highest rate). Accounting is event driven (window change, screen on/off, user present) at second
  resolution, fractions carried over (persisted), debited through the time bank (FIFO / rolling expiry). When the
  balance reaches 0 while counting, the lock screen shows at once (an in-process timer is set for the predicted
  zero time, or the next lot expiry).
- Idle metering: a metered app is charged only while it is being used. Any touch, scroll or text entry inside it refreshes the activity stamp; after two minutes with none, counting pauses and the overlay
  says so instead of showing a frozen countdown, so an app left open on a table costs nothing. Video players
  (YouTube, YouTube Music, TikTok, Netflix, Prime Video, Disney+, Max, Twitch, VLC, Plex, MX Player, Google TV)
  are exempt: a video that plays by itself is being watched. Bringing the app back to the foreground, or any
  touch, resumes counting.
- Gate: opening a leisure app/site without a counting grant shows a confirmation ("<App>, 23 min left, counts at
  50 % while open") with "Open (start counting)", "Back to home" and the same earn rows. A fixed-pass option
  appears only when passes are enabled (off by default, §2 below). Accepting grants that app/site; after leaving
  it the grant lasts 2 minutes (return within 2 min = no re-confirm). Balance 0 shows the lock screen instead.
- Overlay while counting: a small draggable pill (about 22 dp, mono 10 sp, e.g. "23:41 \½" = real time left at the
  current rate, no app name; long-press shows the name) in an accessibility overlay window; amber, red in the last
  2 minutes, one short vibration at 1 minute left. Drag snaps to the nearest side edge; tap collapses to a ~12 dp
  dot / expands; position remembered per app. It only covers its own pixels and goes away when leaving the app or
  when the screen turns off.
- Fixed passes are opt-in and off by default. With passes off, a leisure app counts minute by minute while it is
  used and the lock screen appears when the balance reaches zero; there is no purchase step. With passes on, the
  Today card offers 5/10/15/30/60 min passes (bounded by balance) and the gate keeps its fixed-pass option. While
  a pass is active nothing is metered. A started pass costs at least one minute: declining it is free, starting it
  is not (a mistap that runs for seconds costs 1, not the whole pass). Turning the screen off or leaving the phone
  idle ends a running pass and returns its unused minutes through the ordinary refund path, so a pass never burns
  by the clock. Hard mode disables metering (only all-done / segment unlocks, as before). Bedtime and focus
  apply as for any leisure app. Settings > Blocking > apps list has a "Charging" selector per leisure app; the
  Today card notes apps charged at other than 100 %. Lowering a rate is a weakening (puzzle and hard-mode cooldown
  on the phone, refused remotely: `rules.set_charging` only goes stricter). Remote `status` reports
  `counting {pkg, rate, since}`; balance cannot be changed remotely.
- Rolling expiry is a continuous 1–336 h choice (slider, whole hours); `settings.tighten
  rollingExpiryHours=<lower>` works remotely. There is no fixed menu of hours.
- Credit (rolling mode, `borrowCapMin`, **default 15** for new installs — a stored `0` survives an
  upgrade, because every edit persists every key; `0` = off; UI choices 0/15/30/60/120 (the codec
  accepts any 0..120); raising it is a weakening and the remote can only lower it): the bank may advance
  unearned minutes when it cannot cover a session, but the credit line never advances past the cap and the
  next earnings pay the debt before anything banks. Undoing a check-in whose minutes were already spent can leave a
  debt larger than the cap (those minutes are clawed back, not forgiven); it blocks new credit until repaid. Credit
  is phone-only (`settings.tighten borrowCapMin=<lower>` allowed, higher refused). A session records
  `borrowedMinutes`, so ending it early repays credit before returning anything to a lot, minting a fresh lot when
  the spend itself was made outside rolling. Leaving rolling keeps the debt visible and dormant (earnings there
  bank normally); returning to rolling collects it from the carried minutes, except the share a running pass
  repays when it ends. Each collection writes a positive `BORROW` row, which Stats ignores (its borrowed figure
  counts the live debt).
  Reserve (every reset mode, `reserveMax`, default 20, `0` = off): every base lot dies at the midnight
  after it was earned, and when base minutes expire unspent, one minute in five is kept in a `RESERVE`
  lot that lives seven days from when it was kept; the rest is really gone. Only base kinds feed it
  (`EARN_HABIT`/`EARN_TASK`); bonus kinds (`EARN_BONUS`, `COMEBACK`) never salvage, whatever the hour.
  The purse never holds more than `reserveMax`, nor more than a fifth of the last seven days of net
  earnings (an undo lowers the budget, not only the balance); minutes beyond the cap stay counted in the
  carry and fill the purse when room frees. It is spent after every other lot. The lock screen says how
  many reserve minutes a pass draws (`blocking_using_reserve`); the Today card shows it (`home_bank_reserve`).
  Reserve minutes are locked until the day has started — the wake gate begun, a first earning today, or
  the configured day-start time, whichever comes first (`TimeBank.reserveLocked`) — whether or not the
  wake gate itself is enabled; today's own earnings spend from the moment they land.
  Credit and lending also wait for the day: with the wake gate on and the day not started, the credit portion of `open()` is refused
  (`wake_gate_pending` when nothing is banked) and the balance reports no credit line.
- Habit flag "Reward beyond target" (default on = +50 % overflow rule, rounded up so a one-a-day habit
  actually reaches +50 %). Off: check-ins beyond `timesPerDay` are
  recorded but earn 0. Remote `over_target_reward=off` allowed, `on` phone-only.
- Tasks earn minutes only if the task has a reward set (default reward configurable); tasks never lock
  the phone on their own.

## 3. Habits
- Unlimited habits. Name, icon, color, times per day, schedule (every day / chosen weekdays / every N
  days), optional time-of-day segment (morning/afternoon/evening) or none (flexible), optional
  quantity target with unit, minutes earned per check-in.
- Check-in: quick tap, or photo-required (camera capture is the commitment device; no AI verification).
- Undo a check-in (reverses the minutes it earned).
- History per habit; streaks kept minimal (no heavy gamification).
- Timed focus habits (optional focus length, 1-240 min, e.g. "Read 20 min"): the row's chip becomes
  "Start N min" and the timer's completion is the check-in. The row's tick still records a session done
  away from the phone (the tick means "this happened", the chip means "run it now"); with several
  lengths the tick asks which one. Starting opens a full-screen timer (habit name, countdown, progress
  ring, Cancel; also
  over the lock screen). While it runs every app except Earnd, essentials (dialer/in-call, SMS, emergency,
  maps, system UI) and the user's always-open apps is sent back to the timer; the launcher and Settings
  are too. Unlock sessions are suspended meanwhile. Cancel asks first ("Cancel and lose 12 min of
  progress?") and credits nothing; the next start counts from zero. Calls do not stop the timer. At the
  end: short chime + vibration, an ordinary check-in (normal reward), a "Name: N min done" notice, and
  apps unblock. An ongoing notification shows the countdown; its Cancel opens the confirmation. The
  session survives process death and reboot. Remote/CLI may set `focus_min=N` but never start a session.
- Focus duration options: a timed habit may offer several lengths (e.g. 10/20/30 min), each with its own
  reward (default scales linearly from the habit reward per main focus minute; editable). Starting with
  more than one option shows a quick picker (Today, Habits, detail; the 1x1 widget opens the app picker).
  Editor: "Durations" chips plus a reward field per chip.
- Open-ended focus ("stopwatch", e.g. music practice): a count-up timer with the same full-screen lock
  and blocking rules, with Finish (no penalty) and Cancel (nothing credited). Finish credits one check-in
  worth round(counted minutes x rate) (rate per habit, default 0.5 earned min per focused min; counted
  minutes optionally capped). Sessions shorter than the minimum (default 5 min, 0 = none) earn nothing
  and do not check in. Persists across process death/reboot. Rows show a live "Practising · 23:10".
- Comeback bonus (Settings toggle, default on; turning it on counts as weakening): after N missed
  scheduled occasions (TIMES_PER_WEEK: missed whole weeks), the first earning check-in earns an extra
  base x min(1, 0.25 x N), rounded, as a separate COMEBACK ledger entry reversed by undo. A lapse ends at
  any day the habit was complete or earned, so it pays once; vacation days are skipped. Since bonus <= base
  <= k x base, skipping k occasions then returning always earns strictly less than never skipping. Rows
  show a mono "×1.5 comeback" badge while pending; the check-in confirmation shows the extra minutes.
  Only in per-check-in reward mode.

## 4. Tasks
- Separate entity from habits: title, notes, optional due date (+ optional time), priority, subtasks,
  flexible recurrence (RRULE subset: every N days/weeks/months/years, chosen weekdays, weekdays-only,
  day of month incl. last day, Nth weekday e.g. "last Friday", yearly; from due date or after completion;
  ends never / until a date / after N times; skip an occurrence), optional reward minutes,
  per-task alarm settings (see §5). Completing a recurring task creates the next occurrence.
- Overdue recurring tasks never get stuck: an unfinished past occurrence of a recurring task rolls
  forward automatically to the next valid occurrence.
- Focusing on a task pays at most one minute per focused minute (`min(rewardMinutes, focus length)`),
  and never completes it; the reward is judged worth having, not a way to cash a long reward with a
  one-minute timer.
- Views: Overdue, Today, Upcoming, No date, Completed.

## 5. Alarms and nagging (ADHD-specific, learned from years of failed systems)
- The notification is the product: it must tell the whole story at a glance.
- One consolidated "pending" notification (replaced, not stacked; removed when nothing is pending).
  Each pending item is its own action ("Done: <item>"); no generic buttons to match against text.
- Ordered by how many times an item has been nagged (most ignored first); header shows short labels
  with counts.
- Default cadence: first nag 10 min after due, then progressively spaced (e.g. 15, 25, 40, 60, 90, 120,
  180, 240 min). Quiet hours (default 00:00–08:00). Items more than a week overdue, or after 6 unanswered nags,
  collapse into at most one daily digest.
- Per item (task, habit reminder) the user can customize: alarm times (at due and/or offsets before),
  style (silent / notification / full-screen alarm that keeps ringing), nagging (off / progressive /
  fixed every N min, optional max), sound and vibration.
- Snooze exists ONLY on the full-screen alarm, with a duration chosen from 10–120 min and a configurable max count
  (default 2). The consolidated notification has no snooze: ignoring it is the snooze.
- Native Android mechanisms: exact alarms, full-screen intents, high-importance channels, re-arm on
  boot / app update / time or timezone change, prompt for battery-optimization exemption.
- Works fully offline.

### 5.1 The wake gate (the day starts when the user says so)
- Waking time is not fixed: the first unlock after 04:00 asks whether the day has begun instead of assuming
  it has. "Start the day" records the moment; "Not yet" only hides the screen, which returns on the next
  unlock. A day key with a 04:00 boundary means a 01:00 unlock still belongs to last night.
- Habit reminders with a clock time stay silent until the day is started, so a 07:00 habit cannot ring over
  the alarm clock. Starting the day re-plans alarms immediately.
- A habit reminder may instead be set to N minutes after the day starts ("right after", 3, 5, 10, 15, 30,
  45, 60), with the usual "minutes before" offsets subtracting from it. Those reminders are anchored to the
  stored start moment, so they survive reboots and only fire on a day that was actually started.
- Tasks with explicit due times are untouched: they are commitments, not morning habits.
- The gate is **off until the user turns it on** (opt-in, and turning it off is a weakening in hard mode): a fresh
  install never blocks on a question the user did not ask, and a settings document written before the gate existed
  restores with it off. It is skipped on vacation and off days, during a phone call, and while an Earnd alarm
  rings. The Today screen shows a "The day has not started" row with a Start action while it is pending, and
  credit waits for the start (see §2).

## 6. Widgets
- (The 1x1 lock widget was removed; the overlay and the Today card show the balance.)
- 1x1 habit widget: one habit, showing only whether it is due today. Tap opens the check-in flow (photo, focus
  picker) for a due habit; a habit that is not due today (off-day, week not scheduled, quota already met shows
  its count) renders a muted rest state ("-", no progress bar) and taps through to Today without earning anything.
  A week strip of cells (4xN) follows the same rule per cell.
- 4x2 tasks widget: pending tasks (overdue/today first) with a checkbox per task; tap opens the task;
  "+" adds.

## 7. Remote management by a local agent (adb over a private network)
- A command interface reachable only from the adb shell (protected by a permission that only the shell/
  system hold), returning JSON. Read and manage habits and tasks, read lock status and balance.
- Forbidden remotely: unlocking, changing balance, changing blocked apps, disabling blocking, loosening
  bedtime/vacation.
- Ship a Linux CLI wrapper and an agent skill (Hermes Agent format) in tools/.

## 8. Privacy
- All data on-device. Photos stored in app-private storage. No network permission needed except none;
  no analytics.

## 9. Non-goals
Notification-only design; rigid schedules; heavy gamification; AI for its own sake; multi-service
architecture; tasks blocking the phone indiscriminately.

## 10. Additional features (parity pass, 2026-10-31)
Described in our own words; design independently.
- Habits: custom icon (pick from a built-in icon set) and color; optional quantity target with unit
  (e.g. 2 L, 20 pages) where check-ins add amounts; manual reordering of habits; archive/unarchive with
  an archived list; per-habit reminders on chosen weekdays with optional custom message.
- Day segments: optional "segment mode" where finishing all habits of the current segment (morning /
  afternoon / evening, with configurable start times) unlocks leisure apps until the next segment.
- Reward behavior setting: minutes per check-in (global default + per-habit override), or "only when
  everything is done".
- Photo-required as a global default for new habits ("I promise to prove it" commitment toggle), plus
  per-habit override.
- Morning nudge: optional daily notification at a chosen time summarizing today's habits, with a small
  rotating set of short original messages.
- Wind-down nudge: optional notification 30 minutes before the bedtime lock, naming one core habit
  still open and what finishing it pays. It stays silent inside quiet hours, within an hour of the
  daily report, and when every core habit is already done. Off by default; enabling it opts nothing
  else in.
- Daily report: optional evening notification with what was done/missed and leisure time used.
- Screen-time report screen: using Usage Access (optional permission), show today's most-used apps and
  an hour-by-hour bar chart of phone use, plus earned vs spent minutes.
- Habit detail: calendar/history of check-ins, current and best streak, last-7 scheduled completion,
  and a decaying strength score that never pays minutes.
- Stats: a "when you started the day" line — the median start time over the last weeks and half the
  interquartile spread, with the day count it was measured over. Fewer than five started days shows nothing.
  It is a description, never a score or a target, and it is computed from the stored start-of-day moments.
- "Blocking is off" safeguard: if the accessibility service gets disabled (or after an app update
  resets it), post a persistent notification that opens the right settings screen, and remind again
  after ~30 minutes if still off. A second row covers the subtler case — the service is listed as enabled but
  is not running in this process (a stale binding): it says so and opens the Accessibility settings page
  directly, because the app's own permissions page would show everything green.
- Task focus pays a minute per focused minute and never completes the task (§4); archived habits still pay
  a stopwatch session that was already running when they were archived.
- Onboarding includes a short "how it works" explainer, and OEM battery guidance (detect common
  aggressive manufacturers — e.g. Xiaomi, Samsung, Nothing, OnePlus, Huawei — and show the specific
  steps to set battery to unrestricted).
- Theme: system / light / dark selector.
- Restricted-settings guidance: on Android 13+, sideloaded apps must "Allow restricted settings" in App
  info before the accessibility service can be enabled; onboarding must explain this with a button to
  App info.
- Unlock window: optional cap on each unlock session (off, 15–45 min in 5-min steps); unused earned
  minutes stay in the balance for the next session.
- Removal friction ("puzzle lock"): optional challenge before removing a blocked app/website or
  weakening blocking — none / solve a short arithmetic problem / type out a displayed sentence exactly.
- Backup: export all data to a JSON file (Storage Access Framework) and import it back; "clear all data"
  with confirmation.
- Habit list density option: compact or comfortable rows.
