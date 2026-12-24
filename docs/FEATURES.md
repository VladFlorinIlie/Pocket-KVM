# Compared with PiKVM's web interface

Checked control by control against the web interface of kvmd 4.246.

| Web interface | Android | Windows and Linux |
|---|---|---|
| WebRTC, direct H.264, MJPEG | Yes | Yes |
| Resolution, frame rate, bitrate, GOP, JPEG quality | Yes | Yes |
| Rotate the picture (not in MJPEG, like the web interface) | Yes | Yes |
| Screenshot, restart video | Yes, into your gallery | Yes, into the clipboard and your Pictures folder |
| Sound and volume, microphone, unprocessed microphone, camera | Yes, plus choosing the speaker and front or back camera | Yes, plus choosing speaker, microphone and camera, and mute |
| Suspend the stream when the tab is hidden | Always, except while the microphone or camera is on, during a transfer, in the floating window, or with "Stay connected in the background" | With the window closed, unless sound, microphone or camera are on |
| Keyboard, on-screen PC keyboard | Yes, plus the phone's keyboard, and see-through or floating in landscape | Yes, see-through or floating too, and on Windows the keys a browser doesn't get |
| Mouse: absolute, relative | Yes, plus touchpad and tap-to-click | Yes |
| Keyboard and mouse type, connect and disconnect | Yes | Yes |
| Mouse polling, sensitivity, combining moves, scroll rate, reversed scrolling | Yes | Yes |
| Shortcut key, swap Ctrl and Caps Lock, sync Caps Lock | Yes | Yes |
| Bad link mode, mute input, jiggler, reset HID | Yes | Yes |
| Shortcuts, SysRq with confirmation | Yes | Yes |
| Paste text, layout, delay, hidden input | Yes | Yes, also with a shortcut |
| OCR | Yes | Yes, also with a shortcut, and a part of the picture can be copied |
| Power: ATX lights and buttons, confirmation | Yes | Yes |
| Wake-on-LAN, GPIO, laid out as on the server | Yes | Yes |
| Drive: upload, by URL, remote images, download, remove, CD/flash, read-write, reset, partitions | Yes | Yes, plus dropping a file on the window, ordinary files as a USB stick, or a folder both computers use in turns |
| Images in PiKVM's memory, if it is [set up for that](GUIDE-DESKTOP.md#keeping-the-exchange-in-pikvms-memory), by hand or with the add-on | Yes | Yes, also the file exchange |
| A folder that both computers see at once, with [an add-on for PiKVM](GUIDE-DESKTOP.md#shared-folder) (experimental) | Download only, in the browser | Yes |
| What is on PiKVM's USB port and the room for it, if PiKVM has the [add-on](../pikvm/kvmd-mtp/README.md) (beta) | Yes | Yes, plus a folder that both computers use at the same time |
| Hiding the drive from the computer, if PiKVM is [set up for it](GUIDE-DESKTOP.md#hiding-the-drive) | Yes | Yes |
| Macros: record, play, loop, upload, download | Yes, same file format, plus a library | Yes, same file format, plus a library |
| Switch: ports, power, lights, port settings, EDIDs, colours, confirmations | Yes | Yes |
| Terminal, log, about, health warnings | Yes, native | Yes, native |
| Locator LED, USB breaker | Yes | Yes |
| Two-factor login | Yes | Yes |

**Only on Android:** fingerprint lock, floating window over other apps.

**Only on a PC:** the tray, the small window on top, and notifications when the connection breaks while the window is closed.
On Windows also a mute shortcut that works in every program, and start with Windows.

**Left out on purpose:** interface style, full-tab mode and the question before closing the page (browser matters), the
relative boost factor (a workaround for Firefox on Wayland), and cumulative scrolling (for browsers that report tiny scroll steps).
