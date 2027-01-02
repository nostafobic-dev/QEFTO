# Qefto 3.0.0: the script

What 3.0.0 will do, how each piece works, how it looks, what can go wrong, and when it counts as finished. Written 30 December 2026.

**Built, and waiting for a test on a phone: Part 1 (the fixes), Part 14 (the fifth side), Parts 2 to 7 (Home and the setup, the checkup, contacts and calls, apps, restore, the emergency file). The rest isn't built yet, and details will change.** A clickable demo came first and was agreed on 1 January 2027; what it changed is in the parts below.

## What's new

- **Switch, a new side.** It keeps a copy of your phone by itself, tells you honestly what isn't safe yet, and brings it back on the next phone.
- **Clipboard sync.** Copy on one device, paste on another.
- **Fixes** for problems found in 2.2.2.

**The interface stays, refined at most:** small touches to spacing, sizes and buttons, with everything where it is now. A new look for the whole app was part of this plan and was dropped on 30 December 2026: people who use Qefto shouldn't have to learn it again. Switch is drawn with the cards, rows, colours and themes the app already has.

## The parts

Each part is one file and can be built by itself, in this order. Part 14 was built before Part 2: it's how Switch is opened.

| # | Part | For whom |
|---|---|---|
| – | **Demo**, in today's look: Switch's Home, the checkup, one fix, a new phone filling up | Decided before any code |
| 1 | [Fixes](01-fixes.md): stuck notifications, wrong storage numbers | Everyone |
| 2 | [Switch: Home and first setup](02-switch-home.md) | Everyone |
| 3 | [The checkup](03-checkup.md) | Everyone |
| 4 | [Contacts and calls](04-contacts-and-calls.md) | Everyone |
| 5 | [Apps](05-apps.md) | Everyone |
| 6 | [Restore](06-restore.md) | Everyone |
| 7 | [Emergency file](07-emergency-file.md): a copy without Telegram | Everyone |
| | **Stop here: one test version on a real phone** | |
| 8 | [Messages: backing up](08-messages-backup.md) | With Shizuku or root |
| 9 | [Messages: bringing back](09-messages-restore.md) | With Shizuku or root |
| 10 | [Shizuku](10-shizuku.md) | People who use Shizuku |
| 11 | [Root: backing up app data](11-root-backup.md) | Rooted phones |
| 12 | [Root: bringing app data back](12-root-restore.md) | Rooted phones |
| 13 | [Clipboard sync](13-clipboard-sync.md) | Everyone; by itself with Shizuku or root |
| 14 | [The fifth side](14-fifth-side.md) and the logo | Everyone |

## What Switch can reach

| | Nothing extra | Shizuku | Root |
|---|---|---|---|
| Photos, videos, folders (in Cloud › Backup) | ✅ | ✅ | ✅ |
| Contacts, call log | ✅ | ✅ | ✅ |
| Messages (SMS, MMS) | ❌ | ✅ | ✅ |
| Encrypted RCS chats, Android 17+ | ❌ | To test | To test |
| App install files | ✅ | ✅ | ✅ |
| Installing them again | One tap each | ✅ all at once | ✅ all at once |
| Apps' permissions, Wi-Fi passwords, game files | ❌ | ✅ | ✅ |
| **Apps' own data: logins, chats, saves** | ❌ | ❌ | ✅ for most |
| Bank apps, authenticators, Signal | ❌ | ❌ | ❌ mostly: sign in again |

The last row is Android's own limit. Those apps lock their data with a key that never leaves the phone.

## Rules for every part

1. **A copy counts as safe only when it's off this phone and has arrived.** Not when it's made, not while it waits.
2. **Say what Qefto can't see.** Never "everything is backed up".
3. **Deleting never travels.** Something deleted on the phone stays in the copy.
4. **Every phone has its own set.** An empty new phone can't overwrite the old one's copy.
5. **Everything in Switch is encrypted on the phone** before it leaves. This can't be turned off.
6. **Nothing depends on Shizuku or root.** Without them the rest goes on.
7. **Ask for a permission only when it's needed,** with one line on why. Every "no" is fine.
8. **Content never goes into the log:** no names, numbers, message texts, codes or copied text.
9. **Nothing is restored, erased or replaced without asking.**
10. **One home for each thing.** Photos and folders stay in Cloud › Backup. Contacts, calls, messages and apps are in Switch.

## The four marks

The same everywhere in Switch. The word always stands beside the mark, so nobody has to know colours or shapes.

| Mark | English | Bangla |
|---|---|---|
| Solid | Safe | নিরাপদ |
| Hollow | Not safe yet | এখনো নিরাপদ নয় |
| Half | You said so | আপনি বলেছেন |
| Dotted | Qefto can't see this | Qefto এটা দেখতে পারে না |

## What it never promises

- That bank and authenticator apps come back as they were.
- A restore without any taps, unless Shizuku or root is there.
- Messages without Shizuku or root.
- RCS chats on Android 16 and older.
- That an app's data opens on another phone, until someone has tested that app.
- That Telegram keeps an account forever. Heavy uploading can slow an account down, and Telegram's terms don't mention using it for storage. The [emergency file](07-emergency-file.md) is the second copy.

## Tests before 3.0.0

- **Made-up data first:** contacts, calls, messages and apps are backed up, erased and brought back, with broken and stopped uploads.
- **1,000 files** up, down and compared, before any screen may say "Safe".
- **One night** of automatic backup on a real phone.
- **One real reset.** The tester has an emergency file on another device first, and has opened it there.
- **Both languages, large text, small phones** for every screen.
- The privacy policy and the agreement in the app change **before** the first version that reads contacts, calls or messages.

## Still open

- The final name, after a check that it's free to use.
- Everything marked **To test**: expected, but not tried on a phone.

How it's published in each store isn't covered here.
