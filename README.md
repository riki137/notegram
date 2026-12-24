# <img src="assets/icon.svg" width="40" align="top" alt=""> Notegram

Telegram's Saved Messages, on your own server. Write something on the PC, read it on the phone a moment later.

Server: one Docker image, 3 MB, about 3.5 MB of RAM (password hashing briefly takes it to 10 MB), SQLite.
Apps: Windows, macOS, Linux, Android, browser, iPhone as a home screen app. All of them GPL-3.0.

<img src="assets/desktop.png" width="66%" alt="Notegram on a computer"> <img src="assets/phone.png" width="22.5%" alt="Notegram on a phone">

## Server

```sh
curl -O https://raw.githubusercontent.com/riki137/notegram/main/compose.yaml
docker compose up -d
```

Open `http://<your server>:8080` and choose a name and password. That's the whole setup. More people can be added later in Settings, each has their own private notes.

If the server is reachable from the internet, set `NOTEGRAM_USER` and `NOTEGRAM_PASSWORD` in `compose.yaml` before the first start, so nobody else gets to the setup screen first.

Everything is in the `/data` volume: `notegram.db` and the files. Back up the whole folder. If you mount a folder instead of the named volume, it has to be writable by user 1000: `chown 1000:1000 ./data`.

Forgotten password: `docker exec -it notegram /notegram passwd <name>`

## Apps

Download from [Releases](https://github.com/riki137/notegram/releases/latest). To sign in on a phone, open Settings on the computer, press "Show code" and scan it with the phone's camera.

| | File | Note |
|---|---|---|
| Windows | `.exe` | Not signed. SmartScreen: "More info", then "Run anyway" |
| macOS 13.3+ | `.dmg` | Not notarized. After the first attempt: System Settings, Privacy & Security, "Open Anyway" |
| Linux | `.deb`, `.rpm`, `.flatpak` | |
| Android 10+ | `.apk` | Native, no webview |
| iPhone | | Open your server in Safari, Share, Add to Home Screen. Needs HTTPS |

On Windows and macOS it starts hidden when you log in, so it opens instantly. To turn that off: Settings, Apps, Startup on Windows, or System Settings, General, Login Items on macOS.

There is no auto-update yet.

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

## What it does

- a checkmark means the server has the message, a clock means it's still waiting to be sent
- notes written offline are sent once the connection is back, a broken upload continues where it stopped
- images, GIFs, videos and animated WebP play in the chat; PDF, HTML, APK and anything else is a file you can open or save
- paste, drag and drop, emoji, albums, search, editing, selecting more messages at once
- `inline code` and code blocks

What differs between platforms:

| | Browser | Windows, macOS, Linux | Android | iPhone |
|---|---|---|---|---|
| Sharing from other apps | installed in Chrome | drag and drop | yes | no, Apple doesn't allow it |
| Opens without a connection | with HTTPS | yes | yes | yes |
| Search without a connection | no | no | no | no |

Devices sync while the app is open. There are no push notifications, and nothing runs in the background except finishing what you just sent. Notes are not end-to-end encrypted, whoever runs the server can read them.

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
