# Part 2: Switch, Home and first setup

**Goal:** a new side that answers one question at a glance: **if this phone were gone today, what would you lose?**

## The side

- **Name:** Switch · সুইচ. Line under it: "Keeps a copy of this phone" (এই ফোনের একটি কপি রাখে).
- **Tabs:** Home · My data · Apps · Restore (হোম · আমার তথ্য · অ্যাপ · ফিরিয়ে আনুন).
- **Cloud keeps its Backup tab** for photos and folders. Switch shows whether they're safe and links there. It never has a second switch for the same thing.
- Until Part 14 is decided, Switch opens from a row on the You page.

## Home

```
Switch
Galaxy A54

  ┌─────────────┐   2 things aren't
  │ ▓▓▓▓▓ ░░░░░ │   safe yet
  │ Photos Apps │
  │ ▓▓▓ ▓▓▓ ▓▓▓ │   Last copy
  │ ░░░░░░░░░░░ │   2 hours ago
  └─────────────┘
  [ Check my phone ]

  9,214 things safe · 23 GB

  ■ Photos      8,214 · all safe
  □ Folders     WhatsApp isn't
                backed up  [Turn on]
  ■ Contacts    318 · yesterday
  ■ Calls       452 · today 03:12
  ■ Messages    1,204 · today 03:12
  □ Apps        2 not from a store,
                not saved     [Save]

  Lately
  Today 03:12   41 photos, 12 messages
```

(The numbers are made up.)

- **The phone's outline is the picture.** It's made of pieces: photos, folders, contacts, calls, messages, apps. Safe pieces are solid, the others hollow.
- **No score like "87%".** The missing 13% could be the wedding photos. The page says what's missing in words.
- A piece fills once, when its copy has really arrived, and then stays still.
- Tapping a piece or its row opens where it's managed. **Turn on** for a folder opens Cloud › Backup at that folder.

### Every state

| State | What it says |
|---|---|
| Nothing set up | An empty outline, "Nothing is backed up yet", one button: **Set up** |
| Telegram not connected | "Connect Telegram to keep your copies there", and **Make an emergency file instead** |
| All safe | "Everything Qefto can check is safe" |
| Waiting | "Waiting for Wi-Fi · 212 photos" |
| Didn't run | "Not last night: no Wi-Fi", in place of the last copy |
| An old copy | After 7 days the mark turns hollow: "3 weeks old" |
| Stuck | "No copy for 9 days. This phone stops apps in the background." **Fix it** |
| Telegram slows down | "Telegram is limiting the speed. About 6 hours left." **Real emergency?** opens [Part 7](07-emergency-file.md) |

## The first setup

1. **What should Qefto keep?** Contacts, calls and apps are chosen. Photos and folders lead to Cloud › Backup. Messages are offered where they're possible.
2. **Connect Telegram** and choose a passphrase. This is already built for Cloud; people who use Cloud skip it.
3. **Do you use Shizuku?** **Connect** · **What's that?** · **Skip**. Asked once. After Skip it's only in Settings.
4. **Permissions,** one at a time, each with its reason.
5. "First copy: about 23 GB. Leave it on Wi-Fi and charging tonight."
6. The next day: the first checkup, with the passphrase test.

**Root isn't mentioned here.** It has its own place in Settings › Advanced.

## The automatic backup

Qefto already looks for new files every hour. Switch joins that same check instead of adding its own.

| What | How often | What's kept |
|---|---|---|
| Contacts | When something changed, at most once a day | The last 30 copies |
| Calls, messages | Every few hours, only new ones | Everything |
| App list | Every day | The last 30 |
| App files | See [Part 5](05-apps.md) | The last 2 |
| App data (root) | See [Part 11](11-root-backup.md) | 7 days |

- Wi-Fi only and battery not low, as now. "Only while charging" is a choice.
- **Small and important things go first:** contacts, calls, messages, app data, apps, then photos.
- **"Keep this copy"** on any older copy: cleaning up never deletes it.
- **If it didn't run, Qefto says why:** no Wi-Fi, low battery, Telegram signed out, stopped by the phone.

## My data

Contacts, Calls and Messages, each a card with its switch, the count, the last copy and **Copies**. Above them, one line for photos and folders that opens Cloud › Backup.

Only counts are shown. Opening a copy asks for the fingerprint or the passphrase.

## Notifications

Four kinds, no daily "all good": the running backup, "No copy for 7 days", "Something new isn't safe" (at most one a week), and "Your new phone is ready".

## Settings

What's kept · how often (Auto, every 3 hours, once a day) · Wi-Fi only · only while charging · which Telegram account · emergency file · Shizuku · delete this phone's copies · **Advanced › Root**.

## Where the copies go

- In your own Telegram cloud, under **Phone backups**, one folder for each phone. Deleting there asks first.
- A phone gets a random name of its own at setup, not its model name. Two phones of the same model never mix.
- Each copy says which Qefto version it needs. An older Qefto asks for the update instead of guessing.

## Loopholes

| Loophole | Fix |
|---|---|
| A new phone overwrites the old copy with empty lists | Every phone has its own set |
| The copy is on the same phone and looks safe | It counts only when it's off the phone |
| The phone's maker stops Qefto in the background | "No copy for 7 days", with the right settings page |
| Someone with the unlocked phone reads the copies | Counts only; opening asks for the fingerprint or passphrase |

## Files

New folder `phonecopy/`: `switch` is a reserved word in Java, so it can't be a package name. Also `ui/shell/Destination.kt`, `cloud/CameraBackup.kt` (the shared check), `cloud/CloudEngine.kt` (the Phone backups folder), `PhoneMaker.kt`.

## Done when

All states above can be shown in a test, in both languages and with large text. Two test phones with the same model name keep two sets.
