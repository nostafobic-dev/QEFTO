# Part 9: Messages, bringing back

**Goal:** old messages are back in the phone's messaging app, once each. **With Shizuku or root.**

## How it goes

Android lets only the phone's chosen SMS app write messages. With Shizuku or root, Qefto switches on the hidden permission to write messages for itself, writes, and switches it off. [Restoid](https://github.com/hddq/restoid) (GPL-3.0) does it this way; that was read in its code, not tried. If its code is used, it's credited.

Without them, the messages wait: "1,204 messages wait. This phone needs Shizuku or root to take them." **Connect** brings them then, and nothing else is done twice.

The phone's messaging app must be there first. That's why messages come after apps.

## Rules

- **No doubles.** The same message is found by number, date and text. +880 1712… and 01712… count as the same number.
- **Messages that arrive meanwhile** go to the phone's own messaging app as always: it stays the SMS app the whole time.
- If it stops, it goes on without doubles.

## Afterwards

Google Messages may not show the old messages at once. If it's the SMS app, Qefto says so and opens its App info page: "Clear its **cache**, not its data."

## Loopholes

| Loophole | Fix |
|---|---|
| Qefto is stopped while it may write messages | The permission is switched off again at the next start, before anything else |
| The same messages twice, from Google's backup and from Qefto | Found and skipped |
| Shizuku stops in the middle | It says where it is, and goes on once it's back |

## Files

`phonecopy/MessagesRestore.kt`, `phonecopy/SameNumber.kt`, `phonecopy/Access.kt`.

## Done when

5,000 messages come back once, also when the restore is stopped and started three times. Tried on two makers' phones, or on one phone and an emulator.
