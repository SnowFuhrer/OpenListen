#!/bin/sh
export ALSA_CONFIG_PATH="${ALSA_CONFIG_PATH:-/usr/share/openlisten/alsa.conf}"
exec /opt/openlisten/bin/openlisten "$@"
