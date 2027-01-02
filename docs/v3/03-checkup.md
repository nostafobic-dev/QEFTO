# Part 3: The checkup

**Built on 1 January 2027, not tried on a phone.** Still missing, because they belong to later parts: messages (Part 8), app data with root (Part 11), the emergency file in "Factory reset, for a new system" ([Part 7](07-emergency-file.md)).

Different from the text below:
- **It's one movement of about ten seconds (3.0.0-rc2),** also where the real work is done sooner; the text below says "no made-up waiting". The first version showed each check for a second, and that felt like eleven patches. The numbers stay real: a check never ends before its work has, and slow work slows the light down. Nobody can skip or hurry it: a check that can be hurried looks less serious.
- **Messages aren't counted** while Qefto can't copy them (3.0.0-rc2): they're named as "Not possible yet", also in the answer.
- **WhatsApp has one line,** for its chat backup and its folder together, so its folder isn't counted under Folders as well.
- **The recovery key on paper** is a half mark: Qefto can't see it, you said so.
- **What you typed or said gets old:** a passphrase is asked for again after 180 days or when it was changed, the rest after 90 days.
- **Telegram on this phone isn't another device:** sessions on a device of this model don't count, nor do those unused for 60 days.
- **A damaged copy is sent anew,** and an older copy that can still be read is used in its place.

**To test on a phone:** what Telegram's own app calls this model in its list of devices (`otherDevices`), how long the whole checkup takes with 10,000 photos, and printing.

**Goal:** one checkup that says whether you can let go of this phone. The same one for a reset, a repair, a new phone, or just in case.

It runs quietly every day, and in full with **Check my phone**. A lost phone gives no warning, so waiting for someone to run it isn't enough.

## What it checks

| # | Check | How | Who says so |
|---|---|---|---|
| 1 | **Can you get back in without this phone?** | You type the passphrase, or confirm that the recovery key is written down | Qefto tests it |
| 2 | **Is Telegram ready?** | Open on another device? Two-step password and recovery email set? After how long unused is the account deleted? | Qefto asks Telegram |
| 3 | Photos and videos | How many aren't in the cloud yet | Qefto |
| 4 | Folders | Which folders with files aren't backed up, and how big they are | Qefto |
| 5 | Contacts, calls, messages | How many are on the phone and in the copy | Qefto |
| 6 | Apps | All in the list; the ones not from a store also saved | Qefto |
| 7 | App data (root) | The date of each copy | Qefto |
| 8 | WhatsApp | How old its backup file is, and whether that folder is backed up. Its Google backup: you | Qefto and you |
| 9 | Authenticators and bank apps | Finds the ones it knows and gives the steps | You |
| 10 | Google's own backup | Is it on? It brings back some apps' data, but only [the latest copy](https://developer.android.com/identity/data/autobackup) | You |
| 11 | **Does it really come back?** | Brings 3 files back from the cloud and compares them | Qefto tests it |

**Check 1 is first on purpose.** The best backup is worth nothing if the passphrase is forgotten, or if Telegram sends its code to the phone that's gone.

A check shows only if it matters here: no WhatsApp, no WhatsApp line.

## The answer

- **"You're good to go"** (সব ঠিক আছে, এগিয়ে যান): everything Qefto can check is safe, and you answered the rest.
- **"3 things aren't safe yet"** (৩টি জিনিস এখনো নিরাপদ নয়): worst first, each with one button that fixes it.
- **"Good to go, except 2 you skipped"**, with their names. Skipping never gives the plain "good to go".

**Always under it: what can't be backed up without root,** for the apps on this phone: "Logins and chats inside 34 apps. You'll sign in again." With root the list is shorter, never empty.

**The answer gets old.** Three photos later it says "Checked at 14:20. 3 new photos since".

## The screen

```
Check my phone

  3 things aren't safe yet

  □ 212 photos          [Back up now]
  □ Your passphrase
    not tested          [Test it]
  □ 2 apps not from
    a store             [Save]

  You said so
  ◐ Authenticator moved

  Can't be backed up without root
  Logins and chats in 34 apps  ›

  What's next?
  [ Factory reset ] [ Technician ]
  [ New phone ]     [ Just in case ]
```

The checks run one after another on the phone from Home: the tile being checked comes out, its count runs, and it goes back filled or not. **Each lasts as long as its real work, and at least a second so it can be read.** No made-up waiting: a pretended check would be a lie about safety. Then the answer, worst first, at most seven open lines at a time. The rest is behind "4 more".

## What's next?

| Situation | The last steps |
|---|---|
| **Factory reset** | Take the get-back page with you. Giving the phone away? Remove the Google account first. Then Qefto opens Android's settings; it never resets anything itself |
| **Factory reset, for a new system (custom ROM)** | The same, plus: an emergency file on another device, the list of root modules, and "app data can fail to open on the new system" |
| **To a technician** | Turn on the phone's repair mode if it has one ([Samsung's Maintenance mode](https://www.samsung.com/us/support/answer/ANS10003675)). Take out SIM and card. Don't give your PIN |
| **New phone** | Keep the old one until the new one's check is done. Move WhatsApp and the authenticator with their own transfer while both phones work. On the new phone, let Google's backup come back first ([Part 6](06-restore.md)) |
| **Just in case** | Find My Device on, SIM PIN on, message text hidden on the lock screen, the get-back page kept somewhere else |

**The last steps have boxes, and the button waits for all of them:** it's grey and says "2 more to tick". What's only advice stands below, without a box.

**What can't be backed up** is a list of the apps with their icons: those that need something done first (Signal, an authenticator) on top, then those where signing in again is enough.

**The get-back page:** one page to print or send to someone you trust. Where to get Qefto, which Telegram account, and the steps. **No passphrase, key or code on it.**

## Loopholes

| Loophole | Fix |
|---|---|
| "Good to go" is wrong, and someone erases their phone | Counts only what has arrived, brings 3 files back, gets old, names what it can't see |
| The passphrase was forgotten, or the code goes to the lost phone | Checks 1 and 2, before everything else |
| "Ready" by skipping | The skipped ones are named in the answer |
| A photo is in Google Photos, so "not safe" is wrong | Qefto can't look there. "It's somewhere else" makes it a half mark: you said so |
| Too long to read | Only what matters on this phone, worst first |
| The get-back page is erased with the phone | It has to be sent or printed before the step is done |

## Files

`phonecopy/Checkup.kt` (the checks, without Android, so they can be tested), `phonecopy/CheckupScreen.kt`, `cloud/Telegram.kt` (devices, two-step password, account lifetime).

## Done when

Every answer can be produced in a test, and none of them says "good to go" with an open or skipped check. A copy broken on purpose is caught by check 11.
