# Qefto 2.2.2

**One fix: albums fill in while your photos are being sorted.**

## Fixed

- **Photo albums:** the first time you tap **Sort photos** in Files, the albums now appear as they fill, with their covers. Before, the page stayed empty until the last photo was sorted.

Everything else is as in [2.2.1](https://github.com/nostafobic-dev/QEFTO/releases/tag/v2.2.1). All changes are in the [changelog](https://github.com/nostafobic-dev/QEFTO/blob/main/CHANGELOG.md).

## Updating

Install it over the Qefto you have. Your files, settings and accounts stay. Phones with 2.2.0, 2.2.1 and 2.2.2 work together on one hub.

Coming from PRISM? Qefto installs next to it, as a new app. [Step by step](https://github.com/nostafobic-dev/QEFTO/blob/main/INSTALL.md#coming-from-prism)

## Install

Download **`QEFTO-2.2.2-arm64-v8a.apk`**; it fits almost every phone. Not sure, or it won't install? Take the universal one. You need Android 11 or newer. [Install guide](https://github.com/nostafobic-dev/QEFTO/blob/main/INSTALL.md)

## Check your download

<details>
<summary>SHA-256 of each APK, and the signing certificate</summary>

**2.2.2** (versionCode 387)

| File | SHA-256 |
|---|---|
| `QEFTO-2.2.2-arm64-v8a.apk` | `40059a4d793733f12f38f055986ef2086b92e9d0e53bf88ad37e68104bc10cd0` |
| `QEFTO-2.2.2-armeabi-v7a.apk` | `2b4ff495f740e54858ed8533e2f00be0095d050703f8bf8e6acb57933614427b` |
| `QEFTO-2.2.2-x86.apk` | `0f14c5908045b4b0be49a9c1f43ad33b4ad0cee811f888bbb156822f9869f8f6` |
| `QEFTO-2.2.2-x86_64.apk` | `978b9a1b7c803f5549d99859d24d084afe32969fb537f9966eeec403f562fa47` |
| `QEFTO-2.2.2-universal.apk` | `ecc42a4cd90ae0f2c2ea6a2a72860add173e5dda56a1be9b4fc45f9a76142bf1` |

Every APK is signed with the same key as PRISM 2.0.0. Its certificate's SHA-256:

```
66:8D:15:A3:C0:6B:BA:7D:97:61:4A:BC:3B:8C:C7:61:65:20:10:8A:6E:80:A7:41:8D:B5:DA:B4:15:4D:F4:2F
```

Check a file with `sha256sum <file>` and the signature with `apksigner verify --print-certs <file>`, or with an app such as AppVerifier.

</details>
