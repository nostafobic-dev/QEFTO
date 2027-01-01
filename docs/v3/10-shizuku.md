# Part 10: Shizuku

**Goal:** people who use Shizuku get more, and nobody else notices it.

[Shizuku](https://github.com/RikkaApps/Shizuku-API) is a free app that lets other apps do what a computer can do over USB debugging. It's more than normal and far less than root: **it can't open other apps' private data.**

## What it adds

| # | What | Sure? |
|---|---|---|
| 1 | **Install all apps at once** on a new phone | Other backup apps do it |
| 2 | **Give apps their permissions back,** with special ones like accessibility and battery | Other backup apps do it |
| 3 | **Copy game files** in `Android/data` and `obb` | Other backup apps do it |
| 4 | **Copy Wi-Fi** names and passwords, Android 11+ | Other backup apps do it |
| 5 | **Messages** ([Part 8](08-messages-backup.md)), perhaps encrypted RCS chats too | To test |
| 6 | **Clipboard sync by itself** ([Part 13](13-clipboard-sync.md)) | To test |
| 7 | **See every app,** also the ones without an icon | To test |
| 8 | **Pause an app** while its files are copied | To test |

Later, if people want it: Android's own settings, and Health Connect on Android 16+.

## How it's offered

- **Once, in the first setup:** "Do you use Shizuku?" **Connect** · **What's that?** · **Skip**.
- After Skip it's only in Settings. No reminders.
- **What's that?** explains it in four lines and links to Shizuku's own page. Qefto doesn't install it.
- During a restore, one line says what it would add ([Part 6](06-restore.md)).

```
Shizuku                 connected
Installs all apps at once, and copies
Wi-Fi, permissions and game files.

  It stops when the phone restarts.
  Qefto goes on without it and tells
  you what's waiting.
```

## When it's off

Shizuku stops at every restart. Newer versions can [start by themselves on Android 13+](https://github.com/RikkaApps/Shizuku/releases) when the phone joins a trusted Wi-Fi. How well that works on different phones is still to test.

- The normal backup goes on.
- One quiet line on Home: "Shizuku is off · Wi-Fi and game files are waiting". No notification.

## Safety

- Qefto uses it only for the list above.
- Every use has its own switch, and one switch turns it all off.
- Wi-Fi passwords are encrypted like everything else and never shown on screen.

## Loopholes

| Loophole | Fix |
|---|---|
| Shizuku is off when the nightly backup runs | What needs it waits; the rest doesn't |
| A phone maker changes how it behaves | Each use is tried once and turned off by itself if it fails, with a line in the log |
| Game files are huge | Off at first, with the size beside each game |

## Files

`phonecopy/Access.kt` (which level is there: nothing extra, Shizuku or root), `phonecopy/ShizukuAccess.kt`, `phonecopy/WifiCopy.kt`, `phonecopy/PermissionsCopy.kt`, the Shizuku library (licence checked before it's added).

## Done when

Everything works the same with Shizuku missing, off, stopped in the middle, and refused. 20 apps install with one tap, with their permissions.
