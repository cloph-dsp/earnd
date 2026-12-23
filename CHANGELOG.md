# Changelog

## 0.2.1 — unreleased (2026-12-13)

### Calls and remote (2026-12-23)
- Nothing takes the screen or makes noise while a phone or VoIP call is ringing or going on: lock, gate,
  focus and morning screens wait, a ringing alarm holds and resumes after the call, and the focus chime
  is skipped. Before, the phone-state checks needed a permission Earnd does not hold and never fired.
- Release builds ship the adb remote receiver again (it was stripped in cycle 31, which left `earnd-cli`
  with no reply). It is still adb-only and off until turned on in Settings.

### Notifications and alarms
- **Switching a task's alarm off also silences its nag**: a pending nag whose alarm row is gone (or
  has nothing enabled) resolves instead of prompting forever.
- **Upcoming reminders are keyed by tag**, so numeric notification ids can never overflow into
  another item's reminder as task ids grow.
- **Wind-down nudge** (opt-in, off by default): one notification 30 minutes before the bedtime lock
  naming a core habit still open; silent in quiet hours, near the daily report, or when the day is
  already done.
- A remote `nag=off` can no longer create an alarm that rings at due; orphan alarm rows are deleted
  with their task.

### Remote and backup
- Remote commands run one at a time, so two parallel check-ins cannot both close the day.
- `habits.list`/`habits.get` report quantity habits complete in the same units as the phone.
- Restoring a backup no longer re-opens the adb remote surface, and a wipe or restore sweep removes
  proof photos the restored ledger no longer references.
- Duplicate ids in a backup now abort loudly instead of silently overwriting a row.

### Metering and screens
- Idle metering now rests on proof of a person: touch, scrolling, or typing in an editable field.
  Programmatic text updates and auto-focus no longer keep an untouched app charging.
- The focus dial scrolls in landscape; the habit-detail figures fit a 360dp screen; habit detail
  also shows how consistent the habit's usual time of day is.
- Destructive controls are neutral — the confirmation dialog carries the weight, and a disabled
  button finally looks disabled. Deleting a saved subtask asks first.
- Backup failures name the error instead of printing "null"; the permissions blurb no longer
  invents an overlay permission.

### Upgrades
- Minutes already banked convert once, visibly: rolling lots are clamped to the next midnight, a
  daily/weekly balance becomes a same-sized reserve lot (up to its cap) and Home says how much was
  kept and how much expired. Nothing is wiped silently.
- A fresh install starts with no credit line; a stored `borrowCapMin` keeps whatever value it has.

### Cycle 14 fixes (2026-12-13)
- The wind-down nudge now needs the bedtime lock on: enabling it alone goes inert (the toggle waits
  for the lock), and it stays silent on vacation days. Settings summaries now admit the wind-down
  and reserve controls.
- Deleting a habit deletes its proof photos; a captured photo whose check-in hand-off fails is
  removed instead of orphaned.
- A remote command that times out cancels instead of answering "internal".
- Notification alarms re-arm when settings change remotely, without opening the settings screen;
  the midnight widget worker also re-arms on boot.
- A restore that has committed can no longer report failure for its tail steps, and the meter
  forgets its pre-restore carry. The DELETE gate forgives case.
- Idle metering tradeoff, named: keyboard/switch focus-only navigation no longer proves a person
  is present (focus events were programmatic too often); scrolling, tapping or typing still do.
  Device check pending.

### Cycle 15 fixes (2026-12-13)
- Restoring an older backup onto a fresh install no longer fails on columns the backup predates:
  the restore fills NOT NULL columns the rows lack with their type's zero.
- A task's reward is paid once, across the tick and the focus timer combined (the ledger net caps
  the second payer). Completing after a partial focus session pays only the rest.
- The photo check-in screen now waits for the check-in to settle: failure keeps you on the capture
  screen with a message instead of popping home and discarding the photo. App start also sweeps
  capture orphans older than a minute.
- Stats "Paid by" sums to Earned even after a habit is deleted, with its own "Deleted habits" row;
  the share text gates the expired figure exactly like the screen.
- Cue consistency now measures the first tap of each day and ignores backfilled rows.
- Onboarding names the wake gate as opt-in; saved-subtask delete looks like delete (and says so to
  TalkBack); today's task rows show their due minute.
- A held schema alignment (v17) is prepared in PLAN-CYCLE15 Lane 1b and lands with its device
  migration test on Tuesday; until then the restore fill above carries the protection.

### Cycle 16 fixes (2026-12-13)
- The settings store is locked: concurrent edits can no longer lose each other's keys, and a queued
  hard-mode weakening can no longer be cancelled by a race. The weekly start day joining the
  weakening gates means moving it no longer delays the weekly reset for free; adding a day off
  joins the gates too (removing one stays instant).
- Stats: an undone check-in no longer drags the habits total by its comeback bonus — the undo is
  attributed to the bonus first, per check-in.
- The photo check-in settles one at a time: a second capture during settle is discarded, and
  back/cancel do nothing until the check-in lands.
- A deleted task's leftover focus session pays nothing instead of writing an orphan reward.
- The lock screen tells the truth: with the all-done unlock off, hard mode no longer promises an
  opening; the earn hint names the shortfall; a used bedtime grace is not offered again; the
  screen scrolls on short displays.
- Backup restore no longer invents empty text for missing columns — a future column without a
  default now fails loudly instead of crash-looping.
- Widgets are readable on every habit color in the light theme; the PT borrow verb is one verb
  everywhere.

### Cycle 17 fixes (2026-12-13)
- The settings lock (cycle 16) could deadlock process-wide when a period change raced a balance
  collector holding the bank transaction. Period-change notes now drain from a FIFO queue with no
  lock held across the listener; the two gate tests fail by timeout on the old code and pass on the
  fix. Device smoke on the Tuesday list.
- The `earnd://` deep links no longer open from a browser: only this app's own widgets, lock
  screen and notifications can fire them now. Every check-in entry point (widget, notification
  Done, deep link) applies the same due/complete guard as the in-app tick.
- The nag store, the pending rule-change queue and two rapid focus starts can no longer lose each
  other's writes; the meter cache reads are volatile.
- Backup restore and clear-all now run inside the shared transaction, with the hard-mode check
  re-done inside it.
- The photo screen disables Take/Cancel visibly while a check-in settles (no more silently
  discarded second photo), and a permanently denied camera now offers Open settings instead of a
  retry loop.
- The habit editor's daily maximum now matches what the ledger pays (quantity habits never showed
  the phantom +50%; stopwatch habits show no ceiling line); invalid values in the target, rate and
  monthly-rule fields say so instead of being silently dropped; a timer beating the photo mode is
  stated where photos are chosen; habit colors announce themselves to TalkBack.
- Task subtask edits now wait for Save like every other field, and turning a new task's reward off
  sticks. Onboarding Back leaves the permissions step back to the introduction.

### Cycle 18 fixes (2026-12-13)
- Failed UI writes at the migrated sites log and surface instead of crashing: the UI-scope handler
  covers `launchUi` sites as a floor, and the guarded writes from cycles 18-19 now report failures
  on Today (task rows included), Habits, Tasks, Apps and Settings, the check-in route (toast), the
  lock screen (generic refusal), both editors (form kept, no navigation), focus and photo capture;
  the widget pickers cancel instead of configuring. Retry-safe for subtasks: a retried task save
  no longer duplicates new subtasks, and a retried new-parent save resumes from the saved row.
- Housekeeping failures (period roll, weakening application, alarm resync, widget refresh, remote
  errors) now leave a log line instead of vanishing; alarm resync steps no longer skip each other.
- A period-change listener that throws drops its note (logged) instead of failing the settings
  write that committed; later changes drain normally.
- The all-done window now ends exactly at its computed end (no sub-minute overshoot), and a
  backward clock jump cannot re-roll an already-rolled period.
- Focus pay failures and alarm-arm failures are logged; the reachability fix for minutes lost to a
  failed pay is a schema change on the held branch (cut line).
- The daily-ceiling readout reprices from timed options in every mode (quantity and over-target-off
  included), the widget's finished cell opens the app instead of dead-tapping, the deep-link check-in
  never pays on an unreadable gate, and clear-all deletes explicitly inside the transaction.
- PT copy now matches the code: the comeback bonus is capped at the base reward (total at most
  double), and the audit's verb and agreement fixes are in.

### Cycle 19 fixes (2026-12-13)
- Retrying a failed save of a NEW task or habit resumes from the row already saved instead of
  inserting a duplicate parent; photo capture cleans up its processed file when the hand-off fails.
- The remaining unguarded write sites (check-in route, widget pickers, lock screen, settings and
  app announcements) now fail softly with user feedback; a throwing error handler is logged once
  and swallowed, and in debug builds plain sites still crash loudly for the developer.
- Tap check-ins on the check-in route are guarded too (cycle 20): a failed read or tap check-in
  now toasts and returns home instead of crashing, like the amount and duration kinds.
- The metered-use debit, its per-app meter row and the charge carry now commit in one transaction
  (a failed record can no longer leave Spent and per-app figures permanently diverged), and the
  recorded raw time scales to the minutes actually taken at the forgiven boundary.
- Stats headlines net the whole window (cross-day undos and refunds included) like Paid-by does,
  while the per-day bars stay floored; backfilled check-ins no longer read as "Deleted habits".
- Evening report "used" nets refunds, and future-dated rows from a clock jump no longer leak into
  today, the metered section or the report.
- Today reads hero-first (card above the health banner, timestamps on one line), health rows list
  one permission per row without clipping, timed habit rows no longer spend their name width on an
  Undo button, and a finished widget cell's tap colour stops borrowing the earned-minutes amber.
- Widget text now picks a readable ink on every fill in both themes, and habit-name budgets account
  for the launcher's font scale.

### Cycle 20 fixes (2026-12-13)
- Quiet hours and bedtime windows follow the wall clock across DST transitions (no more 09:00
  spring defer, fall-back defer loop, or a second free bedtime grace on transition night), and a
  paid pass stays visible to the guard after a backward clock jump.
- The reserve purse can no longer be farmed by oscillating the clock, minutes earned during a
  westward timezone move stay in the live period, and period-carry adjustments no longer pollute
  the spent figures in Stats and the evening report (Earned now agrees with Paid-by).
- Zero-unit meter ticks no longer pay a database transaction, failed meter advances leave a log
  line instead of freezing silently, and the guard's throttles run on the monotonic clock.
- A wall-clock jump no longer completes a live focus countdown (a persisted monotonic end lands
  with schema v17), restored focus sessions re-arm immediately, and a retried editor save survives
  process death without duplicating the parent row.
- Settings tells the truth at any font scale: summaries no longer clip, the reminders summary
  mirrors the wind-down switch, the unlock cap stays visible, a queued loosening names what is
  queued, passes and cap dim under hard mode, and every switch toggles by tapping its whole row.

### Cycle 21 fixes (2026-12-13)
- Undoing an earn whose expired lot already fed the reserve now claws that share back, a pass
  bought before midnight refunds nothing phantom into the new period, refunds expire with the
  earliest lot the pass drew, and debt collection runs on both directions of a mode switch.
- A task pays its reward once in total (focus minutes on Monday no longer pay again as a
  completion bonus on Tuesday), a replayed widget tap cannot pay twice (each tap carries a nonce),
  and three failed meter advances in a row fail closed to the lock screen instead of metering free.
- The lock screen's earn hint promises only what the tap will pay, the focus promise shows the
  minutes the pay path will actually grant, the focus receipt names the amount (and says so when
  payment failed or the session was too short), the dial shrinks its numeral for long sessions, and
  a live countdown no longer spins its completion alarm after a clock jump.

### Cycle 22 fixes (2026-12-13)
- Metering survives the app being killed: the in-progress minute is charged after restart instead
  of forgiven, a repeatedly failing debit stays fail-closed until a debit succeeds, and death
  mid-alarm-ring no longer silences the ring without a trace.
- Stats figures fit and sum at any font scale (headlines, bar numerals, borrowed shown as money
  owed not earned), per-day bars no longer contradict the week, and the duplicated per-source
  arithmetic is one shared helper.

### Cycle 23 fixes (2026-12-13)
- The persisted meter snapshot now carries the full metering state (stopping or switching off
  clears it instead of resurrecting after a kill), alarm recovery re-rings only the remaining
  time (a dying ring reads as missed), and a failing backup sweep can no longer abort the backup.
- Restores are tighter: dangling photo proofs are nulled instead of claimed, the remote surface
  is stripped inside the restore transaction, imported meter snapshots are dropped, legacy
  backups without a borrow setting restore with credit off, and crafted backups are refused at
  import (size, depth, row caps, unknown enum values).
- Habits rows show quantity progress and the next-tap reward, timed rows drop the inline undo,
  and the row announces its name as one TalkBack stop.

### Cycle 24 fixes (2026-12-13)
- A pre-wake habit nag can no longer block the day's planner, edited habits reconcile their
  pending nags the same day, a failed re-arm of one alarm cannot strand the rest, full-screen
  alarms stay exact without the exact-alarm permission, and snoozes wait out quiet hours and
  reset with the calendar day.
- Task rows promise only the minutes still payable after focus sessions, show subtask progress
  and section counts, and completing a task offers undo; four latent holes from the previous
  cycle's review are closed at their seams.

### Cycle 25 fixes (2026-12-13)
- Today and Tasks rows promise only what is still payable (no gross flash while the ledger
  loads, no stale figure after a focus session), the hero numeral clears the landscape fold,
  the reserve line says it is already in the balance above, and habit rows announce their
  name as one TalkBack stop with double-tap protection on every confirm path.
- The remote surface tells due truth (quota-met habits report done, not indefinitely owed),
  cannot loosen the current segment out from under the gate, detects stale-copy writes as
  conflicts, exposes queued weakenings before they land, and classifies the last loosening
  settings as weakenings; arm failures log and the nag-history key has a single home.

### Cycle 26 fixes (2026-12-13)
- Habit detail reports lifetime stats for archived habits instead of zeros under a filled
  calendar, week-quota habits score against their quota (never 3/7), leaving a habit alone
  for months no longer reads as "no check-ins yet", undoing a history entry confirms first
  (and names its date and photo), and the calendar carries its state in shape and words,
  not colour alone.
- Remote writes stop refusing none-segment tightenings, reorders validate before writing
  anything, and creating an alarm with nags off is allowed at birth; cancellations during
  a ledger load no longer log as load failures, and an empty day stops claiming leisure is
  unlocked while a focus session runs. REQUIREMENTS and ARCHITECTURE return to code truth
  (27 divergences closed, two user-facing strings corrected).

### Cycle 27 fixes (2026-12-13)
- The Apps screen is operable end to end: whole rows toggle with the app named to
  TalkBack, the charging-rate picker shows its affordance and marks the current rate,
  making a leisure app always-open warns that its rate will be lost, an essential app
  with a dead leisure rule can finally drop it, rules for uninstalled apps are counted
  and removable, rows stop jumping when toggled, long Portuguese names and tab labels
  wrap instead of truncating, and an invalid site keeps its text with an error instead
  of vanishing silently.
- A week-quota habit no longer loses strength for the week still running, calendar
  cells announce their state as one stop, and history figures join the spoken row.
  The test fakes now mirror their SQL ordering, locales restore after every class,
  and the remote service gates are pinned against the real services.

### Cycle 28 fixes (2026-12-13)
- Flipping to daily mode no longer forgives leftover debt: the flip is refused
  with an explanation until the debt is earned back, earnings from before a flip
  can no longer be clawed back after it, refunds live as long as the longest lot
  they came from, an untouched reserve drains through every missed day, undoing
  an earn no longer charges the reserve twice, a refused spend no longer kills a
  running pass, and orphaned sessions all close with their refunds.
- The focus dial now follows real elapsed time instead of the wall clock (a
  clock jump can no longer freeze it at zero or inflate the preview), a broken
  meter shows "counting is broken" instead of a balance figure, double-taps on
  the lock screen can no longer double-act, and rolling debt is shown on the
  lock screen with earn rows naming what pays it down. Re-tapping a pending
  app-rule removal no longer extends its own cooldown.

### Cycle 29 fixes (2026-12-13)
- The weekly detour around the daily debt refusal is closed (weekly debt can no
  longer strand itself by flipping to daily), a broken meter can no longer be
  tapped to spend, and restoring a backup settles the ledger as of the restore.
  Quiet hours, weekend shifts and bedtime windows now classify by the minutes
  actually gained or lost — wrapping quiet hours or sampling around bedtime
  can no longer sneak past hard mode — reminder streams and the passes switch
  classify like the blocking settings they are (42 labelled weakenings), and
  the remote backdoor applies the same debt-flip refusal as the phone.
- Setup stops overpromising: the opening text now mentions borrowed minutes,
  names reserve limits honestly, permission buttons say when they merely open
  settings, required permissions say so, progress announces its step, and the
  wake gate scrolls, respects system bars, and no longer shows a start banner
  on vacation or off days.

### Cycle 30 fixes (2026-12-13)
- Home-screen widgets now roll over at midnight on their own, recurring tasks
  advance even when the app is never opened, quantity habits show real
  progress ("900/1000 ml") instead of 0/1, long task lists say "+N more", and
  a failed tap no longer kills the widget until the next refresh; widget
  taps also can't double-pay across a re-render, and a link without a tap
  stamp never pays at all.
- Stats stop flashing false zeros while loading, the answered row reads as
  the percentage it is, big figures shrink instead of clipping, screen-time
  rows add up to their headline, daily bars explain when they can't match
  the weekly total, and an undo can no longer erase a different task's earn.

### Cycle 31 fixes (2026-12-13)
- 0.2.1 is release-ready: the first minified release build passes a mapping
  audit (three classes that R8 renamed are now kept), is signed with the same
  certificate as every shipped build so it installs over them, drops the
  remote receiver from the release manifest (reverted 2026-12-23), and merges the stray 0.2.0
  notes into this version.
- Settings: snackbars overlay instead of pushing the page, disabled
  controls explain themselves in hard mode, section headings reach
  TalkBack navigation, sliders speak their labelled values, the weakening
  puzzle names what it loosens, and the queued banner names fields
  unambiguously with the day its changes apply.
- Widget tap claims are serialised per habit and never self-prune, and
  Stats fails closed (hidden sections) instead of flashing zeros on a load
  error. A literal percent in the apps header is escaped.

### Cycle 32 fixes (2026-12-13)
- Idle metering no longer resets its own clock: an app cycling windows
  unattended pauses after two minutes as it should, TalkBack
  explore-by-touch counts as presence, and the accessibility event mask
  is pinned by a test so it can never silently drift from the code again.
- Backup is more honest: exports name the file they saved, restores name
  the backup's date, hard mode shows up front that restore and clear are
  unavailable (export stays), the delete field is labelled as a field,
  and invalid-file errors stop quoting parser internals. Release builds
  now refuse to silently produce an unsigned APK.

### Cycle 33 fixes (2026-12-13)
- Notifications stop losing or repeating themselves: granting exact-alarm
  permission re-arms every kind at once, each daily kind posts at most
  once per day, a failed exact arm falls back instead of vanishing, and
  the upcoming-reminder channel finally peeks as a heads-up. A habit or
  task due on a vacation day no longer nags through it.
- Editors: leaving with unsaved changes asks first, staged subtasks
  survive process death, fields share the palette of the controls around
  them, numeric fields offer Done where the form ends, errors announce
  themselves, and the alarm step's sections join TalkBack heading
  navigation. The backup export snackbar now names the file you actually
  saved, and its buttons can't wedge if the picker fails to open.

### Cycle 34 — minutes of the day (2026-12-13)
- Every minute now dies at the midnight after it was earned, in every reset mode.
  Week-long accumulation is over: Friday's balance is what Friday's work paid for,
  and a session can no longer be funded by Monday's.
- The reserve is redesigned to the job it was built for: one in three of the minutes
  that would expire is kept, it lives seven days, and up to 20 min can be held, so a
  few good days can buy one deliberately relaxed one. Only base minutes feed it — a
  comeback, overflow past the target, or the all-done lump never does. The reserve is
  now swept in every mode, not rolling only, and it is still spent last.
- The all-done lump is a fixed +10 min (it used to be worth the whole day's habit
  value), and it expires six hours later or at midnight, as comeback and overflow
  minutes now do too.
- The rolling window is capped at 24 h (a stored 336 h is clamped on next read) and a
  fresh install starts with no credit line. Stored reserve limits are untouched.
- One-off, visible conversion for minutes already banked: rolling lots are clamped to
  the next midnight, and a daily/weekly balance becomes a same-sized reserve lot (up
  to its cap) with the rest expiring; Home says exactly how much was kept and how much
  expired, once. Nothing is wiped silently.
- The reserve's end-of-week drain is gone, along with the day-count helper it used.

### Cycle 35 fixes (2026-12-14)
- Hard mode now understands weekly quotas: a times-per-week habit whose quota is already met no
  longer blocks edits or archiving, and lowering its weekly quota while it is still owed is a
  weakening — blocked on the phone and remotely. (Behaviour change: see device note.)
- Weekly backups now save as `earnd-weekly-*.json`, so the automatic prune can never delete a
  manual export from Downloads. Pre-existing weekly files keep the old name and are left alone.
- Settings reads no longer decode the whole settings table (including the remote audit history)
  on every call; habit streaks compute in one batched query; remote commands read settings once
  and group check-ins; the guard debounces balance refreshes; the balance refreshes across
  midnight in every reset mode, not just rolling.
- Today stops flashing false state while it loads (no-apps row, spend button), row detail lines
  ellipsize instead of clipping silently, and habit names keep their room at 360dp / font 1.3.
- New on Today: what the day can still pay, and the reserve lot by lot — each lot's size and the
  day it dies, plus how much room is left. Amount entry gets one-tap fraction chips (¼, ½, rest).
- A new 2×1 balance widget shows minutes, reserve share and next expiry at a glance; it only
  opens the app. Photo undo on phone and remote both delete through the sanitized photo path.
- Dead helpers and a duplicated deep-link builder removed; raw settings keys now live in one
  place per owner instead of string literals copied across files.
- **Hang fix (v86):** a settings write racing any ledger transaction could deadlock on the
  database's single write connection and leave every screen blank until the app was restarted.
  Settings operations now run inside the same shared transaction as the ledger, so a write can
  never wait on a connection held by a transaction that is itself waiting on the settings lock.
- **CPU spin fix (v87):** the balance observation listened to the settings table while every
  balance read advances a watermark inside that table, so each read instantly re-triggered the
  next: a tight database-write loop that pinned the CPU and left the UI unresponsive (the wake
  "Start" button included). The observation now reacts to change-bus events only, with the
  existing 30 s tick re-reading settings.
- **The reserve is harder to earn and waits for the day (v88):** one minute in five of what would
  expire is kept now (was one in three, and the purse cap is a fifth of the week's earnings to
  match), and reserve minutes stay locked while the wake gate is pending — shown in the balance,
  spendable only once the day has been started, like credit. Today's own earnings still spend.
- **Tasks widget titles were cut to their first glyph (v89/v90):** the title budget needs the
  widget's real size, but the widget used Glance's default size mode, which pins the reported
  size to the provider's minimum width — so every title collapsed to the minimum budget and
  only an emoji plus the ellipsis survived. It now reads the size once at the top with the
  exact (host) size mode, like the habits strip already did.
- **The balance card says less (v91):** the reserve summary line, the purse headroom line and
  the always-on metering hint left the Home card. What stays is the balance, the next expiry
  and the reserve lots themselves; the model lives on the Time Bank page.
- **The "Next" row on Home carries the same meta as the list (v92):** repetitions done of
  today's total, amount logged of a quantity target, and the undo button that takes the last
  tap back — the suggested habit was the only row on the screen without them.
- **"Next" can change its focus (v93):** when more than one habit is pending, the Next heading
  carries a skip button that features the following pending habit instead. Nothing is dismissed
  for the day; the skipped habit stays in the later list.

### Cycle 36 fixes (2026-12-14)
- **The reserve feeds on kind, not on a stamp.** Bonus mints (overflow, the all-done lump) are now
  `EARN_BONUS` rows, and salvage asks the kind. Before, the tell was the expiry stamp — so at the
  slider's own minimum (6h) every daytime base lot wore a premium stamp and the reserve silently
  never filled, while an evening bonus kept a fifth it should not have. Both edges are gone, and
  the test that pinned the broken outcome now pins the fix. Minutes beyond the purse cap stay in
  the carry and fill the purse when room frees, instead of vanishing from the count.
- **Backfilling yesterday no longer pays today.** A past-day check-in records the day and mints
  nothing: no minutes into today's balance, no all-done lump for yesterday, nothing for tonight's
  reserve to salvage. The day is honest; the minutes are today's.
- **The reserve is locked until the day starts, gate or no gate.** Before cycle 36 the lock only
  existed while the optional wake gate was on (off by default). Now saved minutes unlock when the
  day begins — wake gate started, first earning today, or the configured day-start time — while
  today's own earnings spend from the moment they land. The Home hero shows what can be spent now
  (the purse itemized under it, never folded in), the lock screen no longer offers passes the
  purse cannot pay for, and remote `status` reports the reserve openly.
- **The card opens its own books.** Tapping the balance card shows where the minutes came from —
  base earned today, bonuses today (labelled, never folded into spendable), the reserve lot by
  lot with its headroom, debt, and what expires tonight — plus tonight's salvage preview computed
  by the sweep's own inputs. The evening report now says how many minutes were kept.
- **Quieter writes, a timer that re-arms.** The balance sweep writes its watermark only when
  something actually expired, and the meter stops re-saving an unchanged snapshot every tick. A
  pass whose idle timer fires while the phone is still in use re-arms instead of disarming, so the
  refund lands in seconds rather than on the next 30-second tick.
- **Shorter lines, honest stops.** The still-earnable line, the hard-mode sentence and the
  debt/reserve lines fit their measured widths at 360dp/1.3 in PT; long row names end in an
  ellipsis instead of clipping mid-glyph; each row is one TalkBack stop (name, meta, reward) and
  checkboxes announce the action; Home's wordmark is a heading; the bottom tab "Definições"
  finally fits its slot unclipped. "Saltar" keeps its short face and gains a long spoken name.

### Cycle 37 fixes (2026-12-14)
- **The migrations actually run now.** An instrumented suite executes every hop of the 13→16
  chain on a real database (emulator, API 34): rows survive, `borrowedMinutes` defaults,
  `wakeOffsetMin` lands nullable, both ledger indices are created (names checked against the
  exported schema), and a v13 database opened through the real Room builder upgrades cleanly —
  the crash-loop that could have greeted upgraders is now a failing test instead.
- **The meter counts spendable, not the total.** Cycle 36 locked the reserve but still fed the
  meter the full balance, so a passive video could run uncharged for the reserve's whole worth
  while the overlay counted down minutes the bank would never debit. The engine now syncs on
  spendable; said overlay dies when the money does.
- **The purse's "today" is the wake day (04:00),** matching the day the rest of the app keeps:
  earning at 23:30 no longer relocks the reserve at midnight mid-session. Undoing the day's only
  earn still relocks it — that part is deliberate and now pinned.
- **Screens stop promising minutes nobody pays.** Backfilling yesterday shows +0 and says
  "records only, no minutes" instead of offering popular +5 that mint nothing; a declared day
  off silences the morning, wind-down and evening-report accusations that alarms already
  respected; the provenance page's "earned today" is net of undo like every other figure that
  carries the name; and when the purse is locked the card, the detail page and the lock screen
  say so ("unlocks when the day starts") instead of quietly showing a smaller number — the
  lock screen also stops printing the total as if it were spendable.
- **Quieter counters, still honest.** The meter's snapshot no longer rewrites every idle tick
  (only real debits and session changes write); premium-only expiries advance the sweep
  watermark, so those lots stop being re-read on every balance.
- **The first habit row makes the fold.** Day switch rides the header as one chip, stamps fit
  one line, progress merges into the Next heading, skip sits on the Next row — the list now
  begins above the tab bar at 360dp/1.3 in PT (by 18dp; any new line above it pushes it back
  under). Settings hints shrank to measured targets (hard-mode helper 11→5 lines), the Time
  Bank page states the reserve rules once instead of twice, floated field labels stop losing
  their units, and the focus timer's Terminar/Cancelar are reachable without scrolling.

### Cycle 38 fixes (2026-12-15)
- **Backfilling yesterday feeds the reserve.** A past-day check-in mints the day's usual minutes
  again — progression and the +50% overflow included — but in lots dated to that day's last
  instant: born expired, never spendable, and salvaged by the sweep at one in five under the same
  cap and carry rules a lot that dies at midnight gets. No comeback and no "all done" lump; the
  check-in row still records no minutes, so the confirmation, the habit history and the detail
  page do not announce a payment, and the provenance page's "earned today", the wake-day unlock
  and the reserve lock do not see a minute of it. Undoing the backfill before the sweep just drops
  the dead lot; after it, the kept fifth is taken back — no debt on either path.
  Banner now says it: "records the day, feeds your reserve".
- **Undoing a spent salvage owes it, so backfill is not a faucet.** The sweep is a watermark, not a
  transfer: a dead lot kept its whole `remaining` while a purse row was minted beside it, so undoing
  any expired earn — backfilled or a genuine midnight expiry — found nothing spent and the kept
  fifth was free money. Backfill made that repeatable (fill, spend, undo, again), so the sweep now
  keeps a fifth lot by lot and every purse row records the lot it kept, the reverse takes back
  exactly what that lot put there, and whatever
  part was already spent comes back as the announced debt (the lock screen's and the habit row's
  "you owe them again" line). What a capped sweep could not keep is dropped from the carry too, so a
  later sweep never pays the fifth of a check-in that is gone. In "only when everything is done" mode
  a backfilled day still mints nothing: the lump is paid for a day being lived, never for a missed
  one.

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
