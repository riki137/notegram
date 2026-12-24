<p align="center"><img src="assets/hero.webp" width="100%" alt="Notegram, a self-hosted notes app. The same chat with notes, photos and files is open on a laptop and on an Android phone"></p>

<h1 align="center">A self-hosted notes app that works like a chat with yourself</h1>

<p align="center">
  <a href="https://github.com/riki137/notegram/releases/latest"><img src="https://img.shields.io/github/v/release/riki137/notegram?label=release&color=F6B21B&labelColor=1C2326" alt="Latest release"></a>&nbsp;
  <a href="https://github.com/riki137/notegram/pkgs/container/notegram"><img src="https://img.shields.io/badge/docker_image-4_MB-F6B21B?labelColor=1C2326" alt="Docker image: 4 MB"></a>&nbsp;
  <a href="#how-small-and-fast-is-it"><img src="https://img.shields.io/badge/server_RAM-~3_MB-F6B21B?labelColor=1C2326" alt="Server RAM: about 3 MB"></a>&nbsp;
  <a href="LICENSE"><img src="https://img.shields.io/badge/license-GPL--3.0-F6B21B?labelColor=1C2326" alt="License: GPL-3.0"></a>
</p>

<p align="center">
  <a href="#install-the-server-with-docker">Install</a> ·
  <a href="#download-the-apps">Download the apps</a> ·
  <a href="#questions">Questions</a>
</p>

Notegram is for the things you'd otherwise send to yourself: a link, a photo, a shopping list, a PDF you need on the other computer. Write a note on one device and it shows up on the others.

- **Uses about 3 MB of RAM on your server.** It's a single Rust binary with SQLite.
- **Native Android app, no HTML inside.** Written in Kotlin, with your notes on screen in 0.3 s.
- **Extremely fast desktop apps, open in under 0.5 s.** For Windows, macOS and Linux, up to 5 MB each and no Electron.

If you use Saved Messages in Telegram as a notebook, this is the same idea on your own server. It's a separate app, it doesn't connect to Telegram and you don't need an account there.

The server runs in Docker, a Raspberry Pi is more than enough. On an iPhone it runs in the browser. All of it is free and open source, with no telemetry.

## Features

- Send text, photos, videos, GIFs and any other file. Paste a screenshot or drop in a whole pile.
- Write without a connection. Notes are sent once you're back online, and an interrupted upload continues where it stopped.
- Search, edit and delete notes. `Inline code` and code blocks work too.
- A note with nothing but a link shows the page's title and description.
- Share to Notegram from any Android app.
- Sign in on your phone by scanning a QR code.
- Add more people to the same server, each has their own private notes.

## Install the server with Docker

You need a computer that stays on and has Docker, amd64 or arm64.

```sh
curl -O https://raw.githubusercontent.com/riki137/notegram/main/compose.yaml
docker compose up -d
```

Then open `http://<your server>:8080` and choose a name and password. That's the whole setup.

> [!IMPORTANT]
> If the server is reachable from the internet, set `NOTEGRAM_USER` and `NOTEGRAM_PASSWORD` in `compose.yaml` before the first start. Otherwise whoever opens it first can create the account.

## Download the apps

Get the file for your system from the [latest release](https://github.com/riki137/notegram/releases/latest).

| Device | What to do |
|---|---|
| Android 10+ | Install the `.apk` |
| iPhone | Open your server in Safari, then Share, Add to Home Screen. Needs [HTTPS](#set-up-https) |
| Windows | Run the `.exe`. It isn't signed, so SmartScreen asks: "More info", then "Run anyway" |
| macOS 13.3+ | Open the `.dmg`. It isn't notarized, so the first start is blocked: System Settings, Privacy & Security, "Open Anyway" |
| Linux | Install the `.deb`, `.rpm` or `.flatpak` |
| Anything else | Open your server in a browser |

To sign in on a phone, open Settings, Devices on the computer, press "Show code" and scan it with the phone's camera.

The apps don't update themselves yet, new versions are in [Releases](https://github.com/riki137/notegram/releases).

## Set up HTTPS

Plain HTTP is fine for trying it on your home network. You need HTTPS to install the web app, open it offline or copy images in the browser, and you should have it on anything reachable from the internet.

With [Caddy](https://caddyserver.com):

```
notes.example.com {
    reverse_proxy localhost:8080
}
```

With Tailscale: `tailscale serve --bg 8080`

With Cloudflare Tunnel, point the hostname to `http://localhost:8080`. Files over 100 MB work too, they are uploaded in smaller pieces.

## Update and back up the server

To update it:

```sh
docker compose pull && docker compose up -d
```

To back it up, stop it and copy the whole `/data` volume. It has the database (`notegram.db`) and all the files.

To reset a forgotten password:

```sh
docker exec -it notegram /notegram passwd <name>
```

If you mount your own folder instead of the named volume, user 1000 has to be able to write to it: `chown 1000:1000 ./data`

## Questions

### Are my notes end-to-end encrypted?

No. Whoever runs the server can read them, so run it yourself or use the server of someone you trust.

### Does it open the links I save?

Only when a note is a single link. Your server opens the page once, to read its title and description. It never connects to addresses in your home network, so those links stay as they are.

### Does it work offline?

Yes, you can read the notes saved on the device and write new ones. In a browser or on an iPhone this needs HTTPS. Search always needs a connection.

### Does it sync in the background?

Only to finish what you just sent. Other notes sync while the app is open, and there are no push notifications.

### Can I share to it from other apps on an iPhone?

No, Apple doesn't allow that for web apps. On Android it works from the share menu, on a computer you can drag and drop.

### Why does it start with my computer?

On Windows and macOS it starts hidden when you log in, so it opens instantly. You can turn it off in Settings, Apps, Startup on Windows, or System Settings, General, Login Items on macOS.

### How small and fast is it?

| What | Measured |
|---|---|
| Server RAM with nobody connected | 3.2 MB |
| Server RAM with 10 devices connected | under 5 MB |
| From sending a note to another device having it | 10 ms, plus your network |
| Opening the Android app with 1000 notes | 0.3 s |
| Opening the desktop apps | 0.2 to 0.45 s |
| Size of the apps | 2 to 5 MB, no Electron |

RAM with 10 devices is [measured in CI](scripts/memory.sh) on amd64 and arm64, and the build fails if it goes over 10 MB. The Android time is a cold start on an emulator with Android 15 or newer, 250 of the 1000 notes were photos. The very first start of a desktop app after installing can take longer.

## Development

The server is in Rust, the web app in Svelte, the desktop apps use Tauri and the Android app is Kotlin with Jetpack Compose.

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

[GPL-3.0](LICENSE). The photos in the picture at the top are by Linh Nguyen and Matthew Skinner, from Unsplash.
