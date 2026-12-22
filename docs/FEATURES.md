# Compared with PiKVM's web interface

Checked control by control against the web interface of kvmd 4.246.

| Web interface | In the app |
|---|---|
| WebRTC, direct H.264, MJPEG | Yes, under Video |
| Resolution, frame rate, bitrate, GOP, JPEG quality | Yes |
| Rotate the picture | Yes, except in MJPEG, like the web interface |
| Screenshot, restart video | Yes. Screenshots go to your gallery |
| Sound and volume, microphone, unprocessed microphone, camera | Yes, plus choosing the speaker and front or back camera |
| Suspend the stream when the tab is hidden | The app does this always, except while the microphone or camera is on, during a transfer, in the floating window, or with "Stay connected in the background" |
| Keyboard, on-screen PC keyboard | Yes, plus the phone's keyboard, and see-through or floating in landscape |
| Mouse: absolute, relative | Yes, plus touchpad and tap-to-click |
| Keyboard and mouse type, connect and disconnect | Yes |
| Mouse polling, sensitivity, combining moves, scroll rate, reversed scrolling | Yes |
| Shortcut key, swap Ctrl and Caps Lock, sync Caps Lock | Yes |
| Bad link mode, mute input, jiggler, reset HID | Yes |
| Shortcuts, SysRq with confirmation | Yes |
| Paste text, layout, delay, hidden input | Yes |
| OCR | Yes |
| Power: ATX lights and buttons, confirmation | Yes |
| Wake-on-LAN, GPIO | Yes, laid out as on the server |
| Drive: upload, by URL, remote images, download, remove, CD/flash, read-write, reset, partitions | Yes |
| Macros: record, play, loop, upload, download | Yes, same file format, plus a library on the device |
| Switch: ports, power, lights, port settings, EDIDs, colours, confirmations | Yes |
| Terminal, log, about, health warnings | Yes, native |
| Locator LED, USB breaker | Yes |
| Two-factor login | Yes |

**Left out on purpose:** interface style, full-tab mode and the question before closing the page (browser matters), the
relative boost factor (a workaround for Firefox on Wayland), and cumulative scrolling (for browsers that report tiny scroll steps).

