# Part 7: The emergency file

**Goal:** a full copy you can hold in your hand, for when Telegram is slow, there's no internet, or you don't use Telegram at all.

**Built, and waiting for a test on a phone.** What came out differently:

- **Messages and app data aren't in it yet:** they come with Parts 8 and 11. The page doesn't promise them.
- **The list lies there twice** (`list.qefto` and `list-copy.qefto`). Without the list nobody could open anything, so one bad spot on a drive would have cost the whole file. It also lets a drive that's pulled out keep every piece that was done.
- **A broken piece costs only what lies on the broken spot,** not the whole piece: each megabyte is sealed by itself. The check names the piece and what's lost.
- **Everything is everything on the phone's own storage,** not only the folders that are backed up. What's on an SD card stays on it, and the page says so.
- **Where a picked place really is decides,** not which button was tapped. A folder on this phone, or one another app lends, is never called safe.
- **To another device it goes as one .zip,** which needs as much room on this phone until it has arrived.
- **Without the internet, apps come back from their files,** also those a store has.
- **From a file the small things come first:** contacts, calls, apps, then photos and folders, which really have to be copied here.
- **The cloud's passphrase can't be changed in Qefto today,** so there's nothing to say about older files yet.

## When it's offered

- On Home while Telegram limits the speed or there's no internet: **"Real emergency? Back up somewhere faster."**
- In the checkup, for a reset or a new system.
- In Settings › Emergency file, at any time.

## Making one

1. **What goes in:**
   - **Small and important** (the default): contacts, calls, messages, the app list, apps not from a store, app data (root).
   - **Everything:** also all apps, photos and folders.
   - The size stands beside each, and the time once the real speed is known.
2. **Where to:** SD card · USB drive · another phone or computer through the Hub · this phone.
   - **On this phone it isn't safe yet.** The mark stays hollow, and Qefto says: "Copy it to another device before you erase this phone."
3. **The lock:** "Lock with my cloud passphrase" is on: the one that opens your Telegram cloud in Qefto. Turn it off to choose another one, typed twice. (It isn't called "Telegram passphrase" on screen: people would think of Telegram's own two-step password.)
4. **It's checked:** every piece is read back and compared. "Take the drive out safely" comes only after that.

```
Real emergency?
Telegram needs about 9 hours.
A USB drive needs minutes.

  ● Small and important    1.8 GB
  ○ Everything              46 GB

  Where to
  [ USB drive ] [ SD card ]
  [ Another device ] [ This phone ]

  Lock with my cloud
  passphrase                 [on]

  [ Make the file ]
```

## What it is

One folder, for example `Qefto emergency 2026-12-30`:

| File | What's in it |
|---|---|
| `READ ME.txt` | How to open it, in English and Bangla. No names, numbers or keys |
| `qefto-1.qefto`, `qefto-2.qefto` … | The contents, encrypted, each at most 2 GB |
| `list.qefto`, `list-copy.qefto` | What's in each piece and its hash, encrypted. Two of the same |

- **Why 2 GB pieces:** many USB drives (FAT32) can't hold a file over 4 GB, and a broken piece doesn't cost the rest.
- **To send it as one file,** Qefto can put the folder into a single `.zip`. The contents are encrypted either way.
- **How the lock works:** the file has a random key of its own. That key is locked with the cloud's master key, and the file carries the same locked master key as the cloud does. So the cloud passphrase, or the recovery key, opens it **without internet**, and Qefto needn't ask for the passphrase while making it.
- **With a passphrase of its own,** or without a cloud, the file's key is locked with that passphrase alone. There's no recovery key then, and Qefto says so.
- **Changed the passphrase later?** Older files still open with the old one. Qefto says so when the passphrase is changed.

## The hash in your cloud

If there's internet, Qefto keeps a small note in your cloud: the date, the number of pieces and the hash of the list. If there wasn't, the note follows later.

| When you open the file | What Qefto says |
|---|---|
| The hash matches | "This is the file you made on 30 December. Nothing is missing" |
| No note, or no internet | "Complete. It can't be compared with your cloud right now" |
| It doesn't match | "One piece is damaged or changed: piece 3, photos. The rest can come back" |
| There's a newer one | "You made a newer one on 2 January" |

The encryption already notices any change. The hash also proves that it's the right file and that no piece is missing.

## Opening one

**Restore › Open an emergency file.** Qefto asks for the passphrase, checks every piece, and shows a plan before it writes anything:

```
From your Galaxy A54, 30 December
Complete · matches your cloud

  Can come back now
  318 contacts · 452 calls
  42 apps, one tap each

  With Shizuku
  All apps at once · Wi-Fi

  With root
  Data of 31 apps

  [ Bring back now ]
  [ Connect Shizuku ]  [ Use root ]
```

Then it follows the order in [Part 6](06-restore.md). Photos and folders go back to where they were.

## Loopholes

| Loophole | Fix |
|---|---|
| The file is on the phone that gets erased | Never counts as safe there |
| The drive breaks or is lost | It's encrypted, so nobody can read it. "Make a second one" is offered |
| Someone who has the file tries passphrases | The same slow lock as the cloud (Argon2id). Qefto warns about short ones |
| The drive is pulled out while writing | Pieces that are done are kept, the rest goes on |
| Not enough space on the drive | Counted before it starts |
| The passphrase is forgotten | "Try it now?" once the file is made. With the cloud passphrase, the recovery key works too |

## Files

`phonecopy/EmergencyFile.kt` (format, without Android, so it can be tested), `EmergencyShelf.kt` and `EmergencyPlaces.kt` (folder, .zip, Android's folder picker), `EmergencyMaker.kt`, `EmergencyOpen.kt`, `EmergencyScreen.kt`, `cloud/CloudCrypto.kt` (`Keychain`), the Hub's sending for another device.

## Done when

A file made on one phone opens on another without internet. A changed byte, a missing piece and a wrong passphrase each give the right message. A 10 GB one goes to a FAT32 drive and back, and compares the same.
