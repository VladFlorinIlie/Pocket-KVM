# Guide for Windows and Linux

## Connecting

Click **Add your PiKVM** and enter the address you use in the browser: `pikvm.local`, `192.168.1.50`,
`https://kvm.example.com:8443` or a path like `https://example.com/kvm`. Without `http://` in front, the app always uses HTTPS.

- With two-factor login on, the app asks for the code.
- PiKVM's certificate is normally self-made, so the app shows its fingerprint once and remembers it. If it ever changes, the app stops and tells you. Accept only if you know why.
- To connect as soon as the app starts, choose the PiKVM under **App settings › Connect at start to**.

## The window

The bar at the right has what you need most; **Menu** has everything. The line at the top shows the picture's size, speed and
the delay to PiKVM.

**Full screen** hides all of it. Move the pointer to the top edge to get the controls back. Going to the small window or the tray ends it, so you come back to an ordinary window. **Small** shrinks the picture to
a window that stays on top of others. Drag it anywhere, and resize it at its edges.

Under **Video › Size** you can zoom in, show the picture at its actual size, or fit the window to the picture. When zoomed in,
move the pointer to an edge to see more.

If buttons and text are too small or too big, change **App settings › Size of buttons and text**, from 80% to 200%. It changes
only Pocket KVM, on top of the scaling your system already uses, and the terminal's text too. The picture gets what room is left.

## Keyboard

What you type goes to the other computer as long as the app's window is in front and you aren't typing into one of its own fields.

- **Letters come out as on a keyboard plugged into that computer.** Keys go by their position, so what counts is the layout set over there.
- **Windows key, Alt Tab, Ctrl Esc** work on your own computer while the app is in a window, and on the other one in full screen. Change it under **Keyboard and mouse › Keyboard**.
- **Ctrl Alt Del and Win L** always belong to your Windows. Send them from **Shortcuts**.
- **On Linux** your desktop keeps the Windows key, Alt Tab and its other combinations. Send those from **Shortcuts** too.

| Press | To |
|---|---|
| Ctrl Alt Shift F | Enter or leave full screen |
| Ctrl Alt Shift W | Switch to the small window |
| Ctrl Alt Shift V | Type the text on your clipboard |
| Ctrl Alt Shift C | Select a part of the picture, to copy its text or the picture itself |
| Ctrl Alt Shift Z | Get the mouse back, in relative mode |
| Ctrl Alt Shift M | Mute or unmute the microphone. On Windows from any program, on Linux while the app is in front |

If a program needs one of the first five itself, turn off **Shortcuts for this app** under **Keyboard and mouse**. The last one is
changed under **App settings**.

**Keyboard** in the bar opens a PC keyboard on the screen, below the picture, over it, or floating. Click Ctrl, Alt or Win for
the next key only, hold to lock it.

## Mouse

Usually the pointer over there follows yours exactly. Yours moves at once, the other arrives with the video; if two pointers
bother you, choose a dot or none under **Keyboard and mouse › Pointer over the picture**.

BIOS screens and some games need PiKVM's mouse set to **Relative**. Then click the picture to hand over the mouse, and press
Ctrl Alt Shift Z to get it back. Windows' own pointer speed and acceleration don't count there: the other computer gets what the
mouse itself reports. If that is too fast or slow, change **Pointer speed** under **Keyboard and mouse**. On Linux, relative mode
needs an X11 session; under Wayland the pointer can't be held.

## Sound, microphone, camera

Click them in the bar at the right. A green dot means it is really running.

- They need the **WebRTC** video mode and a PiKVM set up for [audio](https://docs.pikvm.org/audio/) and [camera](https://docs.pikvm.org/camera/).
- Choose the devices under **Menu › Sound, microphone, camera**. "As in Windows" follows the device your system uses, also when you plug in a headset. A device you chose and unplugged is used again when it returns.
- **Mute** keeps the microphone connected and sends silence, so it is back at once.
- The camera starts when a program on the other computer opens the webcam. Until then the button is lit without a dot.
- The microphone and camera never start by themselves. After connecting, the app asks if you want them back.
- **Unprocessed microphone** turns off noise reduction and echo cancelling. Use headphones with it.

## The tray

Closing the window while connected leaves the app next to the clock. Sound, microphone and camera go on; without any of them the
video pauses to save traffic, and the connection stays.

| The dot on the icon | Means |
|---|---|
| Green | Connected |
| Red | Your microphone or camera is live |
| Amber | Trying to connect, or needs you |

Right-click it to mute, turn things on and off, show the window, disconnect or quit. Starting the app again also brings the window
back. If you'd rather have the window's X quit, change it under **App settings**.

## Text

**Text** types a whole text on the computer, from the clipboard if you like. It goes through PiKVM's keyboard layouts, so choose
the one set on that computer. It also copies text off the picture: click **Select an area**, drag a box, and choose **Copy text**, or **Copy picture** for
the box as it looks. PiKVM does the reading, so [OCR](https://docs.pikvm.org/ocr/) has to be set up there with your language.

## Virtual drive

Drop an image on the window, or upload it under **Virtual drive**, pick it, and click **Plug into the remote computer**.
**Network image** uses a file on another server without copying it. While **Let the remote computer write to it** is on, don't cut
PiKVM's power.

### Ordinary files

The other computer can only be given a drive, not single files. Turn on **App settings › Files as a USB stick**, and then drop any
files or folders on the window. Copies of them go to PiKVM as the image of a USB stick, which every system can read. When it is
there, click **Plug into the remote computer**.

- Changes over there don't come back to your files. To get something back, let the computer write to the stick, unplug it, and download the image.
- A single file can have up to 4 GB. The stick has at least 34 MB, even for a small file, and has to fit into PiKVM's storage.
- Every drop makes a new stick. If one is already there, choose **Replace** or **Keep both**. Replacing deletes the old one, so drop everything
  you want on the new one. If the old one is plugged in, eject it on the other computer first; it then gets the new one by itself. If the upload
  fails, the old one is plugged in again.
- Anything else has to be unplugged before you upload. PiKVM can't change its storage while the other computer uses it.
- Delete the image under **Virtual drive** when you no longer need it.

## Macros

**Record**, do something, **Stop**, **Play**. Exported files work in PiKVM's web interface and the other way round.

## Screenshots

**Video › Screenshot** copies the picture and saves it in your Pictures folder, under Pocket KVM.

## When something doesn't work

| Problem | Try |
|---|---|
| "No direct route to PiKVM for WebRTC" | Video mode **Direct H.264**. Something between you and PiKVM blocks UDP |
| Black picture, the computer is on | **Video › Restart video**, or wake the computer with a key |
| Picture lags | Lower the bitrate or resolution under **Video** |
| 30 fps at 1080p, whatever the limit says | PiKVM's encoder stops there. A V4 can do 60 after a change on PiKVM itself: [docs.pikvm.org/video](https://docs.pikvm.org/video/). A V3 can't |
| Pointer doesn't move in BIOS or a game | Mouse **Relative** under **Keyboard and mouse** |
| The other computer hears nothing | Is it muted? Then check Windows' microphone privacy setting; the app has a button for it when Windows is in the way |
| "Can't be used. Another program may have it open" | Close the program that uses the camera |
| The mute shortcut does nothing | Another program has it. **App settings** says so; choose a different one |
| Keys repeat or stick on a bad network | **Bad connection mode** under **Keyboard and mouse** |
| Keyboard and mouse do nothing | **Reset keyboard and mouse**, then check the USB cable |

Settings are in `%APPDATA%\Pocket KVM`, on Linux in `~/.config/pocket-kvm`. Delete that folder to start from scratch.
