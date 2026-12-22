"""Draws the picture the fake capture chip shows: a plain desktop with text for OCR to read."""
import sys
from PIL import Image, ImageDraw, ImageFont

W, H = 1280, 720
img = Image.new("RGB", (W, H), "#27354a")
d = ImageDraw.Draw(img)
for y in range(H):
    d.line([(0, y), (W, y)], fill=(30 + y // 24, 44 + y // 16, 66 + y // 12))


def font(size, mono=False):
    name = "DejaVuSansMono.ttf" if mono else "DejaVuSans.ttf"
    return ImageFont.truetype(f"/usr/share/fonts/truetype/dejavu/{name}", size)


d.rectangle([0, 0, W, 30], fill="#141a24")
d.text((14, 6), "Files    Edit    View    Window", font=font(14), fill="#d5dbe6")
d.text((W - 150, 6), "Mon 21 Dec  18:24", font=font(14), fill="#d5dbe6")
d.rounded_rectangle([90, 80, 800, 520], 10, fill="#10141c", outline="#3b485e")
d.text((110, 90), "root@workstation: ~", font=font(14), fill="#8c99ad")
d.line([(90, 116), (800, 116)], fill="#3b485e")
for i, t in enumerate([
    "$ systemctl status sshd", "sshd.service - OpenSSH Daemon", "   Active: active (running)", "",
    "$ zpool status tank", "  pool: tank", " state: ONLINE", "  scan: scrub repaired 0B in 03:12:44", "", "$ uptime",
    " 18:24:07 up 41 days, load average: 0.12", "$ _",
]):
    d.text((112, 130 + i * 30), t, font=font(18, True), fill="#cfe3d2" if t.startswith("$") else "#c4ccd9")
d.rounded_rectangle([700, 330, 1200, 640], 10, fill="#f4f5f7", outline="#9aa5b5")
d.text((724, 348), "Backup", font=font(18), fill="#1b2430")
d.text((724, 392), "Last run finished 12 minutes ago", font=font(16), fill="#45505f")
d.rounded_rectangle([724, 440, 1176, 456], 8, fill="#d5dae1")
d.rounded_rectangle([724, 440, 1040, 456], 8, fill="#3b6ea8")
d.rounded_rectangle([1070, 582, 1176, 618], 6, fill="#3b6ea8")
d.text((1098, 591), "Verify", font=font(15), fill="white")
d.rectangle([0, H - 44, W, H], fill="#141a24")
for i in range(6):
    d.rounded_rectangle([14 + i * 44, H - 36, 42 + i * 44, H - 8], 6, fill=["#5b7fb0", "#7c9b6d", "#b08a5b", "#8a6fb0", "#5ba7a7", "#b06f7c"][i])
img.save(sys.argv[1], quality=92)
