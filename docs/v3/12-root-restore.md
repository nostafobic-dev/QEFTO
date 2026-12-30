# Part 12: Root, bringing app data back

**Goal:** apps open as they were, where that's possible, and Qefto says beforehand where it isn't.

## How it goes

1. Install the app: the same version or a newer one, never an older one than the data.
2. Check its signature: data goes only to the same app from the same maker.
3. Stop the app and swap its files.
4. Set the owner and Android's security labels on the files, or the app can't read them.
5. Empty only its cache. **Never "clear data" first:** that deletes the app's keys, and the restored data can't be opened any more.
6. Permissions and notification settings.
7. The apps' Android IDs last, all together.
8. One restart, which Qefto asks for: "Restart once, then your apps are ready."

Points 5 and 7 were learnt from [Restoid](https://github.com/hddq/restoid) (GPL-3.0). If its code is used, it's credited.

## The screen

```
Bring back app data

  Comes back            12 apps  ›
  May ask you to sign in 14 apps ›
  Not tested             5 apps  ›

  Left out
  My bank · locked to the
  old phone

  [ Bring back 31 apps ]
```

Before one app is brought back, you choose the parts: the app · its data · its game files.

**After the restart:** "31 apps are back. Open them once: do they work?" Each answer is kept on this phone and turns "Not tested" into a real label. Nothing is sent anywhere.

## On a new system

- System apps' data never goes to another phone or another system.
- A new system often means a much newer or older Android. Data from a newer Android into an older one is only brought back after a warning.
- Root modules aren't restored. The checkup lists their names so they can be installed again by hand.

## A safe way back

Before an app's data is replaced on a phone where it's already in use, Qefto keeps what's there for a day: **Undo**.

## Loopholes

| Loophole | Fix |
|---|---|
| Data from a newer app into an older one breaks it | The version is checked; the store's newer version comes first |
| The app's keys are lost by clearing it | Files are swapped, nothing is cleared |
| The app thinks it's on a strange phone | Its Android ID comes back too |
| An app doesn't open afterwards | **Undo**, or "Start it fresh", for that one app |
| It stops halfway | The app being worked on is finished or put back; the rest goes on |

## Tests with only one phone

1. Bring back **one unimportant app** on the same phone, then five.
2. Make an emergency file and open it on another device.
3. Only then a real reset or a new system.

## Files

`phonecopy/AppDataRestore.kt`, `phonecopy/AppLabels.kt`, `phonecopy/RootAccess.kt`.

## Done when

20 apps are brought back after a real reset and each has its label. A bank app and Signal are named as "won't come back" before the reset. Undo works.
