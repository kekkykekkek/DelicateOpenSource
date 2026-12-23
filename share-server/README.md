# Delicate share server

`.config share` uploads a config here and gets back a short code such as `7K2Q-X9MD`; `.config import 7K2Q-X9MD` (or the
Configs window) fetches it again. The public one runs at `https://share.delicateclient.dev`. It is one Python file, standard
library only, meant to sit behind a web server with TLS such as Caddy.

## What it stores

- The share code itself (the `DLC1:` text), the code it was given, when it was stored and last fetched, and how often.
- The SHA-256 of the upload's delete key, never the key.
- Nothing about who shared or fetched a config: no addresses, accounts or player names. Addresses are held in memory only,
  for the rate limits, and never written to the log. A share code never holds text settings, friends, accounts or macros.

## API

| Request | Answers |
|---|---|
| `POST /v1/configs`, body a `DLC1:` code | `201 {"code": "7K2Q-X9MD", "token": "<delete key>"}` for a new config; `200 {"code": ...}` with no key when the same config was shared before; `400` not a config; `408` body too slow; `411` no length; `413` over 256 KiB; `429` too many; `503` busy; `507` server full |
| `GET /v1/configs/<code>` | `200` the `DLC1:` text; `404` no such code. Dashes, case and O/0, I/L/1 mix-ups are forgiven |
| `DELETE /v1/configs/<code>` with `Authorization: Bearer <delete key>` | `204` removed; `403` wrong or missing key; `404` already gone |
| `GET /health` | `200 ok` |

Any request can get `503` with `Retry-After: 5` while the server is busy, and `429` with `Retry-After` when a client is over a limit.

## Limits

- A code is at most 256 KiB, and may inflate to at most 1 MiB. A full share (about 420 modules with every setting changed,
  16 long block lists and 60 HUD elements) is 187 KiB inflated and 83 KiB as a code, so real shares sit far below both.
  Caddy refuses bigger bodies before they reach the server.
- Inflating and parsing a code is the costly step: at most 2 run at once, and a request waits 2 s for a turn, then gets
  `503`. This keeps the process well under the unit's 256 MB however many tiny codes arrive together.
- A request has 10 s in all, headers and body included; a client that trickles bytes is cut off at that point (`408`
  when the headers were in).
- Per client (one IPv4 address, or one IPv6 `/64`): 20 new configs and 1 MiB of them an hour (`--upload-kb-per-hour`),
  120 requests a minute across everything but `/health`, and 4 requests in flight at once. Only stored configs count: a
  duplicate or a refused upload spends nothing, and one limit saying no never uses up another.
- All clients together: 8 MiB of new configs an hour (`--max-new-kb-per-hour`), and at most 600 of them
  (`--max-new-per-hour`). The size budget is what protects the database: 512 MB at 8 MiB an hour takes at least 64 hours
  to fill, which is time to notice and run `purge`. Real shares are a few KB to a few tens of KB, so hundreds fit in an
  hour; only a flood of maximum-size codes runs into it, at about 32 an hour. One client can use at most 1 MiB of the 8.
  When a limit says no, the client still copies the full code, which works the same, only longer.
- At most 32 requests in flight in all; the next gets `503`.
- The database is capped at 512 MB (`--max-db-mb`); past it, new configs get `507` but existing codes still load.
- A config nobody fetched for 180 days is deleted (counted from its upload if it was never fetched). The server prunes at
  start and once a day, and runs `VACUUM` when that removed anything, so a full server frees its space again.

## Running it locally

```bash
python3 delicate_share.py serve --port 8085 --db /tmp/share-test.db
```

A client uses it when its profile file has `"shareServer": "http://127.0.0.1:8085"` inside `globalSettings`. Plain HTTP
is only allowed to this machine; anything else has to be HTTPS.

The tests start the real server on 127.0.0.1 and talk to it: `python3 -m unittest -v` in this folder.

## Hosting your own

You need a Debian or Ubuntu machine with Caddy, Python 3.8 or newer, and a domain name pointing at it.

1. Replace `share.delicateclient.dev` with your domain in `Caddyfile.share`, `install.sh`, `delicate-share.service` and
   `delicate-share-check.service`.
2. Copy this folder to the machine and run `sudo bash install.sh` in it. It ends with `health: ok`. Run it again to update.
3. Check `https://<your domain>/health` from elsewhere. It answers `ok`.

The domain must reach Caddy directly. Behind another proxy, such as Cloudflare's, every client would appear to come from
the proxy and share one rate limit.

What gets installed:

- `delicate-share.service` runs the server as its own user, `delicate-share`, with the database in
  `/var/lib/delicate-share/configs.db`. It trusts Caddy's `X-Forwarded-For` for the rate limits.
- `Caddyfile.share` is the site block, added to `/etc/caddy/Caddyfile`. It writes no access log, though Caddy's own
  error log can still hold client addresses.
- `delicate-share-backup.timer` writes a dated copy to `/var/lib/delicate-share/backups` once a day and keeps the newest
  14. They are on the same machine, so copy one elsewhere now and then.
- `delicate-share-check.timer` checks `/health` and the free space every 5 minutes. To get alerts in Discord, put
  `DELICATE_SHARE_WEBHOOK=<webhook URL>` in `/etc/delicate-share/alert.env`, owned by `root:delicate-share` with mode
  `0640`. It posts once when something goes wrong and once when it is fixed.

## Maintenance

Run commands as the server's user, for example:

```bash
sudo -u delicate-share python3 /opt/delicate-share/delicate_share.py stats --db /var/lib/delicate-share/configs.db
sudo -u delicate-share python3 /opt/delicate-share/delicate_share.py backup /var/lib/delicate-share/backup.db --db /var/lib/delicate-share/configs.db
```

| Command | Does |
|---|---|
| `stats` | shows how many configs are stored and how big they are |
| `delete CODE` | removes one code |
| `prune` | runs the 180-day expiry now |
| `purge --since 6` | deletes every config created in the last 6 hours, for a flood of junk |
| `backup PATH` | writes a consistent copy while the server runs; never overwrites a file |

The log is in `journalctl -u delicate-share`: request lines and statuses only, no addresses.
