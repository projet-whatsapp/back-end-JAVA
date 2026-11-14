#!/bin/sh
set -eu

export DISPLAY=:0

Xvfb "$DISPLAY" -screen 0 "${SCREEN_SIZE:-1280x800x24}" -nolisten tcp -ac &
xvfb_pid=$!

# Give the virtual display time to start before attaching the VNC server.
sleep 1

x11vnc \
    -display "$DISPLAY" \
    -forever \
    -shared \
    -nopw \
    -listen 127.0.0.1 \
    -rfbport 5900 &
vnc_pid=$!

websockify --web=/usr/share/novnc 6080 127.0.0.1:5900 &
websockify_pid=$!

mvn -B javafx:run &
app_pid=$!

cleanup() {
    kill "$app_pid" "$websockify_pid" "$vnc_pid" "$xvfb_pid" 2>/dev/null || true
}
trap cleanup EXIT INT TERM

wait "$app_pid"
