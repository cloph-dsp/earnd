# Changelog

## 0.2.0 — unreleased (2026-12-13)

The economy became honest and the app stopped lying to itself. Three months of daily use were read
back out of the phone's own database and the rules were re-argued from that evidence.

### Earning and spending
- **Metering is the model.** A leisure app counts minute by minute while it is used; there is no
  purchase step. Fixed passes became opt-in and off by default.
- **Idle metering**: two minutes without a touch pause the charge, so an app left open on a table
  costs nothing. Video players (YouTube, Netflix, VLC, Plex, …) keep counting, because watching is
  using. The overlay says "paused" instead of freezing.
- **A started pass costs at least one minute.** A mistap that runs for seconds no longer refunds the
  whole pass. Turning the screen off ends a running pass and returns its unused minutes.
- **The reserve**: a third of the minutes that would expire is kept, capped by a setting and by a
  third of the last seven days of net earnings, spent last, and drained to zero by the end of the
  user's own week.
- **Credit is on at 15 min by default** (0 = off, up to 120), refused in hard mode and, with the day
  gate on, until the day starts (not on a day off or on vacation), and only ever advanced into a
  shortfall the user can see on the screen that offers it.

### The day
- **The wake gate is opt-in** and asks instead of assuming: "start the day" anchors the wake time,
  and habit reminders can be set relative to it.
- **The all-done unlock is a bounded window** from the moment the day is completed (the unlock cap,
  60 min by default), not "until midnight"; extra check-ins do not extend it.

### Habits, tasks, focus
- Every check-in announces what it paid; a check-in that pays nothing says so instead of staying
  silent.
- Habit detail shows last-7 completion and a decaying strength score that never pays minutes.
- Timed habits: the tick records a session done away from the phone, the chip runs the timer; both
  pay the same configured reward.
- Task focus pays at most a minute per focused minute and never completes the task.
- Stopwatch sessions pay the same rounding as countdowns (no more lost fractional minutes).

### Alarms and notifications
- **A task rings only when its alarm is on.** The planner no longer invents an alarm for a task with
  no configuration; turning the switch off now means silence, and a repeating task carries its
  alarm settings to the next occurrence.
- **Notification ids no longer collide**: the heads-up reminder band sits far above the focus timer
  and the morning/report nudges, and two items can never share an id.
- A habit reminder set by hand still rings inside quiet hours — the settings copy now says so.
- A reminder never takes the screen from an app in the foreground; it rings as a heads-up instead.

### Widgets
- Habit widgets show today's due habits only; a rest-day cell reads "-" and taps through to Today
  without earning anything. Names are measured to the cell instead of clipping mid-glyph.

### Settings, stats, copy
- Rolling expiry is a continuous 1–336 h choice; the slider and the codec agree.
- Chips keep an out-of-list stored value on screen instead of lighting nothing.
- Stats read the whole week instead of its last thousand rows; "paid by" nets undone tasks and shows
  the all-done bonus; a "when you started the day" line describes the pattern without scoring it.
- Settings copy was audited against the code: onboarding, the rates panel, the passes hint, the nag
  cap, the daily report, the hard-mode note and the PT grace wording now describe what actually
  happens.
- The paused-guard row opens Accessibility settings directly instead of dead-ending on an
  all-green permissions page.

### Under the hood
- Ledger indices (`expiresAt`, `kind+at`) via schema v16, so the guard's balance read stops scanning
  the whole history on every event.
- Weekly figures are time-bounded, not row-capped; the daily report reads its own day.
- Backup restores insert parents before children inside one transaction and refuse pre-v7 documents.
- Remote settings validation accepts the reward defaults the phone itself allows.
