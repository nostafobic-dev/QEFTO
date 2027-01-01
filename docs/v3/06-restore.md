# Part 6: Restore

**Goal:** on a new or reset phone, Qefto offers to bring everything back, and needs as little from you as Android allows.

**The honest limit:** Qefto can't wait on an empty phone. You install it, sign in to Telegram and type the passphrase. It does the rest from there.

## The order

1. **Google's own backup first, if it was on.** It only comes back [while the new phone is being set up](https://developer.android.com/identity/data/autobackup), and it can bring some apps' data that Qefto can't. Then Qefto adds what's missing.
2. **Photos.** They stay in the cloud, show at once, and come down when you ask.
3. **Contacts and calls.** Seconds, and the phone is useful at once.
4. **Apps.**
5. **App data** (root).
6. **Messages** (Shizuku or root), after the messaging app is there.
7. **Wi-Fi** (Shizuku or root).
8. **Folders.**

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
- "Not now" leaves it in the Restore tab. **Start a new copy** leaves the old one beside it, or deletes it once the new one is complete ([Part 2](02-switch-home.md)).
- **Part of it in another account?** It says so first, names what won't come back without it, and offers to sign in.

**While it runs:** the old phone's copy stands beside the new phone, and everything goes over from one to the other, one kind after another, each into its tile. The copy stays whole, because it does. Under it: "Apps · 12 of 42", and anything that needs your tap.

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
| Messages | ❌ They wait, and are named | By itself | By itself |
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
