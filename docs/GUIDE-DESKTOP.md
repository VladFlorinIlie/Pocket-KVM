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

Pick **CD/DVD** or **USB stick** before plugging it in. Systems look at that only when USB is connected, so after a change the app
reconnects PiKVM's USB cable. Keyboard and mouse are away for two seconds.

### Ordinary files

The other computer can only be given a drive, not single files. Turn on **App settings › Files as a USB stick**, and then drop any
files or folders on the window. Copies of them go to PiKVM as the image of a USB stick, which every system can read. When it is
there, click **Plug into the remote computer**.

- Changes over there don't come back to your files. To get something back, let the computer write to the stick, unplug it, and download the image.
- A single file can have up to 4 GB. The stick has at least 34 MB, even for a small file, and has to fit into PiKVM's storage.
- There is one stick, `Pocket KVM files.img`. The next drop replaces it after asking you, so drop everything you want on it together. If it is
  plugged in, eject it on the other computer first; it then gets the new one by itself.
- Anything else has to be unplugged before you upload. PiKVM can't change its storage while the other computer uses it.
- Delete the image under **Virtual drive** when you no longer need it.

### File exchange

**App settings › File exchange** adds a menu for a folder that both computers use in turns.

1. Put files into the folder, or drop them on the window while the menu is open, and click **Give to the remote computer**. It gets a USB stick
   with them and may change everything on it.
2. When it is done, eject the stick there and click **Take back**. Your folder then holds what was on the stick.

Changed a file here while the other computer has the stick? Eject it there and click **Send my files again**. Whatever was changed there is lost then.

- The folder is `Pocket KVM exchange` in your user folder, with one folder inside for each PiKVM. What was in it before is kept next to it, in
  `(before)`, until you take files back again.
- The stick has 128 MB. App settings can make it bigger. The whole stick goes to PiKVM whenever you changed something, so small is faster, and
  wears PiKVM's SD card less.
- It uses PiKVM's only virtual drive. While an image is plugged in there, the exchange waits. If the stick gets unplugged under
  **Virtual drive**, its files wait on PiKVM until you take them back.
- Don't format the stick on the other computer. The app reads FAT32 only, the format it comes with.
- Don't cut PiKVM's power while the other computer has the stick.

### Keeping the exchange in PiKVM's memory

This is optional. PiKVM can keep images in its memory instead of on the SD card. That doesn't wear the card, and the card stays read-only, so a power cut
can't damage it. The [add-on](../pikvm/kvmd-mtp/README.md) sets this up, so with that there is nothing to do. Without it, in PiKVM's terminal, as root:

```
rw
kvmd-helper-otgmsd-remount rw
mkdir -p /var/lib/kvmd/msd/memory
kvmd-helper-otgmsd-remount ro
grep -q msd/memory /etc/fstab || echo 'tmpfs /var/lib/kvmd/msd/memory tmpfs size=150M,mode=1777,nofail,x-systemd.before=kvmd.service,nodev,nosuid,noexec 0 0' >> /etc/fstab
mountpoint -q /var/lib/kvmd/msd/memory || mount /var/lib/kvmd/msd/memory
systemctl restart kvmd
ro
```

The name has to be `memory`. 150 MB are enough for the exchange's usual stick of 128 MB; only what is in there takes up memory. For more, change `size`
in `/etc/fstab` and restart PiKVM, but look at `free -m` first. **Everything in there is gone when PiKVM restarts.** To undo it, remove the line from
`/etc/fstab` and restart PiKVM.

**File exchange** then has a choice, **Keep the stick in: Memory / SD card**, and starts with **Memory**. It can be changed while the files are here, not while
the other computer has them. After **Take back**, the stick is deleted and the memory is free again. If PiKVM restarts while the other computer has the
stick, what was changed there is lost. Your folder isn't, and the menu tells you.

Your own images can go there as well, with **Virtual drive › Store on**.

### Shared folder

**Optional, and in beta.** This needs a small add-on on PiKVM. Without it this menu and [USB port](#usb-port) aren't available, and everything else in the app works the same.

With it, the remote computer sees a device with a folder, like a phone on a USB cable, and both
computers use that folder **at the same time**. Only the file you copy is sent, so small files are quick, and nothing has to be ejected.

| | File exchange | Shared folder |
|---|---|---|
| Who can use it | One computer at a time | Both at once |
| What is sent | The whole stick | Just the file |
| Over there it is | A USB stick, programs open files on it | A device in the file manager. Copy files out of it before you open or change them |
| On PiKVM | Works as it is | Needs the add-on |

To set it up, take `kvmd-mtp.tar.gz` from the [releases](https://github.com/VladFlorinIlie/Pocket-KVM/releases) and follow [its own page](../pikvm/kvmd-mtp/README.md#installing). It also lists
[everything it changes on PiKVM](../pikvm/kvmd-mtp/README.md#what-it-changes-on-pikvm).
Then turn on **App settings › Shared folder**.

1. The folder needs 3 free slots on [PiKVM's USB port](#usb-port). If there are fewer, the menu says so and leads there.
2. Open **Shared folder** in the menu and click **Show it to the remote computer**. PiKVM reconnects its USB, so keyboard and mouse are away for a few
   seconds, and so are PiKVM's microphone and camera on that computer. Better do it before you turn those on.
3. Over there, open **Portable Storage** and in it **Shared**. On Windows it is in the file manager under **This PC**.
4. Here, add files with the button, or drop files and folders on the window while the menu is open. The arrow saves something from the folder, the bin
   deletes it on both sides.

- **The files are in PiKVM's memory**, 256 MB at most (less on a PiKVM with little memory), and gone when PiKVM restarts. They stay when you stop sharing.
- A file that the remote computer is still writing can be saved once it is complete.
- On a phone, or anywhere with a browser, PiKVM's start page has **Shared folder** while you share. There you can upload, download and delete files.

### USB port

**Optional.** This menu needs the same [add-on](../pikvm/kvmd-mtp/README.md) as the shared folder. Everything else in the app works without it.

PiKVM shows the remote computer several devices over one USB cable, and that has room for only so many. The room is counted in slots:

| | Slots |
|---|---|
| Keyboard, absolute mouse, relative mouse | 1 each |
| Virtual drive, microphone, camera | 2 each |
| Microphone together with speakers | 3 |
| Shared folder, network, serial port | 3 each, a plain serial port 2 |

There are 9 on every PiKVM with USB emulation, from the V2 to the V4 Plus. The app doesn't take that for granted and asks PiKVM.

**USB port** in the menu shows what is on, how many slots each takes, and how many are free. Turn off there what you don't need. What has a menu of its own, the
virtual drive and the shared folder, is started and stopped in that menu.

- **Keyboard and one mouse are always on.** Without them you couldn't undo anything from here.
- **Every change reconnects PiKVM's USB.** Keyboard, mouse, microphone and camera are away on the remote computer for a few seconds.
- **The app never turns off anything by itself**, and refuses what doesn't fit. PiKVM's own switches don't count, and with too much on it, the whole port would fail.
- **It lasts until PiKVM restarts.** Then everything is as in PiKVM's configuration again.

The menu appears once PiKVM has the [add-on](../pikvm/kvmd-mtp/README.md), also if you don't want the shared folder. If you add a device to PiKVM's configuration later, run the add-on's `install.sh`
again to get a switch for it.

### Hiding the drive

This is optional, too. An empty CD drive on the remote computer is normal: PiKVM always shows its drive, with or without an image. The app can stop and start it
under **Virtual drive** once PiKVM has a switch for that. The [add-on](../pikvm/kvmd-mtp/README.md) makes one. Without it, in PiKVM's terminal, as root:

```
rw
cat > /etc/kvmd/override.d/drive-switch.yaml <<'END'
kvmd:
    gpio:
        drivers:
            otgconf:
                type: otgconf
        scheme:
            mass_storage.usb0:
                driver: otgconf
                pin: mass_storage.usb0
                mode: output
                pulse: false
END
kvmd -m > /dev/null && systemctl restart kvmd
ro
```

This is PiKVM's own switch, described in [its documentation](https://docs.pikvm.org/usb_dynamic). The restart happens only if the file is correct. To undo it,
delete the file and restart `kvmd`.

While the drive is stopped, PiKVM can't take or delete images. Starting and stopping reconnects USB, so keyboard and mouse are away for a few seconds.
To have it stopped after each start of PiKVM, add `otg: {devices: {msd: {start: false}}}` to `/etc/kvmd/override.yaml` and restart PiKVM.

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
| The other computer shows a CD drive instead of a USB stick | Unplug it under **Virtual drive** and plug it in again. If that doesn't help, turn **USB cable plugged in** off and on under **Keyboard and mouse** |
| "The virtual drive is offline" | It is turned off in PiKVM's configuration, see [Hiding the drive](#hiding-the-drive) |
| "This PiKVM doesn't have the add-on for it" | Install the add-on, see [Shared folder](#shared-folder). If it was there before an update of PiKVM, [it has taken itself out](../pikvm/kvmd-mtp/README.md#installing): install its latest version. Otherwise see `systemctl status kvmd-mtp kvmd-mtp-web` on PiKVM |
| The remote computer doesn't show the shared folder | Stop sharing and start it again. Windows sometimes needs a moment for a new device |
| "… needs 3 slots on PiKVM's USB port" | Turn something else off under [USB port](#usb-port) |
| The remote computer has no PiKVM microphone, camera or relative mouse | See whether it is on under [USB port](#usb-port). After an update of PiKVM or a change in its configuration, it may not have had room when PiKVM started |
| Keyboard and mouse do nothing | **Reset keyboard and mouse**, then check the USB cable |

Settings are in `%APPDATA%\Pocket KVM`, on Linux in `~/.config/pocket-kvm`. Delete that folder to start from scratch.
