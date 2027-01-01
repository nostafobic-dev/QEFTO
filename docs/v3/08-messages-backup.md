# Part 8: Messages, backing up

**Goal:** every SMS and picture message is kept once, also those you delete later. **With Shizuku or root.**

## Why only then

Google Play Protect can [block an app downloaded with a browser](https://developers.google.com/android/play-protect/warning-dev-guidance) if it asks to read SMS. If Qefto asked for that itself, some people couldn't install Qefto at all. A second small app for it was part of this plan and was dropped on 1 January 2027: one more app to install, trust and keep, for one thing.

[Shizuku](10-shizuku.md) and root can read messages without that permission. Without them, Home and the checkup say so in one line, and never count messages as safe. **Leave messages out** is always there too: then they're named as left out and no longer asked for.

## What's copied

- **SMS and MMS:** text, pictures, number, date, read or not, which SIM.
- **One history, not a pile of copies.** Each message is kept once. Every few hours only the new ones are added.
- Messages deleted on the phone stay in the copy. "Keep deleted messages" can be turned off.
- **"Leave out one-time codes"** is on. Codes from banks are worthless after minutes and only a risk.

## Encrypted RCS chats

On Android 17, encrypted RCS chats are left out when an app reads the messages the normal way, [without any error](https://www.swiftbackup.app/issues). Qefto never keeps quiet about it: the Messages card says "Encrypted RCS chats aren't in this copy". Whether Shizuku or root can read them: **to test.** On Android 16 and older they can't be read.

A missing RCS chat never stops the rest of the backup.

## The screen

```
Messages                       [on]
■ 1,204 safe · today 03:12
◌ Encrypted RCS chats
  aren't in it

  Keep deleted messages        [on]
  Leave out one-time codes     [on]
```

No message text is ever shown here. Opening the copy asks for the fingerprint or the passphrase.

## Loopholes

| Loophole | Fix |
|---|---|
| Shizuku stops at a restart, and nobody notices that no messages are copied | The card turns hollow: "Shizuku is off. No new messages since 3 January" |
| Messages hold bank codes | Left out by default, and nothing goes into the log |
| Someone believes their messages are safe | Without Shizuku or root they're hollow everywhere, with the reason |

## Files

`phonecopy/MessagesCopy.kt`, `phonecopy/Access.kt`, `PRIVACY.md` and `PRIVACY.bn.md`.

## Done when

5,000 made-up messages with pictures are copied; a second run adds nothing. The app's manifest has no SMS permission (a test checks it).
