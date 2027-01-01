# Part 6: Restore

**Built on 1 January 2027, not tried on a phone.** Tested against channels in memory and stand-ins for Android's contacts, call log and installer: a whole phone comes back on a clean one, stopped in the middle of every step, without a double.

**To test on a phone:** whether Qefto sees that a Google account is there (its contacts are left to it; not seen, they'd come from the copy and again from Google), and everything that asks Android: writing 1,000 contacts, the calls, installs in a row, coming back from a store's page, WhatsApp finding its chats in the folder Qefto put back, and a few gigabytes of folders with the screen off.

Different from the text below:
- **The order** is the one from the demo: photos, contacts, calls, apps, messages, folders. What shows at once comes first.
- **The offer** is Switch's first page on a phone that looks new: Qefto was installed in the last three days and backs up nothing yet. On the other sides one pop-up says so once. A second phone you already use isn't asked; the other phone is in the Restore tab.
- **Folders:** documents, music and other files go back where they were. Photos and videos stay in the cloud, except in WhatsApp's folder, which comes back whole. A file that's already there is never replaced, also when the copy has another version.
- **The folders go on without the app,** with a notification. Everything before them needs you anyway.
- **While a phone comes back, nothing new is copied up,** for a day at most, in case nobody finishes it.
- **"The same phone"** goes on with its old set; its next copies are new ones in it.
- **Each step lasts as long as its real work,** and at least a second so it can be read. Things fly over only while something really comes.
- **Missing, for later parts:** messages, app data, Wi-Fi (Parts 9, 10, 12), the emergency file (Part 7).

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

`phonecopy/Restore.kt` (order, what's done, going on after a stop), `OldPhones.kt` (the phones in the cloud), `RestoreWork.kt` (the folders), `RestorePages.kt`, `Flight.kt` (what flies over).

## Done when

A phone's set is brought back on a clean phone, stopped in the middle of each step, and finishes without doubles. The comparison names every missing app.
