#!/usr/bin/env bash
# Starts a complete PiKVM without the hardware: https://localhost:8443 and http://localhost:8080, admin/admin.
#   testing/up.sh          start (downloads and builds what it needs the first time)
#   testing/up.sh down     stop
# KVMD_TEST_PORTS=4 adds a PiKVM Switch, KVMD_TEST_TOTP=<secret> two-factor sign-in, and KVMD_TEST_LIGHT=1 a small,
# slow video for software emulators. KVMD_TEST_MODEL=v2-hdmiusb-rpi4 is another PiKVM, see kvmd's configs/kvmd/main. What the app sends as microphone ends up in $RUN/mic.raw.
# Needs (Debian/Ubuntu): git python3-venv gcc make ffmpeg nginx-light janus janus-dev ttyd tesseract-ocr openssl
#   libasound2-dev libspeexdsp-dev libopus-dev libglib2.0-dev libjansson-dev fonts-dejavu-core
set -euo pipefail
ulimit -c 0 # A crash must not leave a memory dump in the project
cd "$(dirname "$0")"
HERE=$PWD
WORK=$HERE/.kvmd
RUN=${KVMD_TEST_RUN:-/tmp/pocketkvm-test}
# Known to work together; set to master to try the latest
KVMD_REF=${KVMD_REF:-a0b83a2453ac953c4acb87d677e21c2de5ffe3c9} # 4.247
USTREAMER_REF=${USTREAMER_REF:-d33ac57680ca6ede7e3a26ae01b4445d2d9a75d0}

down() {
    [ -f "$RUN/pids" ] && while read -r p; do kill "$p" 2>/dev/null || true; done < "$RUN/pids"
    [ -f "$RUN/nginx.pid" ] && kill "$(cat "$RUN/nginx.pid")" 2>/dev/null || true
    rm -rf "$RUN"
}
if [ "${1:-}" = down ]; then down; exit 0; fi
down
mkdir -p "$WORK" "$RUN"/{override.d,tmp,janus,mtp}

fetch() { # A branch, tag or commit
    [ "$(cat "$WORK/$1/.git/fetched" 2> /dev/null)" = "$2" ] && return
    rm -rf "${WORK:?}/$1"
    git init -q "$WORK/$1"
    git -C "$WORK/$1" fetch -q --depth 1 "https://github.com/pikvm/$1" "$2"
    git -C "$WORK/$1" checkout -q FETCH_HEAD
    echo "$2" > "$WORK/$1/.git/fetched"
}
fetch kvmd "$KVMD_REF"
fetch ustreamer "$USTREAMER_REF"

if [ ! -x "$WORK/venv/bin/python" ]; then
    python3 -m venv "$WORK/venv"
    "$WORK/venv/bin/pip" -q install aiohttp aiofiles async-lru bcrypt passlib pyotp pyserial pyserial-asyncio pyudev \
        evdev setproctitle psutil pygments pillow python-xlib zstandard ruamel.yaml pyyaml mako 'gpiod>=2.3' dbus-next pyusb
fi
PY=$WORK/venv/bin/python

PLUGIN=$WORK/ustreamer/janus/libjanus_ustreamer.so
INC="-O2 $(pkg-config --cflags glib-2.0) -I$WORK/include -I$WORK/include/janus -I$WORK/include/janus/plugins"
if [ ! -f "$PLUGIN" ]; then
    # Headers before Janus 1.3 make the plugin drop every packet under 76 bytes; PiKVM ships a newer one
    rm -rf "$WORK/include" && mkdir "$WORK/include" && cp -rL /usr/include/janus "$WORK/include/"
    sed -i 's/csrc\[16\]/csrc[0]/' "$WORK/include/janus/rtp.h"
    # Distribution builds of Janus lack one PiKVM patch, and a test machine has no sound cards to probe
    sed -i '/abs_capture_ts/d' "$WORK/ustreamer/janus/src/client.c"
    # ALSA's null capture device has no clock, so pace it here, and play a 440 Hz tone instead of silence
    sed -i '/snd_pcm_readi(acap->dev/a\\t\tstatic int tone = 0; for (uint i = 0; i < acap->pcm_frames; ++i, ++tone) ((s16*)in)[i * 2] = ((s16*)in)[i * 2 + 1] = (tone % 109 - 54) * 150; usleep(1000000ull * acap->pcm_frames / 48000);' "$WORK/ustreamer/janus/src/acap.c"
    sed -i 's|^bool us_au_probe(const char \*name) {|&\n\tif (name != NULL) return true;|' "$WORK/ustreamer/janus/src/au.c"
    # What the computer would hear from the app's microphone, 48 kHz stereo, even when it arrives too slowly to play
    sed -i 's|^\t*us_ring_producer_release(client->aplay_pcm_ring, out_ri);|\t\tstatic FILE *raw = NULL; if (raw == NULL) raw = fopen(getenv("KVMD_TEST_MIC"), "wb"); fwrite(out->data, 4, out->frames, raw); fflush(raw);\n&|' "$WORK/ustreamer/janus/src/client.c"
    CFLAGS="$INC" make -s -C "$WORK/ustreamer/janus" PKG_CONFIG=true > /dev/null
fi
for tool in feeder hostcam; do
    if [ ! -x "$WORK/$tool" ] || [ "janus/$tool.c" -nt "$WORK/$tool" ]; then
        gcc -std=c17 -D_GNU_SOURCE -O2 -I"$WORK/ustreamer/src" "janus/$tool.c" \
            "$WORK"/ustreamer/src/libs/{frame,logging,memsink,memsinksh}.c \
            -o "$WORK/$tool" -lm -lrt -lpthread
    fi
done

"$PY" desktop.py "$RUN/desktop.jpg"
W=1280 H=720 FPS=30
[ -n "${KVMD_TEST_LIGHT:-}" ] && W=640 H=360 FPS=5
ffmpeg -v error -y -loop 1 -framerate $FPS -i "$RUN/desktop.jpg" -t 4 \
    -vf "drawbox=x='mod(t*200,1180)':y=655:w=60:h=8:color=white:t=fill,scale=$W:$H,format=yuv420p" \
    -c:v libx264 -preset veryfast -tune zerolatency -profile:v baseline -g $FPS -b:v 2M -x264-params aud=1:slices=1:repeat-headers=1 \
    -f h264 "$RUN/desktop.h264"
# Kept between runs, so an app that has accepted it isn't asked again
[ -f "$WORK/cert.pem" ] || openssl req -x509 -newkey rsa:2048 -nodes -days 3650 -subj "/O=PiKVM/CN=localhost" \
    -keyout "$WORK/key.pem" -out "$WORK/cert.pem" 2>/dev/null
cp "$WORK/key.pem" "$WORK/cert.pem" "$RUN/"

PYTHONPATH="$WORK/kvmd" "$PY" -c "from kvmd.crypto import KvmdHtpasswdFile as F; h = F('$RUN/htpasswd', new=True); h.set_password('admin', 'admin'); h.save()"
cat > "$RUN/override.yaml" <<Y
kvmd:
    auth: {internal: {type: htpasswd, file: "$RUN/htpasswd"}, usc: {kvmd_users: [], kvmd_groups: []}}
    ocr: {tessdata: "$(dirname "$(find /usr/share -name eng.traineddata | head -1)")", langs: [eng]}
    gpio:
        drivers:
            __v4_locator__: {type: noop}
            __gpio__: {type: noop}
            demo: {type: noop}
            otgconf: {type: otgconf, init_delay: 0.5}
        scheme:
            lamp: {driver: demo, pin: 1, mode: output, initial: false, pulse: false}
            door: {driver: demo, pin: 2, mode: output, switch: false, pulse: {delay: 0.1, min_delay: 0.1}}
            led: {driver: demo, pin: 3, mode: input}
            __wol__: {driver: demo, pin: 4, mode: output, switch: false, pulse: {delay: 0.1, min_delay: 0.1}}
            mass_storage.usb0: {driver: otgconf, pin: mass_storage.usb0, mode: output, pulse: false}
            ffs.usb0: {driver: otgconf, pin: ffs.usb0, mode: output, pulse: false}
            hid.usb2: {driver: otgconf, pin: hid.usb2, mode: output, pulse: false}
            uac2.usb0: {driver: otgconf, pin: uac2.usb0, mode: output, pulse: false}
            uvc.usb0: {driver: otgconf, pin: uvc.usb0, mode: output, pulse: false}
        view:
            header: {title: Rack}
            table:
                - ["#Shelf light", lamp]
                - []
                - ["#Door", led, "door|confirm|Open"]
Y

case "${KVMD_TEST_MODEL:-}" in
    v0-* | v1-*) sed -i '/driver: otgconf\|type: otgconf/d' "$RUN/override.yaml" ;; # Nothing on USB, and kvmd doesn't start with such a switch
    v2-* | v3-*) sed -i '/^ *\(hid.usb2\|uac2.usb0\|uvc.usb0\):/d' "$RUN/override.yaml" ;; # One mouse, nothing extra
esac

sed "s|@RUN@|$RUN|g" nginx.conf > "$RUN/nginx.conf"
# The shared folder's own rules, with the folders of this test in place of PiKVM's
sed "s|/run/kvmd/kvmd.sock|$RUN/kvmd.sock|g; s|/run/kvmd-mtp/|$RUN/mtp/|g; s|/run/kvmd-mtp-web/|$RUN/mtp/|g; s|/usr/share/kvmd/extras/mtp/|$PWD/../pikvm/kvmd-mtp/extras/|g" \
    ../pikvm/kvmd-mtp/extras/nginx.ctx-server.conf > "$RUN/mtp-nginx.conf"
if [ "${KVMD_TEST_ADDON:-yes}" = no ]; then # PiKVM as it comes: no switches, no addresses, no place in memory
    sed -i '/driver: otgconf\|type: otgconf/d' "$RUN/override.yaml"
    : > "$RUN/mtp-nginx.conf"
fi
echo 'general: { debug_level = 4, configs_folder = "'"$RUN/janus"'", plugins_folder = "'"$RUN/janus/plugins"'", transports_folder = "'"$(dirname "$(find /usr/lib -name libjanus_websockets.so | head -1)")"'" }
nat: { ignore_mdns = true, full_trickle = true, nice_debug = false, ice_enforce_list = "'"${KVMD_TEST_ICE:-}"'" }
media: { ipv6 = false, rtp_port_range = "20000-20200", no_media_timer = 0 }
transports: { disable = "libjanus_http.so,libjanus_pfunix.so,libjanus_mqtt.so,libjanus_nanomsg.so,libjanus_rabbitmq.so" }' > "$RUN/janus/janus.jcfg"
echo 'general: { json = "compact", ws = true, ws_port = 8188, ws_ip = "127.0.0.1" }' > "$RUN/janus/janus.transport.websockets.jcfg"
cat > "$RUN/janus/janus.plugin.ustreamer.jcfg" <<J
video: { sink = "kvmd::ustreamer::h264" }
vplay: { sink = "kvmd::ucamera::h264" }
acap: { device = "null", sampling_rate = 48000 }
aplay: { device = "null" }
J
mkdir -p "$RUN/janus/plugins" && cp "$PLUGIN" "$RUN/janus/plugins/"

spawn() { local log=$1; shift; nohup "$@" > "$RUN/$log.log" 2>&1 & echo $! >> "$RUN/pids"; }
spawn feeder "$WORK/feeder" "$RUN/desktop.h264" "$W" "$H" "$FPS"
sleep 0.3
case "${KVMD_TEST_MODEL:-}" in *-hdmiusb-*) ;; *) KVMD_TEST_MIC=$RUN/mic.raw spawn janus janus -F "$RUN/janus" ;; esac # Useless without H.264
spawn mjpeg "$PY" mjpeg.py "$RUN/desktop.jpg" 8189
spawn ttyd ttyd -W -i 127.0.0.1 -p 8190 bash --norc
spawn kvmd "$PY" kvmd_server.py "$WORK/kvmd" "$RUN" kvmd
[ "${KVMD_TEST_ADDON:-yes}" = no ] ||
    SHARE=$RUN/mtp/share INFO=$RUN/mtp/info.json PROFILE=$RUN/sys/kernel/config/usb_gadget/kvmd/configs/c.1 \
        spawn mtp-web "$PY" ../pikvm/kvmd-mtp/kvmd-mtp-web "$RUN/mtp/web.sock"
spawn media "$PY" kvmd_server.py "$WORK/kvmd" "$RUN" media
for _ in $(seq 60); do [ -S "$RUN/kvmd.sock" ] && [ -S "$RUN/media.sock" ] && break; sleep 0.25; done
nginx -c "$RUN/nginx.conf" 2>/dev/null || nginx -c "$RUN/nginx.conf"
for _ in $(seq 40); do
    [ "$(curl -s -o /dev/null -w '%{http_code}' http://127.0.0.1:8080/api/auth/check)" = 401 ] && { echo "Ready: https://localhost:8443 and http://localhost:8080 (admin/admin)"; exit 0; }
    sleep 0.25
done
echo "kvmd did not start; logs are in $RUN" >&2
tail -20 "$RUN/kvmd.log" >&2
exit 1
