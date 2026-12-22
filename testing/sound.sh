#!/usr/bin/env bash
# Gives a machine without sound cards a loudspeaker and a microphone that hears a 1000 Hz tone, for the end-to-end tests.
#   testing/sound.sh        start
#   testing/sound.sh down   stop
# Needs (Debian/Ubuntu): pulseaudio pulseaudio-utils ffmpeg
set -euo pipefail
export XDG_RUNTIME_DIR=${XDG_RUNTIME_DIR:-/tmp/pocketkvm-sound}
mkdir -p "$XDG_RUNTIME_DIR" && chmod 700 "$XDG_RUNTIME_DIR"
if [ "${1:-}" = down ]; then pulseaudio --kill 2>/dev/null || true; exit 0; fi
pulseaudio --check 2>/dev/null && exit 0
pulseaudio --daemonize=yes --exit-idle-time=-1 -n \
    -L "module-native-protocol-unix" \
    -L "module-null-sink sink_name=speaker rate=48000 sink_properties=device.description=TestSpeaker" \
    -L "module-null-sink sink_name=voice rate=48000 sink_properties=device.description=Voice" \
    -L "module-remap-source source_name=microphone master=voice.monitor source_properties=device.description=TestMicrophone" 2>/dev/null
pactl set-default-sink speaker
pactl set-default-source microphone
# Someone "talking" into the microphone
nohup ffmpeg -v quiet -re -f lavfi -i "sine=frequency=1000:sample_rate=48000,volume=4" -ac 2 -f s16le - 2>/dev/null \
    | nohup pacat -d voice --raw --format=s16le --channels=2 --rate=48000 > /dev/null 2>&1 &
sleep 1
