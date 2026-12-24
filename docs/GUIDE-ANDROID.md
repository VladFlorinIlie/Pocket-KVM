# Guide for Android

## Connecting

Tap **Add** and enter the address you use in the browser: `pikvm.local`, `192.168.1.50`, `https://kvm.example.com:8443`
or a path like `https://example.com/kvm`. Without `http://` in front, the app always uses HTTPS.

- If you leave the password empty, the app asks each time.
- With two-factor login on, the app asks for the code.
- PiKVM's certificate is normally self-made, so the app shows its fingerprint once and remembers it. If it ever changes, the app stops and tells you. Accept only if you know why.

## The screen on a phone

Upright, you get the picture, a touchpad under it, and mouse buttons. Turned sideways, the picture fills the screen and the
controls sit in a bar at the side. On a tablet, panels open next to the picture.

| Do this | On the touchpad | On the picture |
|---|---|---|
| Tap | Left click where the pointer is | Left click where you touch |
| Drag | Move the pointer | Move the pointer. When zoomed in, move the view |
| Drag with the left button held | Tap, then drag at once | Hold, then drag |
| Hold and let go | | Right click |
| Two fingers: tap | Right click | Right click |
| Two fingers: drag | Scroll | Scroll |
| Two fingers: pinch | Zoom the picture | Zoom |
| Three fingers: tap, drag | Middle click, move the view | Middle click, move the view |

**Left**, **Middle** and **Right** stay pressed for as long as you hold them, so you can hold one and move with the other
thumb. The strip at the side scrolls; tap its arrows for one step.

**Clicks you didn't want?** Turn off **Tap to click** under **Menu › Keyboard and mouse › Touch**. The touchpad then only
moves, scrolls and zooms, and the buttons do the clicking.

If you'd rather use the whole picture as a touchpad, pick that under **Menu › Keyboard and mouse › Touch**.

## Typing

**Keyboard** opens your phone's own keyboard. The row above it has the keys phones lack. Tap Ctrl, Alt, Shift or Win for the
next key only; hold it to lock it. The keyboard icon at the end of the row opens a full PC keyboard.

**In landscape**, the keyboard lies over the picture so you can see what you type. The drop icon changes how dark the keys
are. The icon next to it lets the keyboard float: move it by its bar, resize it by the arrows in its corner, and find F-keys
behind the three dots. **Tt** opens your phone's own keyboard instead, which Android doesn't allow to be see-through. To have
the keyboard below the picture, or to change any of this, go to **Menu › Keyboard and mouse › Keyboard in landscape**.

**Letters come out wrong?** The computer isn't set to a US layout. Choose its layout under **Text**, then turn on
**Type through PiKVM's layout** under **Keyboard and mouse**.

A hardware keyboard works as it is. Android keeps some combinations to itself, such as Alt Tab. For those, press the shortcut
key (right Ctrl unless you change it), then the keys one after another.

A mouse connected to your device works too. If PiKVM's mouse is set to **Relative**, click the picture to capture it, as in a
game. Escape gives it back.

## Text

**Text** types a whole text on the computer, from the clipboard if you like. It also copies text off the picture: tap
**Select an area**, drag a box, and the text is on your clipboard. PiKVM does the reading, so
[OCR](https://docs.pikvm.org/ocr/) has to be set up there with your language.

## Sound, microphone, camera

The three buttons at the top. A green dot means it is really running.

- They need the **WebRTC** video mode and a PiKVM set up for [audio](https://docs.pikvm.org/audio/) and [camera](https://docs.pikvm.org/camera/).
- The camera starts when a program on the computer opens the webcam. Until then the button is lit without a dot.
- The microphone and camera never start by themselves. After connecting, the app asks if you want them back.
- With the microphone on, choose between speaker, earpiece and headset in the panel.
- **Unprocessed microphone** turns off noise reduction and echo cancelling. Use headphones with it.
- With the microphone or camera on, the connection stays up when you leave the app or turn the screen off. The notification can end it.

## Virtual drive

Upload an image from your device or a link, pick it, and tap **Plug into the computer**. **Network image** uses a file on
another server without copying it. While **Let the computer write to it** is on, don't cut PiKVM's power.

Pick **CD/DVD** or **USB stick** before plugging it in. Systems look at that only when USB is connected, so after a change the app
reconnects PiKVM's USB cable. Keyboard and mouse are away for two seconds.

Uploads continue in the background.

### Keeping images in PiKVM's memory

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

**Store on** under **Virtual drive** then offers `memory`. Pick it before uploading. To free the memory, unplug the image and delete it.

`Pocket KVM exchange.img` in the list belongs to the file exchange of the app for Windows and Linux. Leave it alone while the other computer has it.

### USB port

**Optional.** This menu needs a small [add-on](../pikvm/kvmd-mtp/README.md) on PiKVM. Everything else in the app works without it.

PiKVM shows the computer several devices over one USB cable, and that has room for only so many. The room is counted in slots:

| | Slots |
|---|---|
| Keyboard, absolute mouse, relative mouse | 1 each |
| Virtual drive, microphone, camera | 2 each |
| Microphone together with speakers | 3 |
| Shared folder, network, serial port | 3 each, a plain serial port 2 |

There are 9 on every PiKVM with USB emulation, from the V2 to the V4 Plus. The app doesn't take that for granted and asks PiKVM.

**USB port** in the menu shows what is on, how many slots each takes, and how many are free. Turn off there what you don't need. The virtual
drive has a menu of its own and is started and stopped there. The shared folder comes from the [app for Windows and Linux](GUIDE-DESKTOP.md#shared-folder). While it is on,
it is listed here too, and can be turned off.

- **Keyboard and one mouse are always on.** Without them you couldn't undo anything from here.
- **Every change reconnects PiKVM's USB.** Keyboard, mouse, microphone and camera are away on the computer for a few seconds.
- **The app never turns off anything by itself**, and refuses what doesn't fit. PiKVM's own switches don't count, and with too much on it, the whole port would fail.
- **It lasts until PiKVM restarts.** Then everything is as in PiKVM's configuration again.

The menu appears once PiKVM has the [add-on](../pikvm/kvmd-mtp/README.md). Installing it is explained on its page. If you add a device to PiKVM's configuration later, run the add-on's `install.sh`
again to get a switch for it.

### Hiding the drive

This is optional, too. An empty CD drive on the computer is normal: PiKVM always shows its drive, with or without an image. The app can stop and start it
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

## Size of buttons and text

**App settings › Size of buttons and text**, from 70% to 150%. It changes only this app, on top of what Android is set to. Smaller
buttons leave more room for the picture on a tablet. The touchpad feels the same at any size.

## Fingerprint lock

**App settings › Fingerprint lock**. The app then asks for your fingerprint or the device's PIN when it opens, and again
after it has been out of sight for as long as you choose. While the lock is on, screenshots are blocked and the recent apps
view is blank. The floating window counts as being in the app.

## When something doesn't work

| Problem | Try |
|---|---|
| "No direct route to PiKVM for WebRTC" | Video mode **Direct H.264**. Something between you and PiKVM blocks UDP |
| Black picture, the computer is on | **Video › Restart video**, or wake the computer with a key |
| Picture lags | Lower the bitrate or resolution under **Video** |
| 30 fps at 1080p, whatever the limit says | PiKVM's encoder stops there. A V4 can do 60 after a change on PiKVM itself: [docs.pikvm.org/video](https://docs.pikvm.org/video/). A V3 can't |
| Pointer doesn't move in BIOS or a game | Mouse **Relative** under **Keyboard and mouse** |
| Keys repeat or stick on a bad network | **Bad connection mode** under **Keyboard and mouse** |
| Microphone or camera greyed out | Not enabled on PiKVM, see the links above |
| The computer shows a CD drive instead of a USB stick | Unplug it under **Virtual drive** and plug it in again. If that doesn't help, turn **USB cable plugged in** off and on under **Keyboard and mouse** |
| "The virtual drive is offline" | It is turned off in PiKVM's configuration, see [Hiding the drive](#hiding-the-drive) |
| Keyboard and mouse do nothing | **Reset keyboard and mouse**, then check the USB cable |
