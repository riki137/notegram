# Changelog

## [Unreleased]

### Added
- end-to-end encryption of notes, file names and files in all apps, only with algorithms that are safe against quantum computers
- notes from 0.1 are encrypted after the first sign-in, every device asks for the password once after this update
- a note with nothing but a link shows the title and description of the page, search finds them too. The desktop or Android app opens the page, not the server
- search keeps the notes on the screen: it jumps to the newest match, highlights it, and steps to older and newer ones
- jump to a date from the search
- `notegram erase <name>` - deletes an account's notes, so it can start again when the password is lost
- Flatpak for ARM computers

### Changed
- names of the downloaded files don't contain the version, so a link to the latest one always works
- update the server before the apps, 0.1 apps don't work with the new server and the other way around
- after `notegram passwd`, the first sign-in has to be on a device that already has the notes
- search works offline, goes through all your notes, and shows all matches instead of the newest 100
- search finds words without accents
- found notes are in a short list over the chat, one line each
- Android: files are saved to Downloads by the app itself, without the system's progress notification
- Settings have separate pages for devices, people and the password
- the code for signing in another device disappears once it's used, and says which device signed in
- signing out another device asks first
- new passwords can be shown while typing

### Fixed
- macOS app: deleting messages and removing people did nothing
- right click on the text of a note opens its menu on a Mac too
- messages in Settings were hidden behind it, and errors could be out of view
- dragging the scrollbar could close Settings
- the arrow in the send button was off center
- Android: the menu for adding files was too high above its button, and closed the keyboard
- Android: the text field changed its height with the first letter when the system font is larger

## [0.1.0] - 2026-12-24

### Added
- server as a Docker image for amd64 and arm64, with SQLite and more accounts
- web app, also installable on iPhone and Android
- desktop apps for Windows, macOS and Linux
- Windows and macOS apps start hidden at login, can be turned off in the system settings
- native Android app
- live sync between devices, offline writing, uploads that continue after an interruption
- signing in on another device with a QR code
