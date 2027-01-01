# Part 5: Apps

**Built on 1 January 2027, not tried on a phone.** Tested against a channel in memory and a stand-in for Android's installer: 20 apps, some in several parts, saved and installed again on a clean phone; an app from a store isn't sent twice in a month.

**To test on a phone:** whether each store opens at the app's page, apps saved on one model and installed on another, how long the first night takes, and what Android says about apps from unregistered developers.

Different from the text below:
- **An app from a store is safe as soon as it's on the list,** because its store gives it back. One that's in no store is safe only once its file has arrived. That's the checkup's rule, and Home and the Apps tab now count the same way.
- **Apps nobody else has go up before your photos, the stores' apps after them.** They'd be gigabytes in the way of the photos on the first night.
- **Apps that came with the phone** are on the list without a file: the next phone has its own, or gets them from the store.
- **An app in several parts is one `.apks` file,** read as it's sent, so no room is needed for a copy.
- **The Apps tab has the switch for it** (Keep my apps), so My data shows only what's yours: contacts, calls, messages.
- **Single apps can't be added by hand yet.** Android shows Qefto only apps with an icon; seeing keyboards needs one more line in the manifest, which is a privacy question to decide first.
- **Shizuku and root** are explained, with a line that this version can't use them yet.

**Goal:** the list of your apps is always safe, and the apps that are hard to find again are saved as files.

**What this part doesn't do:** without root, an app's own data (logins, chats, game saves) can't be copied. The page says so at the top, not in small print.

## What's saved, and when

| | When |
|---|---|
| **The list** of all apps, with version and where each came from | Every day |
| **An app's install file** | Once |
| – again, if the app is **not from a store** | At each update |
| – again, if it's from a store | At most once a month |

The last 2 versions are kept.

**Why not at every update?** 100 apps of 80 MB are 8 GB. If half of them update each week, that's 4 GB a week for files the store gives back for free.

## The screen

```
Apps
Apps only · their data needs root  ›

 All · Not saved · Not from a store

 ■ Signal          from Play
                   saved 12 Dec
 □ My bank         not saved   [Save]
 ■ NewPipe         from F-Droid
```

- The line on top says what Qefto can reach here: "Apps only", "Apps · Shizuku", or "Apps and their data · Root". A tap explains the three levels.
- **Hold to choose several:** save now, bring back, leave out.
- Apps that are saved but not on this phone are listed too, with **Install**.
- **One app's page:** save now, its copies (each with "Keep this copy"), bring back, leave this app out. With root also its data ([Part 11](11-root-backup.md)).
- People see an app's name. The technical name is only on its own page.

## Installing again

- **From the store** when it's there, **from the saved file** when it isn't.
- Android asks for each new app. Qefto lines them up, so each one is a single tap and the next opens by itself. With Shizuku or root it's all at once.
- Chrome and Android's web viewer always come from the store.
- Some apps [may refuse to work](https://developer.android.com/google/play/integrity/remediation) if they didn't come from Play. That's a reason to use the store first.
- Google's [developer check](https://developer.android.com/blog/posts/android-developer-verification-2027) starts worldwide in 2027. After it, apps from unregistered developers need extra steps. Qefto marks apps that aren't from a store and says so early.

## Seeing every app

Qefto sees every app with an icon, without asking for more. Apps without one, such as some keyboards, can be added by hand. With Shizuku or root it should see them all. **To test.**

## Loopholes

| Loophole | Fix |
|---|---|
| Stores give each phone its own parts of an app, so a saved app may not fit another phone | Store first; the saved file says which phone it's from |
| The saved app is older than its data | Never put data into an older app |
| A saved app was changed on the way | Its signature is checked against the one written down when it was saved |
| Paid apps | Come back from the store account. The file alone may not open |

## Files

`phonecopy/AppsCopy.kt` (the list), `AppFiles.kt` (the files), `AppsBack.kt` (installing again), `AppsScreen.kt`. Already there and used again: `files/PhoneFiles.kt` (`AppBackup`: app list, saving with all parts), `files/ApkInstaller.kt`, `files/Installers.kt`.

## Done when

20 apps, some with several parts, are saved and installed again on a clean phone. An app from a store isn't uploaded twice in a month.
