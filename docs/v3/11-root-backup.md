# Part 11: Root, backing up app data

**Goal:** on a rooted phone, each app's data is copied by itself when it changed: logins, chats, game saves, settings.

## Turning it on

**Settings › Advanced › Root.** Nowhere else, and never suggested to people who didn't look for it.

1. What it does: "Reads and copies apps' data. Never flashes, never wipes."
2. One warning, once: "An unlocked, rooted phone is easier to break into."
3. The root manager asks. A no is fine, and everything else goes on.

## Which apps

**You choose, with no size limit.** The list shows each app with its size, largest first, and one line keeps count:

```
App data                       Root
31 apps · 24 GB
First copy: about 2 h at your speed

 [x] WhatsApp           3.1 GB
     without its media  640 MB  ›
 [x] Notes               12 MB
 [ ] Big game            18 GB

 [ All ]  [ None ]
```

- The time comes from the phone's own measured upload speed, not a guess. Before anything was measured, only the size is shown.
- Telegram limits the upload speed of accounts without Premium. The page says so when it happens.
- One folder inside an app can be left out, such as a chat app's media that Cloud already backs up.
- System apps are in a list of their own, off at first.

## How one copy is made

1. **Look:** every few hours, compare the size and time of each app's files with last time. Caches don't count.
2. **Wait:** never touch the app on screen or one that's playing. Try again at the next check.
3. **Pause and copy:** the app is paused for the seconds the copy takes, then goes on. Otherwise a database can be copied half-written. **To test:** no example to follow was found, so it needs the most testing of all.
4. **Lock and send:** one encrypted file for each app and day.
5. **Send only the difference:** one full copy, then each day what changed since that full copy. A restore never needs more than two files, and one broken day doesn't break the rest.
6. **Start fresh:** a new full copy every 14 days, or when the difference has grown to half its size.
7. **Clean up:** older copies go only after the new full one has arrived. 7 days are kept, and that can be changed.

**At most one copy per app and day.** Chat apps change all day, so "whenever it changed" would mean always. **Copy now** is on each app's page.

## What's in a copy

The app's own folders (`/data/user`, `/data/user_de`), its game files if chosen, its permissions, its notification settings and its Android ID. Also which version and signature the data belongs to.

## Honest labels

| Label | Meaning |
|---|---|
| **Comes back** | Tested: opens as it was |
| **May ask you to sign in** | The app comes back, the login may not |
| **Won't come back** | Locked to this phone. Use the app's own way, such as Signal's backup or the authenticator's export |
| **Not tested** | Nobody has checked yet. The start for most apps |

On Android 12 and newer, Qefto looks for apps with keys locked to this phone and marks them **before** the backup. Many apps keep such a key for something small, so the words are "may ask you to sign in", not "lost".

## Loopholes

| Loophole | Fix |
|---|---|
| An app is copied while it writes | Paused for seconds; never the app in use |
| A paused app stays paused because Qefto was stopped | A time limit on the pause itself, and a check at the next start |
| App data holds logins | Always encrypted, opening asks for the passphrase, nothing in the log |
| The copy needs as much free space as the app | It's encrypted and sent in pieces, not packed whole first |
| The first copy takes days | The size and time are said before it starts; small apps go first |
| Root is gone after an update | One line: "Root isn't there any more. Last data copy: 3 January" |

## Files

`phonecopy/RootAccess.kt`, `phonecopy/AppDataCopy.kt`, `phonecopy/DataDifference.kt` (without Android, so it can be tested), `phonecopy/LockedKeys.kt`. A library for root access is chosen then, licence checked first.

## Done when

10 apps with databases are copied while they're used, 50 times, and every copy opens. Stopping Qefto in the middle never leaves an app paused. A day with one new message sends little, not the whole app.
