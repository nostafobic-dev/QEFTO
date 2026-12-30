# Part 1: Fixes

**Goal:** what 2.2.2 gets wrong is fixed before anything new is built on it. Switch uses the same uploads and notifications.

## 1. Notifications that freeze or stay at 100%

**What people see**

- Telegram limits the speed, the transfer waits, then goes on. The notification doesn't.
- A backup is done, but its notification stays at 100% beside "Backup complete". The Live Update does the same.

**What the code shows**

| | Cause | How sure |
|---|---|---|
| A | The phone's system ends Qefto in the middle of a backup. Android then restarts WorkManager's service by itself and hands it the **last** notification again. No backup is running behind it, so it never moves | Read in WorkManager 2.10.3. A test phone's log shows such restarts. **Must be reproduced first** |
| B | An update that Android refuses is remembered as shown, so it isn't sent again (`CameraBackupWorker`) | In the code |
| C | `CloudService` updates every time the size in the text changes, which can be more often than Android allows. Android drops the extra ones, and the last one can be among them | In the code; effect to test |

**Reproduce it first**

1. Start a folder backup with a large file, end Qefto's process from a computer, and watch the notification.
2. Make up a Telegram limit in a test, let it end, and check that the next update arrives.

**The fix**

- **One owner.** One class shows the running notification for uploads, downloads and folder backup. Today three places do.
- At most one update a second. The last one is always sent.
- A refused update is tried again.
- **Cleaned up at every start and every end.** If nothing is running, the running notification goes, and so does the leftover service.
- Every start, end and refusal gets one line in the log.
- While Telegram limits the speed, the notification says so: "Telegram is limiting the speed. It goes on by itself."

**Done when** the tests above pass 20 times in a row, and one night of backup leaves no running notification behind.

## 2. Android's 6-hour limit

On Android 15 and newer, this kind of background work may run for [6 hours in 24](https://developer.android.com/develop/background-work/services/fgs/timeout). Opening the app starts the count again. Today the service just stops.

- Say it: "Paused by Android. Open Qefto to go on."
- Make sure a service with nothing to do never uses up the time (cause A above does exactly that).
- **To test:** Android's [user-started transfers](https://developer.android.com/develop/background-work/background-tasks/uidt) for uploads a person starts. They follow other rules.

## 3. Large uploads that start over

Encrypted files go up in parts of 512 MB. If the phone ends Qefto during a part, that part starts again from zero.

- After the phone has ended Qefto during an upload once, use smaller parts, such as 128 MB.
- Measure first that this doesn't make uploads slower.
- Files already in the cloud stay as they are and open as before.

## 4. Storage numbers that don't match Android's

Qefto adds up how long its files are. Some files have empty stretches that take no space, so the sum is too high.

- Count the space files really take (`st_blocks`), in Cloud's settings, the automatic clean-up and Clean.
- **Done when** the number is close to Android's own App info, and a test file with a large empty stretch is counted right.

## 5. The right background settings on changed systems

Qefto picks the "keep running" steps from the phone maker's name. On a custom ROM that name can be wrong, and the steps open nothing.

- Look for which settings pages are really on the phone, and only then at the name.
- If none open, say so and show Android's own battery page.

## 6. To look into

The player's ambient light logs an error over and over when the picture can't be read. Find out why, and stop trying after a few times.

## Files

`cloud/CameraBackup.kt`, `cloud/CloudService.kt`, `DownloadService.kt`, `DownloadScheduler.kt`, `TransferNotices.kt`, `cloud/CloudEngine.kt` (part size), `CloudSettingsPage.kt`, `cloud/CopiesAutoClear.kt`, `StorageTidy.kt`, `PhoneMaker.kt`, `BackgroundGuide.kt`.
