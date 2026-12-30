# Part 8: Messages, backing up

**Goal:** every SMS and picture message is kept once, also those you delete later.

## The helper app

Google Play Protect can [block an app downloaded with a browser](https://developers.google.com/android/play-protect/warning-dev-guidance) if it asks to read SMS. If Qefto asked for that itself, some people couldn't install Qefto at all.

So messages get a second, very small app: **Qefto Messages**.

- It holds the SMS permission. Qefto doesn't ask for it.
- It's signed with the same key, and only Qefto can talk to it.
- It has no screen of its own except one line: "Works with Qefto".
- It has no internet permission. Messages go to Qefto, which encrypts them.
- **With Shizuku or root it isn't needed** ([Part 10](10-shizuku.md)).

Qefto offers it only when Messages is turned on: "Messages need a small helper app. Android will ask you to install it."

**To test early:** whether Play Protect also blocks the helper in some countries. Then Shizuku or root is the way there. On Android 15 and newer it may also need ["Allow restricted settings"](https://www.androidauthority.com/android-15-restricted-settings-sideloading-3481098).

## What's copied

- **SMS and MMS:** text, pictures, number, date, read or not, which SIM.
- **One history, not a pile of copies.** Each message is kept once. Every few hours only the new ones are added.
- Messages deleted on the phone stay in the copy. "Keep deleted messages" can be turned off.
- **"Leave out one-time codes"** is on. Codes from banks are worthless after minutes and only a risk.

## Encrypted RCS chats

On Android 17, encrypted RCS chats are left out when an app reads the messages the normal way, [without any error](https://www.swiftbackup.app/issues). Qefto never keeps quiet about it:

- The Messages card says: "Encrypted RCS chats aren't in this copy."
- **Add them now:** the helper becomes the SMS app for a moment, reads them, and gives the job back. Android asks each time.
- With Shizuku or root it should happen by itself. **To test.**
- On Android 16 and older they can't be read. The card says that too.

A missing RCS chat never stops the rest of the backup.

## The screen

```
Messages                       [on]
■ 1,204 safe · today 03:12
◌ Encrypted RCS chats
  aren't in it         [Add now]

  Keep deleted messages        [on]
  Leave out one-time codes     [on]
```

No message text is ever shown here. Opening the copy asks for the fingerprint or the passphrase.

## Loopholes

| Loophole | Fix |
|---|---|
| The SMS permission blocks installing Qefto | The helper app |
| Another app pretends to be Qefto and asks the helper for messages | It answers only an app signed with the same key |
| Messages hold bank codes | Left out by default, and nothing goes into the log |
| The helper is removed | The card turns hollow: "The helper app is gone. No new messages since 3 January" |

## Files

A new module `helper/` (its own small app), `phonecopy/MessagesCopy.kt`, `phonecopy/HelperLink.kt`, `PRIVACY.md` and `PRIVACY.bn.md`.

## Done when

5,000 made-up messages with pictures are copied; a second run adds nothing. The main app's manifest has no SMS permission (a test checks it). An app with another signature gets no answer from the helper.
