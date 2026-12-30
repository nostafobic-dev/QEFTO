# Part 6: Restore

**Goal:** on a new or reset phone, Qefto offers to bring everything back, and needs as little from you as Android allows.

**The honest limit:** Qefto can't wait on an empty phone. You install it, sign in to Telegram and type the passphrase. It does the rest from there.

## The order

1. **Google's own backup first, if it was on.** It only comes back [while the new phone is being set up](https://developer.android.com/identity/data/autobackup), and it can bring some apps' data that Qefto can't. Then Qefto adds what's missing.
2. **Contacts and calls.** Seconds, and the phone is useful at once.
3. **Apps.**
4. **App data** (root).
5. **Messages,** after the messaging app is there.
6. **Wi-Fi** (Shizuku or root).
7. **Folders.** Photos stay in the cloud, visible at once, and come down when you ask.

## What you see

**The offer,** full page, once after signing in:

```
Bring back your Galaxy A54?

  ┌─────────────┐
  │ ░░░░░ ░░░░░ │   Last copy
  │ ░░░ ░░░ ░░░ │   today, 03:12
  │ ░░░░░░░░░░░ │
  └─────────────┘

  318 contacts · 452 calls
  42 apps · 1,204 messages

  [ Bring it back ]   Not now
```

- Everything is chosen; anything can be unticked.
- Two phones in the cloud? Choose which.
- "Not now" leaves it in the Restore tab.

**While it runs:** the outline fills piece by piece. Under it: "Apps · 12 of 42", and anything that needs your tap.

**At the end:** "Your phone is back", then a short list for you:

- Missing: "38 of 42 apps are here. Missing: …"
- Where to sign in again.
- Settings Qefto can't change, each with a button to the right page.

**On the same phone:** the Restore tab brings back one thing: a contact list from last week, one app, deleted messages.

## Is this the same phone?

After a reset or a new system it's the same phone with nothing on it. So Qefto asks once: **"Is this the same phone as before?"**

- **Yes:** it carries on with the old set.
- **No:** it starts its own, and the old set stays as it is.

Nothing new is copied up until this is answered.

## How much happens by itself

| | Nothing extra | Shizuku | Root |
|---|---|---|---|
| Contacts, calls | By itself | By itself | By itself |
| Apps | One tap each | By itself | By itself |
| Messages | One question from Android before, one after | By itself | By itself |
| App data | ❌ | ❌ | By itself |

If Shizuku or root would help and isn't on, Qefto says what it would add, once: "With Shizuku, all 42 apps install at once." **Connect** · **Go on without**.

## Rules

- Nothing on the phone is overwritten and nothing doubles.
- If it stops, it goes on where it was, also after a restart.
- What failed is listed with the reason, and can be tried again by itself.

## Loopholes

| Loophole | Fix |
|---|---|
| Google's contacts arrive after Qefto's, so everyone is there twice | Contacts that belong to an account are skipped ([Part 4](04-contacts-and-calls.md)) |
| An empty phone copies its emptiness over the old set | Nothing goes up before "Is this the same phone?" is answered |
| The passphrase is gone | The recovery key opens it too. Without both, nobody can, and the page says so |
| Not enough space | Counted before it starts: "Needs 14 GB, 9 GB free. Leave out …" |

## Files

`phonecopy/Restore.kt` (order, what's done, going on after a stop), `phonecopy/RestoreScreen.kt`.

## Done when

A phone's set is brought back on a clean phone, stopped in the middle of each step, and finishes without doubles. The comparison names every missing app.
