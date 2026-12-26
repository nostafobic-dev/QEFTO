# Qefto 2.2.1

**Fixes from using 2.2.0, and more room on every page.**

## New

- **A broadcast's password while it's on.** See it, copy it, change it, or add one to a broadcast that's already live. A new password counts at once: whoever is watching is asked for it, and what they were playing stops.
- **The same from a browser.** A broadcast you started on the hub's page has its password in a row, and a page for its videos: search, order, add and remove them while it's on.
- **Photos and videos from the cloud open at once,** on their preview, and turn sharp or start playing by themselves.
- **More of each page on the screen.** The switch between a page's views is slim and stands beside the title. A broadcast's Stop is beside its title, and the order of its videos is at the bottom, by your thumb.

## Fixed

- **The Safe:** a file you save from it arrives, also when the Safe locks before it's done. The Safe still locks at once.
- **Photos stay in Qefto:** one found with Cloud → Search, or received over the hub, opens in Qefto's own viewer, not in another app. Received videos and songs play in Qefto too.
- **Cloud:** moving and deleting say how it really went, also without internet. Search asks before it downloads a document, and a song it finds has the others after it.
- **Messages** show over the photo viewer, and a tap that can't work says why, in a dozen more places.
- **App files** open in the installer you use. Qefto asks once if there's more than one, and you can change it in **You → Settings → Files**.
- **Jumping in a video** goes on without a stop: the picture plays on at once and the sound joins it.
- **Player:** swipe to unlock from anywhere on the bar. The lock stays under your finger, and the controls come right in.
- **Transfers:** stop just the file that's going now, for backups, sending and receiving. The progress at the top and in notifications counts the whole send.
- **Hub:** its notification no longer says that sharing is on when no device can reach it, and goes when you close Qefto then.
- **Hub:** addresses have a copy button, and one QR code is left: the pairing code's, which opens the page with the code filled in. Remote access is above the devices.
- **Hub:** texts from other devices are under Clipboard only; Receive is for files.
- **Bangla:** the Wi-Fi button on the Hub page keeps its icon.

All of it is in the [changelog](https://github.com/nostafobic-dev/QEFTO/blob/main/CHANGELOG.md).

## Updating

Install it over the Qefto you have. Your files, settings and accounts stay. Phones with 2.2.0 and 2.2.1 work together on one hub.

Coming from PRISM? Qefto installs next to it, as a new app. [Step by step](https://github.com/nostafobic-dev/QEFTO/blob/main/INSTALL.md#coming-from-prism)

## Install

Download **`QEFTO-2.2.1-arm64-v8a.apk`**; it fits almost every phone. Not sure, or it won't install? Take the universal one. You need Android 11 or newer. [Install guide](https://github.com/nostafobic-dev/QEFTO/blob/main/INSTALL.md)

## Check your download

<details>
<summary>SHA-256 of each APK, and the signing certificate</summary>

**2.2.1** (versionCode 386)

| File | SHA-256 |
|---|---|
| `QEFTO-2.2.1-arm64-v8a.apk` | `e0e3843c3354b3f4bce3d62b4fec3f60191cde02f974b9636951484a6a934a23` |
| `QEFTO-2.2.1-armeabi-v7a.apk` | `3037c22e6d3376761f13ea410a801596ff71abb47847a9fbf1538d6a7c8f28b9` |
| `QEFTO-2.2.1-x86.apk` | `2033412dc73613d426e67bf920213653800c0423acb39c9d22a6733f28c411fe` |
| `QEFTO-2.2.1-x86_64.apk` | `0b99f70236661ca604890e4444d4afc944d8dfbfbc848fa69a979a2005b6a8a2` |
| `QEFTO-2.2.1-universal.apk` | `02a3d94dfd438f9f6f92f6cbc44c57d056b6225bdb4c6263ca01a441222103df` |

Every APK is signed with the same key as PRISM 2.0.0. Its certificate's SHA-256:

```
66:8D:15:A3:C0:6B:BA:7D:97:61:4A:BC:3B:8C:C7:61:65:20:10:8A:6E:80:A7:41:8D:B5:DA:B4:15:4D:F4:2F
```

Check a file with `sha256sum <file>` and the signature with `apksigner verify --print-certs <file>`, or with an app such as AppVerifier.

</details>
