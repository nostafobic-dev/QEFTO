# Part 13: Clipboard sync

**Goal:** copy a text on one device, paste it on another.

The Hub already has a shared clipboard, where a text is sent by hand. This part adds **Sync by itself**.

## What works where

| Device | Sending what you copy | Getting what others copied |
|---|---|---|
| Android, with Shizuku or root | By itself | By itself |
| Android, without | One tap | By itself, while connected to the hub |
| Browser | Paste into the page, as now | Tap **Copy**, as now |
| Computer app (later) | By itself | By itself |

**Why one tap?** Since Android 10, an app may read the clipboard [only while it's on screen, or if it's the keyboard](https://developer.android.com/about/versions/10/privacy/changes). Shizuku and root have a permission of the system for it. **To test** on Android 17.

**The one tap:** a Quick Settings tile "Send clipboard", the button on the Hub's notification, or Android's share menu (already there).

## Settings

```
Clipboard sync                 [on]
Send what I copy               [on]
Put what others copy
on my clipboard                [on]

  Devices
  [x] Laptop
  [x] Tablet
  [ ] Rafi's phone

  Leave out passwords          [on]
  Leave out one-time codes     [on]
```

- Off at first. Turning it on says what happens: "Everything you copy goes to the devices you choose."
- **Only your chosen devices.** A new device is never added by itself.

## The list

```
Clipboard

  Laptop · 14:20
  https://example.org/…     [Copy]
  This phone · 14:02
  Flat 4B, House 12…        [Copy]
```

Every text shows which device it came from and when. It can be removed, for everyone if it was yours.

## Rules

- Text and links first, up to 10,000 characters, the last 30. Pictures later.
- The list lives only on the phone that runs the Hub, in memory. It's gone when the Hub stops. **It never goes to Telegram** and never into the log.
- What came from another device isn't sent out again, or two phones would play ping-pong.
- Texts that apps mark as sensitive, as password managers do, are never sent.
- It works while the Hub is running and the devices are connected.

## Browsers on an open network

Qefto phones are always encrypted. A browser on plain `http://` isn't, so someone on the same Wi-Fi could read along.

- What's synced **by itself** isn't sent to such a browser. The page says why.
- It works after switching to **Encrypted browsers only**, or if you allow it for your own Wi-Fi.
- Texts sent by hand work as before.

## Loopholes

| Loophole | Fix |
|---|---|
| A password goes to every device | Marked texts are never sent; one-time codes are left out; only chosen devices |
| An app doesn't mark its passwords | "Pause for 5 minutes" on the notification |
| Too many copies at once | At most 20 a minute, as now; only the last one counts |
| Android shows "Qefto pasted from…" each time | To test with Shizuku and root |
| The other phone's clipboard changes without anyone noticing | A small line: "Copied from Laptop". Can be turned off |

## Files

`HubBoard.kt`, `Sharing.kt`, `HubScreen.kt` (`ClipboardPage`), `assets/hub/hub.js`, new `ClipboardSync.kt` and `ClipboardTile.kt`, `phonecopy/Access.kt` (Shizuku or root), `PRIVACY.md` and `PRIVACY.bn.md`.

## Done when

100 texts are copied in turns on two phones: each arrives once, none comes back, and a marked password never leaves. A browser on `http://` gets nothing by itself.
