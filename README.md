<p align="center"><img src="assets/icon.svg" width="112" alt=""></p>
<h1 align="center">Notegram</h1>
<p align="center">Telegram's Saved Messages, on your own server.<br>Notes, photos, videos and files, on every device you have.</p>

<p align="center">
  <a href="https://github.com/riki137/notegram/releases/latest"><img src="https://img.shields.io/github/v/release/riki137/notegram?label=release&color=F6B21B&labelColor=1C2326" alt="Latest release"></a>
  <a href="https://github.com/riki137/notegram/actions/workflows/ci.yml"><img src="https://img.shields.io/github/actions/workflow/status/riki137/notegram/ci.yml?branch=main&label=tests&labelColor=1C2326" alt="Tests"></a>
  <a href="https://github.com/riki137/notegram/pkgs/container/notegram"><img src="https://img.shields.io/badge/docker_image-3_MB-F6B21B?labelColor=1C2326&logo=docker&logoColor=white" alt="Docker image: 3 MB"></a>
  <a href="scripts/memory.sh"><img src="https://img.shields.io/badge/server_RAM-under_4_MB-F6B21B?labelColor=1C2326" alt="Server RAM: under 4 MB"></a>
  <a href="#native-on-android"><img src="https://img.shields.io/badge/Android-native_Kotlin-F6B21B?labelColor=1C2326&logo=android&logoColor=white" alt="Android: native Kotlin"></a>
  <a href="LICENSE"><img src="https://img.shields.io/badge/license-GPL--3.0-F6B21B?labelColor=1C2326" alt="License: GPL-3.0"></a>
</p>

<p align="center"><img src="assets/hero.webp" width="100%" alt="The same notes in Notegram on a laptop and on a phone: photos from a trip, a boarding pass, a docker command and a shopping list"></p>

## Small and fast

<table align="center">
  <tr>
    <td align="center" width="25%"><h3>under 4 MB</h3>server RAM with 10 devices connected</td>
    <td align="center" width="25%"><h3>10 ms</h3>from sending a note to another device having it</td>
    <td align="center" width="25%"><h3>0.3 s</h3>to open the Android app with 1000 notes in it</td>
    <td align="center" width="25%"><h3>2 to 5 MB</h3>for any of the apps, no Electron</td>
  </tr>
</table>

The server is one Rust binary with SQLite, and a 512 MB upload doesn't make it any bigger. CI fails if it ever goes over 10 MB. Probably the smallest thing on your Raspberry Pi.

<sub>RAM is measured in CI, on amd64 and arm64. The delay is on one machine, so add your network. The Android start is a cold one on an Android 15+ emulator, 250 of the 1000 notes were photos.</sub>

## What you get

### Your notes are there when it opens
No loading screen. The latest notes are drawn from the device before the network is even asked. A checkmark means the server has the note, a clock means it's still waiting to be sent.

### Nothing gets lost
Write on a plane, it's sent when you land. An upload that breaks at 80% continues from 80%.

### Throw anything at it
Paste a screenshot, drop a pile of files, pick from the emoji panel. Photos make albums, videos, GIFs and animated WebP play in the chat. PDF, HTML, APK or anything else is a file you can open or save. There's search, editing, `inline code` and code blocks too.

### Native on Android
Kotlin and Jetpack Compose, not a website in a box. It's in the system share menu, and an APK you sent to yourself opens straight in the installer. The whole app is 5 MB.

### Ready before you click
On Windows and macOS it starts hidden when you log in, so it opens instantly. To turn that off: Settings, Apps, Startup on Windows, or System Settings, General, Login Items on macOS.

### Yours, and free
GPL-3.0, all of it: the server and every app. No paid version, no telemetry, no account anywhere but on your own server. You can read it, change it and share it, and whoever distributes a changed version has to share their source as well.

## Run the server

```sh
curl -O https://raw.githubusercontent.com/riki137/notegram/main/compose.yaml
docker compose up -d
```

Open `http://<your server>:8080` and choose a name and password. That's the whole setup. More people can be added later in Settings, each has their own private notes.

If the server is reachable from the internet, set `NOTEGRAM_USER` and `NOTEGRAM_PASSWORD` in `compose.yaml` before the first start, so nobody else gets to the setup screen first.

Everything is in the `/data` volume: `notegram.db` and the files. Back up the whole folder. If you mount a folder instead of the named volume, it has to be writable by user 1000: `chown 1000:1000 ./data`.

Forgotten password: `docker exec -it notegram /notegram passwd <name>`

## Get the apps

Download from [Releases](https://github.com/riki137/notegram/releases/latest). To sign in on a phone, open Settings on the computer, press "Show code" and scan it with the phone's camera.

| | File | Note |
|---|---|---|
| Windows | `.exe` | Not signed. SmartScreen: "More info", then "Run anyway" |
| macOS 13.3+ | `.dmg` | Not notarized. After the first attempt: System Settings, Privacy & Security, "Open Anyway" |
| Linux | `.deb`, `.rpm`, `.flatpak` | |
| Android 10+ | `.apk` | |
| iPhone | | Open your server in Safari, Share, Add to Home Screen. Needs HTTPS |
| Browser | | Open your server |

There is no auto-update yet.

What differs between them:

| | Browser | Windows, macOS, Linux | Android | iPhone |
|---|---|---|---|---|
| Sharing from other apps | installed in Chrome | drag and drop | yes | no, Apple doesn't allow it |
| Opens without a connection | with HTTPS | yes | yes | yes |
| Search without a connection | no | no | no | no |

Devices sync while the app is open. There are no push notifications, and nothing syncs in the background except finishing what you just sent. Notes are not end-to-end encrypted, whoever runs the server can read them.

## HTTPS

Plain HTTP works on a local network, but browsers only allow the installed web app, offline mode and copying images over HTTPS.

Caddy:
```
notes.example.com {
    reverse_proxy localhost:8080
}
```

Tailscale: `tailscale serve --bg 8080`

Cloudflare Tunnel: point the hostname to `http://localhost:8080`. Files over 100 MB work, they are uploaded in smaller pieces.

## Development

```sh
(cd web && npm ci && npm run build)          # the server embeds web/dist
(cd server && NOTEGRAM_DATA=../data cargo run)   # http://localhost:8080
(cd server && cargo test)
(cd web && npm test)                         # needs a debug build of the server
(cd desktop && npm ci && npx tauri dev)
(cd android && ./gradlew :app:assembleRelease)
scripts/memory.sh notegram                  # fails over 10 MB
```

## License

[GPL-3.0](LICENSE). The photos in the picture above are by Linh Nguyen and Matthew Skinner, from Unsplash.
