# The economy — why a minute is worth a minute

Written after auditing the live database and the reward code (2026-12-10). These are the rules the
app enforces today; every one names the code that holds it, so a change can be checked against them.

## 1. A minute of effort earns about a minute
- Timed focus pays 1:1 by default (`TimedHabit`, `FocusMath`); a task focus pays **at most** one
  minute per focused minute (`FocusManager.startTask`), so a one-minute timer cannot cash a
  thirty-minute task reward.
- A tap-paid habit pays its configured minutes because the habit is the established unit of effort.
  That is a judgement, not a measurement: the app does not pretend to verify it.
- The stopwatch pays a rate per counted minute (default 0.5); it is the only source whose reward
  scales with measured time in both directions.

## 2. No source is a faucet
- Every earning door is bounded: overflow is capped at +50 % of the target (`HabitProgress`,
  rounded up so the promise is exact), a check-in pays once, an undo reverses exactly what it paid.
- Rewards never grow with taps: extra taps past the target stop paying at the cap.
- What this forbids: a short timer multiplied by a large reward, and any loop whose yield grows
  with repetition rather than effort.

## 3. Nothing is advanced for free, and nothing is invented
- The apps' earning doors are bounded and the ledger only records what actually happened
  (`HabitService`, `TaskService`, `TimeBank`). There is no "give me minutes" button that
  writes a grant out of nothing.
- Where the balance cannot cover a moment, the app answers with a bounded, announced
  instrument and never with a silent one: the reserve (§7) for minutes that were already
  earned, and a capped loan (`borrowCapMin`, 0 by default — opt-in) that the next earnings repay
  first. The loan is never taken on the user's behalf: it appears as one button on the Home
  card when the balance cannot reach a pass, and on the lock screen when nothing is left to
  earn, both stating how many minutes are borrowed. The chips that pick a pass are sized by
  the bank alone, so a tap can never borrow by accident (`CreditTest.aChipSizedSpendNeverBorrows`).
  That is what changed in 0.2.0: the same instrument, no longer silent.
- Debt is visible in every reset mode, not just rolling, and it survives leaving rolling so it
  cannot be forgotten by switching periods (`Balance.debt`).
- What the app refuses: an unbounded advance, a repeatable one, an advance before the day has
  started (`TimeBank.gatePending`), an advance in hard mode, and any advance whose cost is
  not shown before it happens.

## 4. Punishment is announced when it happens
- Undoing a check-in whose minutes were already spent does not mint a silent debt: the caller
  returns what is owed and the UI says it in the same breath (`TimeBank.reverse` → `Undone.owedMin`
  → `home_undo_owed`). A delayed, invisible penalty reads as "my minutes disappeared".
- Expired minutes are shown where the balance lives, with the amount expiring next.

## 5. No verification theatre
- A photo is a commitment device, not a check; there is no AI judging it (`HabitService`). The
  system makes the honest path the easy one and does not pretend to catch lies.

## 6. The escape hatch is legitimate
- Doing nothing is allowed: days off, vacation, the bonus flag, and "all done today" exist so a
  hard day never requires inventing a fake task to extract minutes.
- The wake gate is dismissible by design ("Not now"): the app asks, it does not detain.

## 7. The reserve is earned, not granted
- The reserve exists for the uneven shape of a real week: a free afternoon that wants an hour of
  scrolling, when no honest amount of habits can price that hour in one day. A day that earns more
  than it spends does not lose the surplus to nothing.
- Every earned lot dies at the midnight after it was earned, in every reset mode. One in five of the
  minutes that would expire that way is kept in a `LedgerKind.RESERVE` lot (`TimeBank.sweepExpired`).
  The rest is really gone, and the ledger keeps the record.
- Only *base* minutes feed it. A comeback, overflow past the target, and the all-done lump are bonus
  on top of the day and never salvage (`TimeBank.isSalvageable`); bonus mints also die six hours
  after they are earned, or at midnight, whichever comes first. The distinction is by ledger kind
  (`EARN_BONUS`), not by expiry stamp: a bonus earned at 23:00 still never salvages, and a base lot
  earned under a six-hour rolling window still keeps its fifth. (Until cycle 36 the tell was the
  stamp itself, and the six-hour window — the slider's own minimum — silently starved the purse.)
- It is capped twice: by `reserveMax` (20 by default) and by a fifth of the last seven days of *net*
  earnings, so a dead week pays no purse and a week that was undone pays less
  (`TimeBank.bagCapacity`). It is a return on a good week, not a morning gift.
- A kept lot lives seven days from the moment it is kept, then it expires like anything else
  (`RESERVE_LIFE`). Nothing is held long enough to become a standing balance, but a few good days in
  a row can add up to one deliberately relaxed day.
- It is spent **last**, after every other lot (`TimeBank.lots`), and the lock screen says how many
  reserve minutes a pass will use (`blocking_using_reserve`). Until the day has started — the wake
  gate begun, a first earning today, or the configured day-start time, whichever comes first — it is
  locked entirely (`TimeBank.reserveLocked`), whether or not the wake gate is enabled: saved minutes
  are never spendable before the day has begun, though today's own earnings are spendable from the
  moment they land. The Home hero shows what can be spent now; the purse is itemized under it, never
  folded into the number.
- Every mode has it: the sweep is not rolling-only, because a base lot dies at midnight whichever
  mode the bank resets on.
- Why this shape and not a decay curve: scarcity taxes working memory and self-control (Mani,
  Mullainathan & Shafir 2013); the what-the-hell effect is the belief that the day is already broken,
  not the slip itself (Herman & Polivy; Tomiyama et al. 2009 found no real-world cascade); and
  compliance follows perceived fairness of the procedure (Tyler). A purse that is explained, earned
  and bounded keeps the rule legitimate; a balance that dies by degrees is only felt as loss.

## What one real ledger showed (2026-12-10, 40 days, 3447 rows)

The app's own database, read offline: 13 tasks were created and completed within 15 minutes
(median 0.2 min) and paid 265 of the 560 task minutes — 47 %. Their titles were the user's
own bookkeeping words (`compensacao`, `adjust`, `mins`, `extra`, `minutos mal contados`), not
pretend work. Earnings exceeded use on 17 of the 20 most recent days (median 110 earned
against 76 metered), the unlock cap was 15 min, and minutes expired after 12 h.

That is the case this economy is shaped for, and it says three things:
- The fake task is a **top-up past the session cap**, not a shortage of minutes. A bigger
  daily allowance would not have prevented it; a smaller cap makes it worse.
- What fails is **timing**: earning in the morning and spending at night, with 12 h of
  expiry between them, empties the balance exactly when it is wanted. The reserve (§7)
  exists for that gap.
- An honest door beats a fiction: the ask-a-loan shape (§3) would have covered 7 of those
  days in one tap each, at a stated price, and left a true ledger.

## Open policy questions (not bugs, decide consciously)
- **Same reward for different effort**: a one-tap habit and a 20-minute focus can both pay 5 min.
  The rate rules bound the abuse; they do not make the reward proportional. Raising `rewardMinutes`
  on the harder habit is the user's lever.
- **Self-report** is trusted by design. The only real defence is that farming it costs more attention
  than doing the thing.
