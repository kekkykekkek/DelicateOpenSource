#!/usr/bin/env bash
# Installs or updates the share server on a Debian or Ubuntu machine that runs Caddy. See README.md.
#   sudo bash install.sh
# Running it again updates the script, the units and the timers in place and touches nothing else.
set -euo pipefail
cd "$(dirname "$0")"

CADDYFILE=${CADDYFILE:-/etc/caddy/Caddyfile}
UNIT=/etc/systemd/system/delicate-share.service

if [ "$(id -u)" -ne 0 ]; then
	echo "Run it with sudo: sudo bash install.sh" >&2
	exit 1
fi
for f in delicate_share.py delicate-share.service Caddyfile.share delicate-share-backup.service delicate-share-backup.timer delicate-share-check.service delicate-share-check.timer; do
	[ -f "$f" ] || { echo "$f is missing; put it next to install.sh" >&2; exit 1; }
done
if [ ! -x /usr/bin/python3 ] || ! /usr/bin/python3 -c 'import sys; sys.exit(0 if sys.version_info >= (3, 8) else 1)'; then
	echo "The share server needs /usr/bin/python3, version 3.8 or newer" >&2
	exit 1
fi

# A first install never takes a port something else already uses.
if [ ! -f "$UNIT" ]; then
	if command -v ss >/dev/null && ss -ltnH | awk '{print $4}' | grep -Eq '(^|:)8085$'; then
		echo "Something else already listens on port 8085; nothing was changed" >&2
		exit 1
	fi
fi

if ! id -u delicate-share >/dev/null 2>&1; then
	useradd --system --no-create-home --shell /usr/sbin/nologin delicate-share
fi

install -D -m 0644 delicate_share.py /opt/delicate-share/delicate_share.py
install -m 0644 delicate-share.service /etc/systemd/system/
install -m 0644 delicate-share-backup.service delicate-share-backup.timer delicate-share-check.service delicate-share-check.timer /etc/systemd/system/
# Where the alert's webhook goes (alert.env, written by hand). Readable by the server's user only, since the URL is a secret.
install -d -m 0750 -o root -g delicate-share /etc/delicate-share

systemctl daemon-reload
if systemctl is-active --quiet delicate-share; then
	systemctl restart delicate-share
else
	systemctl enable --now delicate-share
fi

if [ ! -f "$CADDYFILE" ]; then
	echo "No Caddyfile at $CADDYFILE; add Caddyfile.share to Caddy by hand (or run again with CADDYFILE=<path>)" >&2
	exit 1
fi
if ! grep -q 'share.delicateclient.dev' "$CADDYFILE"; then
	backup="$CADDYFILE.bak-$(date +%Y%m%d-%H%M%S)"
	cp -p "$CADDYFILE" "$backup"
	{ echo; cat Caddyfile.share; } >>"$CADDYFILE"
	if ! caddy validate --config "$CADDYFILE" --adapter caddyfile; then
		cp -p "$backup" "$CADDYFILE"
		echo "Caddy did not accept the new block, so the old Caddyfile is back (copy kept as $backup)" >&2
		exit 1
	fi
	systemctl reload caddy
fi

# The daily backup and the 5-minute check, once the server and Caddy are both set up.
systemctl enable --now delicate-share-backup.timer delicate-share-check.timer

# The server takes a moment to start after a restart.
for _ in $(seq 1 20); do
	if [ "$(curl -fsS http://127.0.0.1:8085/health 2>/dev/null)" = "ok" ]; then
		echo "health: ok"
		exit 0
	fi
	sleep 0.5
done
echo "The share server is not answering on 127.0.0.1:8085; see: journalctl -u delicate-share -n 50" >&2
exit 1
