# StarMoe Box

Android app that reads the **BanG Dream! Our Notes** save off the phone, decrypts it on the device and uploads its
player data (`_player`), **unchanged**, to the StarMoe backend (starmoe-api, "Game saves") under the user's
StarMoe Passport account.

Kotlin, Jetpack Compose, Material 3 (dynamic color on Android 12+), Logto Android SDK v3, root (native `su`, or
Shizuku as a root fallback).

| Build | Packages | Upload as |
| --- | --- | --- |
| International (TW/HK/MO, EN, KR) | `com.bilibili.sirius.official` (official site), `com.bilibili.sirius` (Google Play) | `intl` |
| Japan | `com.bushiroad.sirius` | `jp` |

There is no mainland China build of the game. Both international packages are scanned; when the same account
turns up in both, the newer file wins.

## How it works

1. **Sign in** with StarMoe Passport (Logto at `passport.star.moe`) in a Custom Tab when uploading. Reading and
   exporting local player data do not require login. The app asks for an access
   token for the API resource `https://passport.bdon.moe` with `saves:read saves:write`.
2. **Read (root required).** Since Our Notes 1.3.1 the game keeps its saves in the app-private
   `/data/user/0/<package>/files/<hex hash>/` directory. Android gives no other app access to that path — not
   even the shell user (uid 2000) that adb and non-root Shizuku run as — so Box needs root: it runs commands
   through native `su` (KernelSU / Magisk / APatch, or a rooted virtual machine) and falls back to a Shizuku
   server that itself runs as root when the phone has no `su`. It verifies `id -u` is 0 before scanning (a
   non-root Shizuku gets a clear "需要 root" result instead of an empty scan). `su` is run with `-M` (the
   global mount namespace), because a plain `su` inherits the app's per-app namespace where other apps'
   `/data/user/0` entries are hidden; when `-M` is not supported the plain path is tried first and
   `/proc/1/root/data/user/0/<package>/files` (init's global view) second. Box lists `files/` of each
   installed build, enters hex-named account directories (names are content hashes), and reads their small
   files. The old `Android/data/<package>/files/` directory is still scanned for game versions before 1.3.1.
3. **Decrypt** each candidate: `magic[32] ‖ iv[32] ‖ Rijndael-256-CBC(key, iv, PKCS#7(json))` — Rijndael with a
   **256-bit block**, not AES (`crypto/Rijndael.kt`, checked against BouncyCastle in tests). The file that
   decrypts to JSON with a top-level `_player` holding a valid `_profileId` (the in-game player ID) is the save.
4. **Upload** only `_player`: its value is cut out of the decrypted text byte for byte (`save/JsonSlice.kt`), not
   parsed and re-serialized, so numbers, key order and spacing are the game's own. The rest of the save stays on
   the phone. `PUT {API_BASE}/api/me/saves/{intl|jp}`, gzip level 9 on the wire (the server stores and serves that gzip as is), `Authorization: Bearer <access token>`.
   The server names the file after `_profileId` and keeps the latest upload per account.

### Other ways to read

Reading the game's own directory on 1.3.1+ requires root. Without root, the only option is a folder or file
copied out of the phone beforehand.

| | Any Android |
| --- | --- |
| **Root** (native `su`, or Shizuku as a root fallback) | yes |
| **Pick a folder or files**: the account folder (`files/<hex hash>/`) copied out with root or a PC, single save files, a Box JSON export, or the PC tool's `账号包.zip` | yes |

A picked folder or file does not say which build it came from, so the user names it first. Every source feeds
the same `SaveCollector`: each small file is tried, the ones that decrypt to a valid `_player` are saves, and
the newest copy of an account wins. The game's asset caches (`EncryptedBundles`, `Addressables`, …) are never
entered.

### Export a local backup

After reading a save, tap **导出 JSON** on its **本机存档** card and choose a destination in the system file
picker. No Passport login or server connection is needed. Cancelling the picker does not export anything.
The filename is `starmoe-{intl|jp}-{profileId}.json`; the player data is plaintext, so keep the file private.

The versioned JSON envelope contains `_starmoeBox` (`version: 1`, `server`, original file `modifiedAt` in
Unix milliseconds) and the original `_player` bytes. Unknown fields, large numeric IDs, whitespace and
number formatting are preserved. This backs up **player data**, not the full encrypted game save; it cannot
be copied into the game to restore an account, and does not back up the game's other files or resources.

To use it again, choose **选择文件**, select its original game server, then pick the exported JSON (or a
folder/zip containing it). Box checks the envelope version, server and player ID and uses the original save
timestamp when selecting the newest copy. Exports do not alter or delete game files or cloud saves.

## Configuration

Build properties (`-P` on the command line or `gradle.properties`):

| Property | Default | |
| --- | --- | --- |
| `passportAppId` | `8qgrfp21mgcbkq5nvceaz` | App ID of the **Native** app `StarMoe Box` in the Logto console (public; native apps have no secret) |
| `passportEndpoint` | `https://passport.star.moe` | Logto endpoint |
| `apiResource` | `https://passport.bdon.moe` | Logto API resource = starmoe-api `PASSPORT_API_RESOURCE` |
| `apiBase` | `https://passport.bdon.moe` | starmoe-api's public origin (`https://bdon.moe` works too, through the site's `/api` proxy) |

Two different hosts: `passport.star.moe` is the Logto sign-in itself; `passport.bdon.moe` is starmoe-api, the
backend that stores the saves.

### Logto console

1. **API resources**: `https://passport.bdon.moe` with permissions `saves:read`, `saves:write`.
2. **Roles**: grant both permissions to the default user role, or tokens come without them (uploads answer 403).
3. **Applications → Native (Android)** `StarMoe Box`: redirect URI and post sign-out redirect URI
   `moe.starmoe.box://moe.starmoe.box/callback`.

## Build

JDK 17, Android SDK 35. `local.properties` points at the SDK (`sdk.dir=…`).

```bash
./gradlew testDebugUnitTest
./gradlew assembleRelease
# app/build/outputs/apk/release/app-release.apk (R8-shrunk, about 1.3 MB)
```

Behind a slow network, point Gradle at a local proxy for the first dependency download, e.g. mihomo:
`./gradlew … -Dhttps.proxyHost=127.0.0.1 -Dhttps.proxyPort=7897 -Dhttp.proxyHost=127.0.0.1 -Dhttp.proxyPort=7897`.

Release builds are signed with the debug key until a release keystore is configured.

## Save key

The magic (`b50b23a5…10b8e30`, the 32-byte `Salt` CryptProvider's constructor loads) was checked in the
global-metadata of intl `com.bilibili.sirius` 1.0.2 and jp `com.bushiroad.sirius` 1.0.4, and the key is the one
both builds' master-data configs use. If a game update changes either, saves stop decrypting and the scan shows
"没有存档"; update `save/SaveCodec.kt`.

## License

Apache License 2.0. See [LICENSE](LICENSE).

The official build receives the save decryption parameters through GitHub Actions Secrets; source builds without
those secrets use deterministic test values and cannot decode real game saves. The encoded form in the official
APK is only light obfuscation, not a security boundary.

### Login expiry and app updates

If Passport can no longer refresh a token, Box shows **登录已过期，请重新登录。** and restores the sign-in
button. Network failures do not clear stored credentials, and local player data is retained.

Box checks the latest stable GitHub Release once per day when launched. **应用更新 → 检查更新** runs a manual
check at any time. A newer stable `vMAJOR.MINOR.PATCH` tag shows the release notes and a **下载新版本** link to
the official release page. Failed checks can be retried and do not block local reading or exporting.

For an isolated UI test installation, build debug with `-PpreviewBuild=true` (package `moe.starmoe.box.preview`).
The login-expiry instrumentation fixture requires this isolated package and injects a synthetic Logto error;
it never runs against the regular app's login. This preview does not have a registered Passport redirect or
production save keys unless separately configured, and is not a replacement for the signed release.
