# Canyou

> A lightweight Windows LAN-sharing utility in a single EXE. Scan the QR code to browse, preview, download, and upload files, or exchange messages in a shared chat room. Includes an optional access password, online devices, and light/dark themes.

[简体中文](./README.md) · **English**

📦 Repository: **<https://github.com/IsErWa/canyou>**

---

## 📸 Screenshots by Scenario

The desktop-app and bandwidth-settings screenshots show the current `dev` build; web screenshots retain the actual `v2.0.0` interface. All folders, passwords, devices, and messages are isolated demo data. Desktop pages use a 1440 × 900 viewport; mobile screenshots use a browser-emulated 390 × 844 viewport, not a physical-phone test. The application UI is currently in Chinese.

The download-history panel, its top-bar entry, the desktop app's “打包直装 / 打包压缩” (store / deflate packaging) button, and multi-select chat deletion are all new in `dev` and **not yet screenshotted**; the prose below describes them. When adding captures, keep using anonymized demo data: no real IP addresses, hostnames, Windows account paths, shared absolute paths, access passwords, or real file names.

### Desktop App: Configuration and Service Controls

| Configured, not running | Sharing service running |
| --- | --- |
| ![Stopped desktop app with folders, adapter, port, and access password](./docs/images/server-stopped.png) | ![Running desktop app with QR code, access URL, and Stop service button](./docs/images/server.png) |

![Desktop bandwidth settings: single-client and aggregate upload and download limits](./docs/images/bandwidth-settings.png)

### Desktop Browser: Files Alongside Chat

![Desktop workspace with files and the public chat room](./docs/images/chat-desktop.png)

### Mobile: Switch Between Files and Chat

| File browser | Public chat room |
| --- | --- |
| ![Mobile file list with metadata on a separate line](./docs/images/files-mobile.png) | ![Mobile chat with message bubbles and composer](./docs/images/chat-mobile.png) |

<details>
<summary>Access verification: first visit, incorrect password, and mobile entry</summary>

When an access password is configured, new devices verify it first. Previously authorized devices can pass automatically on later visits.

![Desktop password verification](./docs/images/gate.png)
![Incorrect-password feedback](./docs/images/gate-error.png)
![Mobile password verification](./docs/images/gate-mobile.png)

</details>

<details>
<summary>File operations: root folder, subfolders, batch downloads, and unread messages</summary>

Open folders and navigate with breadcrumbs or the back button. Select files / folders for a ZIP download. Messages keep arriving, with an unread count while browsing files.

![Desktop file browser](./docs/images/client.png)
![Subfolder and breadcrumb navigation](./docs/images/directory.png)
![Folders selected for a batch ZIP download](./docs/images/files-selection.png)
![Unread-message indicator in the file view](./docs/images/chat-unread.png)

</details>

<details>
<summary>Media previews: images, audio, and video</summary>

Click a media filename to open the preview dialog, switch between items, or close it. The download button at the end of each row still downloads directly. The image, WAV, and WebM below are working demo files.

![Image preview dialog](./docs/images/preview-image.png)
![Audio preview with playback controls](./docs/images/preview-audio.png)
![Video preview with playback controls](./docs/images/preview-video.png)

</details>

<details>
<summary>Uploads: selection, pagination, success feedback, and mobile layout</summary>

Select or drop multiple files and remove individual entries before uploading. Selections larger than five files are paginated. Results stay in the dialog, and files are saved to the configured upload directory.

![Desktop upload dialog with selected files and pagination](./docs/images/upload-desktop.png)
![Inline upload-success feedback](./docs/images/upload-result.png)
![Mobile upload dialog](./docs/images/upload-mobile.png)

</details>

<details>
<summary>Online devices: desktop and mobile</summary>

See connected devices, their numbers, names, and IP addresses. “我” marks the current device. This is a live online list, not an authorization-management page.

![Desktop online-device list](./docs/images/devices-desktop.png)
![Mobile online-device list](./docs/images/devices-mobile.png)

</details>

<details>
<summary>Settings and appearance: light/dark themes, device profile, and chat retention / visibility limits</summary>

Settings, chat, download history, and online devices are peer panels. Appearance offers dark, light, and system modes; names, avatar colors, the global chat retention limit, and the per-device visible limit each have separate save actions.

![Desktop settings in light mode](./docs/images/settings-desktop-light.png)
![Desktop settings in dark mode](./docs/images/settings-desktop-dark.png)
![Desktop file list in dark mode](./docs/images/files-desktop-dark.png)

| Mobile light settings | Mobile dark settings | Mobile dark file browser |
| --- | --- | --- |
| ![Mobile settings in light mode](./docs/images/settings-mobile-light.png) | ![Mobile settings in dark mode](./docs/images/settings-mobile-dark.png) | ![Mobile file list in dark mode](./docs/images/files-mobile-dark.png) |

</details>

## ✨ Features

- 📂 **Dual-directory setup**: configure a *view directory* (for browsing / downloading) and an *upload directory* (to receive web uploads) separately
- 🖼️ **Instant QR access**: pick a local IP and port, and an access QR code is generated automatically — just scan to open
- ⬇️ **Flexible downloads**: download any single file, or tick multiple files / folders for a batch download that is streamed as a live zip on the fly (no temporary file), with a choice of store or deflate packaging
- 🧾 **Download history**: open “下载记录” (Download history) from the top bar to filter records by file / zip / preview and inspect each entry's time, size, status, and file details, with multi-select deletion and clearing. Records are stored per device, and the retention limit ranges from 0 to 100000 (`0` by default, meaning nothing is pruned automatically)
- 📤 **Inline uploads**: open the dialog from the top bar; drag-and-drop / multi-select, remove individual files, and browse selections in pages of five; responsive on mobile with inline results
- 🖼️ **Type-aware previews**: images, audio, and video open in a dialog; PDF, HTML, text, and code files open in a new tab; other types download. Actual preview support depends on the browser and media encoding
- 🌐 **Responsive single-page workspace**: navigate folders without reloading; wide screens keep files beside a tool panel, while narrow screens switch views; files are sorted by "folders first, then modified time"
- 💬 **Public chat room**: connects automatically on page entry, with retained history, unread counts, automatic reconnect, and manual retry; file browsing and panel switching do not intentionally disconnect chat. Multi-select offers a “全选” (Select all) shortcut for your own messages, and deleting them removes the records from every device
- 👥 **Online devices and profiles**: a live device list, stable device numbers, custom names, and eight preset avatar colors
- 🎨 **Three appearance modes**: dark / light / system, with preferences saved per device
- 🔐 **Optional access gate**: with a password configured, new devices are registered after verification; without one, the page registers them automatically without a password prompt. Authorized devices can pass automatically later. Password changes take effect without restarting, but do not revoke existing authorizations
- 🔗 **One-click actions**: copy the access URL, open in default browser (only enabled while the service is running and the address is valid)
- ▶️ **Service and network controls**: one button switches between “启动服务” (Start service) and “停止服务” (Stop service); refreshing or selecting an IP only updates the URL and QR code, without restarting sharing
- 🔀 **Packaging-mode toggle**: the button label shows the active mode, switching between “打包直装” (Store — no compression, declared total size, browsers show percentage progress) and “打包压缩” (Deflate — smaller output but no progress). The choice persists, applies to the next packaging request without restarting the service, and leaves transfers in flight untouched
- **Bandwidth limits**: separate single-client and aggregate upload/download limits, all defaulting to 10 MB/s; single-client limits still group connections by IP, settings apply immediately, and 0 means unlimited
- 💾 **Local persistence**: folders, port, IP, access password, bandwidth settings, and packaging mode are saved; a single bbolt file stores chat history, per-device chat state, authorized devices with names, avatar colors and themes, and download records
- 🛡️ **Robust port handling**: the port field accepts digits only and is limited to 1–65535; clear messages when a port is in use or reserved by the system
- 🪟 **No console window**: built as a GUI-subsystem executable — launches cleanly with no command-line flash

## 🖥️ Requirements

- **OS**: desktop builds run on **Windows** only (relies on the Win32 GUI); the phone app runs on Android 10 (API 29) or newer
- **Android app**: Android 13+ recommended (since 13 the notification permission is a runtime prompt; if denied the persistent notification is hidden)
- **Network**: clients must be on the **same local network (LAN)**
- No runtime needed (pure Go, statically compiled, CGO disabled)

## 🚀 Usage

1. Download a build from [Releases](https://github.com/IsErWa/canyou/releases), or build it yourself. Run `Canyou-<version>.exe`; local build output is in `dist/bin/`.
2. Set “查看目录” (view directory) and optionally a separate “上传目录” (upload directory). Without an upload directory, the web upload entry is not shown.
3. Select a local IP reachable by your other devices and enter a port (default `8080`). Use “刷新” (Refresh) after network-adapter changes.
4. For access verification, enter “访问密码” (access password) and click “设置密码” (Set password). Clear the field and apply again to disable the gate. “复制” copies the field's current contents.
5. Click “启动服务” (Start service), then scan the QR code or open `http://<IP>:<port>` on a LAN device. If Windows Firewall prompts you, allow access only on trusted private networks as needed.
6. If an access password is configured, new devices enter it first; otherwise, the page registers the device automatically without a password prompt. Then browse files or open uploads, chat, download history, online devices, and settings from the top bar. Closing a tool panel returns to files.
7. Chat and download history share the same local database and follow the sharing service's lifecycle. When that database is unavailable, the top bar no longer offers the chat, download-history, online-device, and settings panels.

### Common Actions

| Scenario | Action |
| --- | --- |
| Browse and download | Open folders; click filenames to preview / open; use row-end buttons to download; select multiple items and use the toolbar download button for a ZIP |
| Upload files | Open “上传” (Upload), select or drop files, check the list, then click “上传文件”; the pending list clears after complete success |
| Send messages | On desktop, `Enter` sends and `Shift+Enter` inserts a newline; on mobile, Enter inserts a newline and the Send button submits |
| Delete chat messages | Click “选择” (Select) in the chat panel for multi-select, use “全选” (Select all) for your own messages, then “删除” (Delete) and confirm. Only messages you sent can be deleted, and every device drops them |
| View download history | Open “下载记录” (Download history) from the top bar and filter by “全部 / 文件 / 打包 / 预览” (All / File / Zip / Preview). Click a record for its file details; use “选择” to delete entries, or clear them under “保留设置” (Retention) |
| Download-record retention | `0` by default (no automatic deletion); range 0–100000, stored per device, with the oldest records pruned once exceeded |
| Update your profile | Edit the name in Settings and click “保存名称”; select an avatar swatch and click “保存颜色” |
| Change appearance | Choose dark, light, or system in Settings; the selection saves automatically |
| Global chat retention | Default: 1000 messages; range: 1–10000. This is global and editable by all connected devices; reducing it deletes the oldest messages |
| Per-device visible limit | Default: 200 messages; range: 1–10000. It only affects this device's history view and unread count, leaving the shared table and other devices untouched |
| Connection loss | The page retries automatically up to five times; use “重新连接” (Reconnect) if it is still disconnected |
| Bandwidth limits | Click “传输限速” in the desktop app, set single-client / aggregate upload and download limits, then “保存并应用” (Save and apply); also available while stopped |
| Switch packaging mode | Click “打包直装 / 打包压缩” in the desktop app; the label shows the current mode. It applies to the next packaging request, without restarting the service |

> Changing folders or a valid port while running restarts the service and briefly interrupts connections. An empty / invalid port stops it. Refreshing or selecting an IP, saving bandwidth limits, and switching packaging mode do not restart it. Reloading the page does not restore files that have not yet been uploaded.

### Upload and Download Limits

The desktop app provides four uniform limits through “传输限速” (Bandwidth limits). “单客户端” (Single client) still groups connections by source IP, not by individual connection or device. Web clients cannot modify these limits, and there are no individual-IP overrides. Upload means **client → this computer**; download means **this computer → client**.

| Setting | Scope | Field under `bandwidth` (bytes/second) |
| --- | --- | --- |
| Single client · Upload | Combined uploads from the same IP | `per_ip_upload_bytes_per_second` |
| Single client · Download | Combined files, ZIPs, and media previews from the same IP | `per_ip_download_bytes_per_second` |
| All clients · Upload | Combined uploads across all IPs | `total_upload_bytes_per_second` |
| All clients · Download | Combined downloads across all IPs | `total_download_bytes_per_second` |

- The UI uses **MB/s**, with `1 MB = 1,000,000 bytes`; range: 0–10000, up to six decimal places. All four values default to `10 MB/s` for new configurations and missing settings; existing saved values, including `0`, are preserved. Setting a value to `0` means unlimited for that layer and direction. Invalid bandwidth values or types reset all four limits to unlimited and produce a log message without affecting other settings.
- Single-client and aggregate limits both apply. By default, all clients share an aggregate upload limit of 10 MB/s and an independent aggregate download limit of 10 MB/s; each client cannot simultaneously claim a dedicated 10 MB/s. For example, single-client download 5 and aggregate download 20 give each IP's connections a shared 5 MB/s budget, subject to the overall limit. Setting one layer to 0 does not disable the other. Upload/download budgets are independent; equal bandwidth allocation between IPs is not guaranteed.
- “保存并应用” saves `%APPDATA%\Canyou\config.json` before updating existing transfers, without reconnecting or restarting the service. Save failures retain the active limits; cancelling or closing the dialog does not save.
- Uploads are throttled while reading the multipart request body, including form overhead. ZIPs are charged by the bytes actually sent (close to the raw size in Store mode, and the compressed output in Deflate mode). Files and media retain Range support, and the per-request upload size limit remains 2 GB.
- Chat, the access gate, directory pages, directory queries, and the download-history API do not wait for bandwidth tokens. Low download limits may cause video buffering. Exempting chat does not guarantee zero latency on a saturated physical network.
- Grouping uses the connection's actual source IP, not client-supplied IPs, `did`, or forwarding headers. Clients appearing behind the same NAT / reverse-proxy source IP share that IP's budget.
- This controls application-level average transfer rates, allowing small token-bucket and network-buffer bursts. It does not limit access to other websites and is not network-adapter or router QoS.

### Device Authorization Flow

The page first checks for an existing registration. If none exists and no password is required, it requests authorization automatically. When a password is configured, registration requires successful password verification. Both `check` and `unlock` use database records as the source of truth; a cached authorization never skips the database lookup.

| Endpoint (POST with a JSON body) | Responsibility |
| --- | --- |
| `/gate/check` | Looks up the device by `did`; if found, updates the authorization cache and returns device details. If absent, clears the stale cache entry and returns `ok:false`, `allowed:false`, and `requiresPassword`, without inserting a record |
| `/gate/unlock` | Accepts `did`, an optional device `name`, and the access `password`; the password can be omitted when none is configured. After verification, checks the database and inserts only if absent, then updates the cache and returns details only after confirming they can be read |
| `/gate/theme` | Saves the theme only for a registered device. If the device record is missing, returns an error requiring a page refresh and reauthorization; it does not recreate the record |

Successful `check` and `unlock` responses include `ok:true`, `allowed:true`, `id`, `did`, `name`, and `theme`. Repeated authorization preserves the existing device number, name, avatar color, theme, and authorization time. An incorrect password makes `unlock` return HTTP 403; database read/write failures return HTTP 500 rather than reporting successful authorization.

On first registration, the device name gets the last octet of its source IPv4 appended (for example `Demo-PC-76`) to tell similar devices apart on one subnet. That suffix is fixed when the record is written and is not updated when the device's IP changes later; it is only rewritten, without stacking like `-74-76`, if the record is deleted and the device registers again.

## 💾 Data and Backups

| Data | Default location |
| --- | --- |
| Desktop configuration (including bandwidth and packaging mode) | `%APPDATA%\Canyou\config.json` |
| Chat history, global retention, device authorizations and profiles, per-device chat state, download records | `%LOCALAPPDATA%\Programs\Canyou\chat.bbolt` |
| Shared and uploaded files | The view and upload directories selected in the desktop app |
| Locally built executable | `dist/bin/Canyou-<version>.exe` |
| Markdown-to-HTML script | `scripts/md2html.sh` (run `bash scripts/md2html.sh`; output: `dist/docs/`) |

Chat, the access gate, and download records share one bbolt database file, split into buckets by module: `meta` (schema version and global retention), `messages`, `devices` (authorizations and profiles), `downloads` (one sub-bucket per device), and `chatState` (each device's visible limit, read watermark, and hidden set). If `LOCALAPPDATA` is unset, the database falls back to `AppData\Local\Programs\Canyou\chat.bbolt` under the user's home directory. Exit the app before backing up the configuration, database, and any shared files. These runtime data are not included in the EXE.

Since the bbolt release, the older `chat.db` (SQLite) file is neither read nor written, and nothing is migrated automatically: chat history, the device list, and retention settings start from an empty database after upgrading. Delete the old file once you are sure it is no longer needed. If the database version is newer than the running build supports, the app refuses to open it and asks you to upgrade.

The browser uses site-local storage for its device identity and UI state. Changing browsers or clearing site data may require verification again.

If a device record is deleted directly from the `devices` bucket, the next `check` that finds it missing clears the device's authorization cache. On page refresh, a configured password must be verified again; without a password, the page automatically calls `unlock` to register again. This creates a new record; the device number and profile are not guaranteed to match those of the deleted record, and the per-device data keyed by device fingerprint in `chatState` and `downloads` is not removed along with it.

> Deleting a record does not immediately disconnect the device: the app does not watch database deletions or forcibly close existing WebSockets. Chat renaming and avatar-color changes can still recreate a device record, so direct deletion is not a reliable real-time revocation or forced-sign-out mechanism.

## 🔨 Building from source

Get the source:

```bash
git clone https://github.com/IsErWa/canyou.git
cd canyou
```

Prerequisites:

- [Go](https://go.dev/dl/) 1.22 or later
- `goversioninfo` (embeds the icon and version info); install once:

  ```bash
  go install github.com/josephspurrier/goversioninfo/cmd/goversioninfo@latest
  ```

Build in Windows CMD:

```bat
set "VER=v2.0.0"
build.bat
```

Windows PowerShell 5.1:

```powershell
$env:VER = "v2.0.0"
.\build.bat
```

The root entry delegates to `scripts/build.bat`; absolute-path invocation from another working directory is supported. If `VER` is unset, the latest Git tag is used, falling back to `dev`. Project-name-prefixed versions are not supported.

The script updates `build/windows/versioninfo.json`, generates `cmd/canyou/resource.syso`, and builds `dist/bin/Canyou-<version>.exe`. Web sources and the icon are embedded; no source directory is needed at runtime. Key flags (CMD):

```bat
go build -trimpath -ldflags "-s -w -H=windowsgui -X main.Version=%VER%" -o "dist/bin/Canyou-%VER%.exe" ./cmd/canyou
```

Run `go test ./...` and `go vet ./...` for tests and checks. Some frontend-script tests require Node.js and are skipped if it is not installed.

- `-s -w`: strip symbol table and debug info to reduce size
- `-H=windowsgui`: GUI subsystem — no console window at runtime
- `CGO_ENABLED=0`: pure Go static build

### Exporting Documentation to HTML

Documentation export requires [Node.js](https://nodejs.org/) (including npm), Bash (Git Bash works on Windows), and the `marked` command-line tool. These are not required to run the EXE.

```bash
npm install -g marked
bash scripts/md2html.sh
```

Ensure `node` and `marked` are available in Bash; add npm's global command directory to `PATH` if necessary. If `marked` is missing, the script prints the installation command and exits with status `1`.

By default, the script exports both READMEs, images, and the license file to `dist/docs/`. Open `dist/docs/README.html` or `dist/docs/README.en.html`. Explicit Markdown paths are also supported, for example `bash scripts/md2html.sh README.en.md`. Rerun the script after README changes to synchronize HTML; generated files under `dist/` are not committed.

## 📱 Android App

The same web front end also ships as an Android app: the phone itself is the server, and the control panel maps one-to-one onto the desktop version (share folder, upload folder, IP, port, access password, start/stop, copy address, open in browser, four bandwidth limits, zip mode, QR code). Gate, device authorization, chat and download history behave exactly like the desktop build.

- **One front end only**: `internal/webui` is copied into the APK's `assets/webui` at build time; the Android side keeps no second copy.
- **Independent server core**: rewritten in pure Kotlin (no embedded Go, no CGO/NDK). HTTP, WebSocket and ZIP are all hand-written; semantics are pinned by the Go fixtures in `contract/`, so any desktop behaviour change must re-record them in the same commit.
- **Foreground service**: a persistent notification shows the access address and in-flight transfers; reopening the app after the process is killed restores the service.
- **Permissions**: notifications (Android 13+) and “All files access” (Android 11+) must be granted as prompted, otherwise the server cannot read or write the shared folder directly.
- **Installation**: the APK is sideloaded (not published on Google Play). The first install requires allowing “install unknown apps” for the file manager or browser you use (Android 8+ grants this per app, and it can be turned off afterwards).
- **Differences from desktop**: see [`docs/android/DIFFERENCES.md`](docs/android/DIFFERENCES.md). The platform-specific ones: there is **no firewall prompt** on start (battery optimizations must be allowed manually instead), there is **no tray / minimize** concept, and folders are picked through the **SAF system directory picker** instead of a path field.

Build (JDK 17 + Android SDK, Gradle 8.7):

```bash
cd android
gradle :app:assembleDebug      # debug build
gradle :app:assembleRelease    # release build (signing vars below)
```

Release builds are triggered by a `v<version>-android` tag through `.github/workflows/android.yml`. The version follows the same normalization rule as the desktop build (`scripts/android_version.ps1`) and the artifact is `Canyou-android-v<version>.apk`. Signing reads only the environment variables `CANYOU_KEYSTORE` / `CANYOU_KEYSTORE_PASSWORD` / `CANYOU_KEY_ALIAS` / `CANYOU_KEY_PASSWORD`; the keystore is never committed.

## 🧱 Tech Stack

| Area | Choice |
| --- | --- |
| Language | Go 1.22+ |
| Desktop GUI | [tadvi/winc](https://github.com/tadvi/winc) (Win32 wrapper) |
| QR code | [skip2/go-qrcode](https://github.com/skip2/go-qrcode) |
| File server | standard library `net/http` |
| Real-time messaging | [gorilla/websocket](https://github.com/gorilla/websocket) |
| Persistence | [go.etcd.io/bbolt](https://go.etcd.io/bbolt) (key/value store, no CGO required) |
| Web UI | Native HTML / CSS / JavaScript embedded with `go:embed`; no frontend framework or CDN |
| Version info / icon | `goversioninfo` + `go:embed` |
| Android language / build | Kotlin 1.9 + AGP 8.5 / Gradle 8.7 (`android/` is a standalone project, independent of the Go build) |
| Android server | Hand-written HTTP / WebSocket / ZIP (no JVM framework); storage is Android SQLite |
| Android UI | `WebView` + Custom Tabs (PDF/HTML/text preview) with a native control panel; ZXing for QR codes |

## 📁 Project Layout

```
.
├── cmd/canyou/      # Thin entry, version variable and generated Windows resources
├── android/        # Android client: standalone Kotlin/Gradle project; assets synced from internal/webui
├── contract/       # Cross-language contract fixtures between desktop and Android (Go is authoritative)
├── tools/probe/    # Parity probes (Go replicas + Kotlin/Java sides + offline compile stubs)
├── internal/
│   ├── desktop/    # Native window, controls, clipboard and QR code
│   ├── server/     # HTTP lifecycle, routing and gate composition
│   ├── share/      # Listings, files, uploads, ZIP and download records
│   ├── bandwidth/  # Per-IP / aggregate limits, request and response stream wrappers
│   ├── chat/       # WebSocket, rooms and connection lifecycle
│   ├── gate/       # Password, device authorization and gate API
│   ├── device/     # Shared identity, name, avatar and theme rules
│   ├── storage/    # bbolt buckets: messages, devices, downloads, per-device state
│   ├── config/     # Config, password hashing and runtime data paths
│   ├── netinfo/    # Network adapter scanning and IP selection
│   ├── assets/     # Shared embedded icon
│   └── webui/      # Embedded rendering, templates/, styles/ and scripts/
├── scripts/        # Full build, version stamping and documentation conversion
├── build/windows/  # versioninfo.json
├── tests/          # integration/ cross-package acceptance and build/ tests
├── docs/images/    # README images
├── docs/android/   # Android plan, execution status and platform differences
├── dist/           # Build and acceptance artifacts (ignored)
│   ├── bin/        # Built EXEs
│   └── docs/       # Exported bilingual HTML and images/; other artifacts also live in dist/
├── build.bat       # Familiar root build entry
├── go.mod / go.sum
├── README.md / README.en.md
└── .github/workflows/release.yml   # desktop releases; Android uses android.yml
```

## ⚠️ Notes

- Intended for **trusted LANs**. The password and device allowlist provide only a lightweight gate, **not HTTPS transport encryption or strong authentication**. Device identities are browser-supplied and can be deliberately forged. Do not expose the app directly to the public Internet or use it on untrusted networks.
- For display and copying in the desktop app, the access password is stored in the configuration as **plaintext as well as its hash**. Protect your local account and configuration backups. Passwords are submitted over HTTP; passwords visible in screenshots are demo values only.
- Changing the password does not revoke previously authorized devices. The online-device page is not an authorization-revocation interface. Chat is public: all connected devices can read retained messages and change the global retention limit.
- Batch / folder downloads are packaged as a **live stream**, and neither mode uses temporary disk space. “打包直装” (Store, the default) copies files in as-is and computes the total size up front, so the response carries a real `Content-Length` and the browser shows percentage progress; a single file or total that crosses the 32-bit zip boundary, or too many entries, downgrades that order to compression. “打包压缩” (Deflate) compresses while sending for a smaller output, but the size cannot be predicted so the response is chunked and the browser shows no total-progress percentage. Both may lag slightly before the save prompt appears.
- Download records are partitioned by the browser-supplied device identity, which can also be forged: a forged identifier can read or clear that device's records. Other devices downloading or previewing shared files leave entries on this machine, so do not rely on the panel for privacy on untrusted networks.
- After the desktop app restarts, records left unfinished are marked as aborted; that alone does not mean a transfer actually failed.
- Files uploaded from the web page are saved to the separate *upload directory*, kept apart from the *view directory*.
- If a port cannot be bound, it may be in use by another program or fall within a **system-reserved port range** (Windows / Hyper-V); just pick a different port.
- The upload limit is 2 GB per request.

## 📄 License

This project is licensed under the [MIT License](./LICENSE). Please retain the copyright notice and license text when using, modifying, or distributing the software.

Copyright © 2026 ErWa.
