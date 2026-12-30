# Part 9: Messages, bringing back

**Goal:** old messages are back in the phone's messaging app, once each, and nothing that arrives meanwhile is lost.

## How it goes

Android lets only the phone's chosen SMS app write messages.

**With the helper app**

1. The phone's messaging app must be installed first. That's why messages come after apps.
2. Android asks: "Make Qefto Messages your SMS app?" Qefto explains it first: "Only for a few minutes."
3. The helper writes the messages.
4. Qefto asks to give the job back. **A notice stays until that's done.**

**With Shizuku or root** there's no question: Qefto switches on the hidden permission to write messages for itself, writes, and switches it off. [Restoid](https://github.com/hddq/restoid) (GPL-3.0) does it this way; that was read in its code, not tried. If its code is used, it's credited.

## Rules

- **No doubles.** The same message is found by number, date and text. +880 1712… and 01712… count as the same number.
- **Messages that arrive meanwhile** are saved by the helper like by any SMS app, with a notification.
- Picture messages that arrive in those minutes: **to test.** Until it's proven, the page says: "Picture messages sent to you now may not arrive."
- If it stops, it goes on without doubles.

## Afterwards

Google Messages may not show the old messages at once. If it's the SMS app, Qefto says so and opens its App info page: "Clear its **cache**, not its data."

## The screen

```
Bring back 1,204 messages

  1  Qefto Messages becomes your
     SMS app for a few minutes
  2  The messages are written
  3  You switch back to Messages

  [ Start ]

  ─ after ─
  Still to do
  Your SMS app is Qefto Messages
  [ Switch back to Messages ]
```

## Loopholes

| Loophole | Fix |
|---|---|
| The person forgets to switch back | A notice that can't be swiped away; the helper saves incoming SMS meanwhile |
| A message arrives during the switch | The helper receives it from the first second |
| Sending doesn't work while the helper has the job | It says so before the start. The helper only receives |
| The same messages twice, from Google's backup and from Qefto | Found and skipped |

## Files

`helper/` (receiving and writing), `phonecopy/MessagesRestore.kt`, `phonecopy/SameNumber.kt`.

## Done when

5,000 messages come back once, also when the restore is stopped and started three times. Ten SMS sent during a restore are all there afterwards. Tried on two makers' phones, or on one phone and an emulator.
