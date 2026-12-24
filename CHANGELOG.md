# Changelog

## [Unreleased]

### Added
- a note with nothing but a link shows the title and description of the page, search finds them too
- search keeps the notes on the screen: it jumps to the newest match, highlights it, and steps to older and newer ones
- jump to a date from the search

### Changed
- found notes are in a short list over the chat, one line each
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
