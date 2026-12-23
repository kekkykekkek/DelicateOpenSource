#!/usr/bin/env python3
"""
Delicate's config share server: stores share codes from the client and hands back short codes like 7K2Q-X9MD.

Python 3.8+, standard library only. It speaks plain HTTP on localhost behind a web server with TLS (the client only talks
HTTPS). README.md in this folder covers installing and running it.

Commands:
    serve [--host 127.0.0.1] [--port 8085] [--db configs.db] [--trust-proxy] [--max-db-mb 512]
          [--request-timeout 10] [--max-concurrent 32] [--max-new-per-hour 600] [--max-new-kb-per-hour 8192]
          [--upload-kb-per-hour 1024]
    delete CODE        removes a shared config, for abuse
    prune [--days 180] deletes configs not fetched for that long (serve does this at start and daily)
    purge --since H    deletes every config created in the last H hours, then VACUUMs; for a flood of junk
    backup PATH        copies the database to PATH with sqlite3's backup API, safe while the server runs
    stats              how many configs are stored and how big the database is
    snapshot --dir D   a dated backup in D, keeping the newest --keep (14); the backup timer runs it daily
    check --url U      whether U/health answers and the database has room; with DELICATE_SHARE_WEBHOOK set, posts to that
                       Discord webhook when that changes. The check timer runs it every 5 minutes

API:
    POST   /v1/configs          body: a DLC1: code. 201 {"code": "7K2Q-X9MD", "token": "..."} for a new config, or
                                200 {"code": ...} (no token) when the same config was shared before. 400 not a config,
                                408 body too slow, 411/413 length missing or over 256 KiB, 429 too many, 503 busy, 507 the server is full
    GET    /v1/configs/<code>   the DLC1: code, as text, or 404. Dashes, case and O/0, I/L/1 mix-ups are forgiven
    DELETE /v1/configs/<code>   with "Authorization: Bearer <token>" from the upload: 204 removed, 403 wrong token, 404 gone
    GET    /health              "ok"
    Any request may get 503 with Retry-After: 5 while 32 are already in flight. One client (an IPv4 address or an IPv6 /64)
gets at most 4 in flight, and a request has 10 s in all.

A config not fetched for 180 days is deleted (counted from its upload when nobody ever fetched it).

Nothing about who shared a config is stored: no addresses, no accounts. Addresses live in memory only, for the rate
limits, and never reach the log. A delete token is kept only as its SHA-256.
"""

import argparse
import base64
import hashlib
import hmac
import ipaddress
import json
import os
import queue
import re
import secrets
import socket
import sqlite3
import sys
import threading
import time
import urllib.request
import zlib
from collections import defaultdict, deque
from contextlib import contextmanager
from http.server import BaseHTTPRequestHandler, ThreadingHTTPServer

# Crockford's base32: no I, L, O or U, so a code read aloud or typed from a screenshot comes out right.
ALPHABET = "0123456789ABCDEFGHJKMNPQRSTVWXYZ"
CODE_LENGTH = 8

FULL_CODE = re.compile(r"^DLC1:[A-Za-z0-9_-]+$")
MAX_BODY = 256 * 1024
# A share code with every module changed and the HUD laid out inflates to a few tens of KB (see README), so 1 MiB is generous.
# The cap also bounds what json.loads can build from a tiny code: parsing costs roughly 30 times the text it reads.
MAX_JSON = 1024 * 1024

# New configs one client (an IPv4 address or an IPv6 /64) may store in an hour, by count and by size.
UPLOADS_PER_HOUR = 20
UPLOAD_KB_PER_HOUR = 1024
# New configs the whole server stores in an hour, from anyone. The size budget is what keeps the database from filling:
# 512 MB at 8 MiB an hour takes at least 64 hours, long enough to notice and run `purge`. Real shares are a few KB to a few
# tens of KB, so hundreds fit in an hour; only a flood of maximum-size codes runs into it, at 32 an hour. The count is a
# backstop against a flood of tiny ones.
NEW_PER_HOUR = 600
NEW_KB_PER_HOUR = 8 * 1024
REQUESTS_PER_MINUTE = 120
REQUEST_TIMEOUT = 10
MAX_CONCURRENT = 32
# Inflating and parsing a code is the one expensive step; only this many run at once, and a request waits this long for a turn.
PARSE_SLOTS = 2
PARSE_WAIT = 2.0
# Requests in flight at once from one client (one IPv4 address or one IPv6 /64).
MAX_PER_ADDRESS = 4

# A config nobody fetched for this long is deleted; the prune runs at start and then once a day.
EXPIRE_DAYS = 180
PRUNE_EVERY = 24 * 3600

BUSY_BODY = json.dumps({"error": "the share server is busy, try again in a moment"}).encode("utf-8")
BUSY_RESPONSE = (
    b"HTTP/1.1 503 Service Unavailable\r\nContent-Type: application/json; charset=utf-8\r\n"
    b"Content-Length: " + str(len(BUSY_BODY)).encode("ascii") + b"\r\nRetry-After: 5\r\nCache-Control: no-store\r\n"
    b"Connection: close\r\n\r\n" + BUSY_BODY
)


def normalize(text):
    """The code in [text] as stored, or None: dashes and spaces dropped, upper case, O read as 0 and I or L as 1."""
    code = re.sub(r"[\s-]", "", text).upper().translate(str.maketrans("OIL", "011"))
    if len(code) != CODE_LENGTH or any(c not in ALPHABET for c in code):
        return None
    return code


def pretty(code):
    return code[:4] + "-" + code[4:]


def new_code():
    return "".join(secrets.choice(ALPHABET) for _ in range(CODE_LENGTH))


def digest_of(body):
    return hashlib.sha256(body.encode("utf-8")).hexdigest()


def hash_token(token):
    return hashlib.sha256(token.encode("utf-8")).hexdigest()


def quota_key(address):
    """What the limits count a client by: its IPv4 address, or the /64 an IPv6 address sits in (one home gets a whole /64)."""
    try:
        ip = ipaddress.ip_address(address)
    except ValueError:
        return address
    if ip.version == 6:
        if ip.ipv4_mapped:
            return str(ip.ipv4_mapped)
        return str(ipaddress.ip_network((ip, 64), strict=False))
    return str(ip)


def check_config(text, max_json=MAX_JSON):
    """Why [text] is not a Delicate share code, or None when it is one. Inflates it with a cap, so a gzip bomb is refused unread."""
    if not FULL_CODE.match(text):
        return "not a Delicate share code"
    body = text[len("DLC1:"):]
    try:
        packed = base64.urlsafe_b64decode(body + "=" * (-len(body) % 4))
        inflater = zlib.decompressobj(16 + zlib.MAX_WBITS)
        raw = inflater.decompress(packed, max_json + 1)
        if len(raw) > max_json or inflater.unconsumed_tail:
            return "too large to be a config"
        config = json.loads(raw.decode("utf-8"))
    except (ValueError, zlib.error, UnicodeDecodeError):
        return "the code is damaged"
    if not isinstance(config, dict) or config.get("client") != "Delicate" or not isinstance(config.get("modules"), dict):
        return "not a Delicate config"
    return None


class Store:
    def __init__(self, path, max_bytes):
        self.path = path
        self.max_bytes = max_bytes
        with self.connect() as db:
            db.execute("PRAGMA journal_mode=WAL")
            db.execute(
                "CREATE TABLE IF NOT EXISTS configs (code TEXT PRIMARY KEY, hash TEXT UNIQUE NOT NULL, body TEXT NOT NULL, "
                "created INTEGER NOT NULL, fetches INTEGER NOT NULL DEFAULT 0, last_fetch INTEGER, token_hash TEXT)"
            )
            # Databases from before delete tokens: their configs have none, so only an admin can remove them.
            columns = [row[1] for row in db.execute("PRAGMA table_info(configs)")]
            if "token_hash" not in columns:
                db.execute("ALTER TABLE configs ADD COLUMN token_hash TEXT")

    @contextmanager
    def connect(self):
        """A connection committed and closed when done; sqlite3's own context manager commits but leaves it open."""
        db = sqlite3.connect(self.path, timeout=10)
        try:
            with db:
                yield db
        finally:
            db.close()

    def size(self):
        """Bytes on disk: the database and its write-ahead log."""
        size = 0
        for suffix in ("", "-wal"):
            try:
                size += os.path.getsize(self.path + suffix)
            except OSError:
                pass
        return size

    def full(self):
        return self.size() >= self.max_bytes

    def prune(self, now=None, days=EXPIRE_DAYS):
        """Deletes configs last fetched (or, never fetched, stored) more than [days] ago; returns how many went."""
        now = int(time.time()) if now is None else now
        with self.connect() as db:
            removed = db.execute("DELETE FROM configs WHERE COALESCE(last_fetch, created) < ?", (now - days * 86400,)).rowcount
        if removed:
            self.compact()
        return removed

    def purge(self, hours, now=None):
        """Deletes every config stored in the last [hours] hours, for a flood of junk; returns how many went."""
        now = int(time.time()) if now is None else now
        with self.connect() as db:
            removed = db.execute("DELETE FROM configs WHERE created >= ?", (now - int(hours * 3600),)).rowcount
        if removed:
            self.compact()
        return removed

    def compact(self):
        """Deleting rows does not shrink the file, so a full server would stay full. VACUUM cannot run inside the
        transaction sqlite3 opens around a write, so it gets a connection of its own in autocommit mode."""
        db = sqlite3.connect(self.path, timeout=10, isolation_level=None)
        try:
            db.execute("VACUUM")
            db.execute("PRAGMA wal_checkpoint(TRUNCATE)")
        finally:
            db.close()

    def backup(self, target):
        """A consistent copy of the database at [target], made with sqlite3's backup API while the server keeps running."""
        if os.path.exists(target):
            raise FileExistsError("%s already exists" % target)
        source = sqlite3.connect(self.path, timeout=10)
        copy = sqlite3.connect(target)
        try:
            source.backup(copy)
            copy.execute("PRAGMA journal_mode=DELETE")
        finally:
            copy.close()
            source.close()

    def find(self, digest):
        """The code already given to the config with this [digest], or None."""
        with self.connect() as db:
            row = db.execute("SELECT code FROM configs WHERE hash = ?", (digest,)).fetchone()
        return row[0] if row else None

    def insert(self, body, digest, token_hash):
        """Stores [body] under a new code and returns it. The same config stored meanwhile raises, as do 8 clashing codes."""
        with self.connect() as db:
            for _ in range(8):
                code = new_code()
                try:
                    db.execute(
                        "INSERT INTO configs (code, hash, body, created, token_hash) VALUES (?, ?, ?, ?, ?)",
                        (code, digest, body, int(time.time()), token_hash),
                    )
                    return code
                except sqlite3.IntegrityError:
                    if db.execute("SELECT 1 FROM configs WHERE hash = ?", (digest,)).fetchone():
                        break
        raise RuntimeError("no free code found")

    def delete_with_token(self, code, token):
        """"deleted", "missing", or "forbidden" when [token] is not the one this config was stored with (or it has none)."""
        with self.connect() as db:
            row = db.execute("SELECT token_hash FROM configs WHERE code = ?", (code,)).fetchone()
            if not row:
                return "missing"
            if not row[0] or not token or not hmac.compare_digest(row[0], hash_token(token)):
                return "forbidden"
            db.execute("DELETE FROM configs WHERE code = ?", (code,))
            return "deleted"

    def get(self, code):
        with self.connect() as db:
            row = db.execute("SELECT body FROM configs WHERE code = ?", (code,)).fetchone()
            if row:
                db.execute("UPDATE configs SET fetches = fetches + 1, last_fetch = ? WHERE code = ?", (int(time.time()), code))
            return row[0] if row else None

    def delete(self, code):
        with self.connect() as db:
            return db.execute("DELETE FROM configs WHERE code = ?", (code,)).rowcount > 0

    def stats(self):
        with self.connect() as db:
            count, size = db.execute("SELECT COUNT(*), COALESCE(SUM(LENGTH(body)), 0) FROM configs").fetchone()
        return count, size


class RateLimit:
    """At most [limit] units per [window] seconds for each key, kept in memory only. Most limits count requests, one unit
    each; the size budgets count each upload's bytes."""

    def __init__(self, limit, window):
        self.limit = limit
        self.window = window
        self.events = defaultdict(deque)
        self.totals = defaultdict(int)
        self.lock = threading.Lock()

    def _expire(self, key, now):
        events = self.events[key]
        while events and now - events[0][0] >= self.window:
            self.totals[key] -= events.popleft()[1]

    def _wait(self, key, cost, now):
        """Seconds until [cost] more fits for [key], or 0. The lock is held."""
        self._expire(key, now)
        over = self.totals[key] + cost - self.limit
        if over <= 0:
            return 0
        freed = 0
        for at, spent in self.events[key]:
            freed += spent
            if freed >= over:
                return int(self.window - (now - at)) + 1
        return int(self.window) + 1

    def _record(self, key, cost, now):
        self.events[key].append((now, cost))
        self.totals[key] += cost
        if len(self.events) > 100_000:
            for stale in [k for k, v in self.events.items() if not v or now - v[-1][0] >= self.window]:
                del self.events[stale]
                self.totals.pop(stale, None)

    def peek(self, key, cost=1):
        """Seconds until [key] may spend [cost], or 0, without spending it."""
        with self.lock:
            return self._wait(key, cost, time.monotonic())

    def take(self, key, cost=1):
        """Spends [cost] for [key], whether or not it fits: for a limit checked with [peek] first."""
        now = time.monotonic()
        with self.lock:
            self._expire(key, now)
            self._record(key, cost, now)

    def wait(self, key, cost=1):
        """Seconds until [key] may go again, or 0, spending [cost] when it may."""
        now = time.monotonic()
        with self.lock:
            wait = self._wait(key, cost, now)
            if not wait:
                self._record(key, cost, now)
            return wait


class InFlight:
    """How many requests each client has running, so one client cannot hold every slot."""

    def __init__(self, limit):
        self.limit = limit
        self.counts = {}
        self.lock = threading.Lock()

    def enter(self, key):
        with self.lock:
            if self.counts.get(key, 0) >= self.limit:
                return False
            self.counts[key] = self.counts.get(key, 0) + 1
            return True

    def leave(self, key):
        with self.lock:
            left = self.counts.get(key, 1) - 1
            if left > 0:
                self.counts[key] = left
            else:
                self.counts.pop(key, None)


class Handler(BaseHTTPRequestHandler):
    """One request. [make_server] gives each server its own subclass, with its own store, limits and timeout."""

    server_version = "DelicateShare"
    sys_version = ""
    store = None
    trust_proxy = False
    timeout = REQUEST_TIMEOUT
    uploads = None
    upload_bytes = None
    requests = None
    new_configs = None
    new_bytes = None
    inflight = None
    parse_slots = None
    parse_wait = PARSE_WAIT
    deadline = 0.0

    def setup(self):
        super().setup()
        # The whole request, headers and body, has this long; the socket timeout alone only limits each wait for a byte.
        self.deadline = time.monotonic() + self.timeout

    def address(self):
        own = self.client_address[0]
        # Behind the proxy on this machine, the address it saw is the last one it added.
        if self.trust_proxy and is_loopback(own):
            last = self.headers.get("X-Forwarded-For", "").split(",")[-1].strip()
            try:
                return str(ipaddress.ip_address(last))
            except ValueError:
                pass
        return own

    def send(self, status, body, content_type="application/json", headers=None):
        data = body.encode("utf-8")
        self.send_response(status)
        self.send_header("Content-Type", content_type + "; charset=utf-8")
        self.send_header("Content-Length", str(len(data)))
        self.send_header("Cache-Control", "no-store")
        for name, value in (headers or {}).items():
            self.send_header(name, value)
        self.end_headers()
        self.wfile.write(data)

    def error(self, status, message, headers=None):
        self.send(status, json.dumps({"error": message}), headers=headers)

    def limited(self, limit, key=None):
        wait = limit.wait(quota_key(self.address()) if key is None else key)
        if wait:
            self.error(429, "too many requests, try again in %d seconds" % wait, {"Retry-After": str(wait)})
        return wait > 0

    def code_in_path(self):
        return normalize(self.path[len("/v1/configs/"):])

    def in_flight(self, work):
        """Runs [work] unless this client already has MAX_PER_ADDRESS requests in flight."""
        key = quota_key(self.address())
        if not self.inflight.enter(key):
            return self.error(429, "too many requests at once, try again in a moment", {"Retry-After": "5"})
        try:
            work()
        finally:
            self.inflight.leave(key)

    def read_body(self, length):
        """The request body, or None when it did not all arrive before the request's deadline."""
        chunks = []
        while length > 0:
            remaining = self.deadline - time.monotonic()
            if remaining <= 0:
                return None
            self.connection.settimeout(remaining)
            try:
                chunk = self.rfile.read1(min(length, 65536))
            except OSError:
                return None
            if not chunk:
                return None
            chunks.append(chunk)
            length -= len(chunk)
        return b"".join(chunks)

    def do_GET(self):
        if self.path == "/health":
            return self.send(200, "ok", "text/plain")
        self.in_flight(self.get_config)

    def do_POST(self):
        self.in_flight(self.post_config)

    def do_DELETE(self):
        self.in_flight(self.delete_config)

    def get_config(self):
        if not self.path.startswith("/v1/configs/"):
            return self.error(404, "not found")
        if self.limited(self.requests):
            return
        code = self.code_in_path()
        body = self.store.get(code) if code else None
        if body is None:
            return self.error(404, "no config has that code")
        self.send(200, body, "text/plain")

    def post_config(self):
        if self.path != "/v1/configs":
            return self.error(404, "not found")
        try:
            length = int(self.headers.get("Content-Length", ""))
        except ValueError:
            return self.error(411, "length required")
        if length < 0 or length > MAX_BODY:
            return self.error(413, "too large to be a config")
        if self.limited(self.requests):
            return
        data = self.read_body(length)
        if data is None:
            self.close_connection = True
            return self.error(408, "the request took too long", {"Connection": "close"})
        text = data.decode("utf-8", "replace").strip()
        if not self.parse_slots.acquire(timeout=self.parse_wait):
            return self.error(503, "the share server is busy, try again in a moment", {"Retry-After": "5"})
        try:
            problem = check_config(text)
        finally:
            self.parse_slots.release()
        if problem:
            return self.error(400, problem)
        # Shared before: the same code, even when full or over quota, and no token, which went to whoever stored it.
        digest = digest_of(text)
        code = self.store.find(digest)
        if code:
            return self.send(200, json.dumps({"code": pretty(code)}))
        if self.store.full():
            return self.error(507, "the share server is full")
        # Every limit is checked before any is spent, and only a config actually stored spends them, so a refused or
        # duplicate upload costs nothing and one limit saying no never uses up another.
        client = quota_key(self.address())
        size = len(text.encode("utf-8"))
        spends = ((self.uploads, client, 1), (self.upload_bytes, client, size), (self.new_configs, "all", 1), (self.new_bytes, "all", size))
        wait = max(limit.peek(key, cost) for limit, key, cost in spends)
        if wait:
            return self.error(429, "too many new configs, try again in %d minutes" % ((wait + 59) // 60), {"Retry-After": str(wait)})
        token = secrets.token_urlsafe(24)
        try:
            code = self.store.insert(text, digest, hash_token(token))
        except RuntimeError:
            code = self.store.find(digest)
            if not code:
                raise
            return self.send(200, json.dumps({"code": pretty(code)}))
        for limit, key, cost in spends:
            limit.take(key, cost)
        self.send(201, json.dumps({"code": pretty(code), "token": token}))

    def delete_config(self):
        if not self.path.startswith("/v1/configs/"):
            return self.error(404, "not found")
        if self.limited(self.requests):
            return
        auth = self.headers.get("Authorization", "")
        token = auth[len("Bearer "):].strip() if auth.startswith("Bearer ") else ""
        code = self.code_in_path()
        outcome = self.store.delete_with_token(code, token) if code else "missing"
        if outcome == "missing":
            return self.error(404, "no config has that code")
        if outcome == "forbidden":
            return self.error(403, "wrong delete token")
        self.send_response(204)
        self.send_header("Cache-Control", "no-store")
        self.end_headers()

    def log_message(self, format, *args):
        # The request line and status only: no addresses in the log.
        sys.stderr.write("%s %s\n" % (self.log_date_time_string(), format % args))

    def log_request(self, code="-", size="-"):
        self.log_message('"%s %s" %s', self.command, self.path.split("?")[0][:64], code)


def is_loopback(address):
    try:
        return ipaddress.ip_address(address).is_loopback
    except ValueError:
        return False


class CappedServer(ThreadingHTTPServer):
    """A thread per request, but at most [max_concurrent] at once: the next one is told to come back, not queued.
    A connection that lives longer than [lifetime] seconds is shut down, however slowly it trickles bytes."""

    daemon_threads = True
    request_queue_size = 64

    def __init__(self, address, handler, max_concurrent=MAX_CONCURRENT, lifetime=REQUEST_TIMEOUT):
        self.slots = threading.BoundedSemaphore(max_concurrent)
        self.lifetime = lifetime
        self.live = {}
        self.live_lock = threading.Lock()
        self.stopping = threading.Event()
        # Refused connections are answered by this one thread, so the accept thread never waits on a client.
        self.refused = queue.Queue(maxsize=256)
        super().__init__(address, handler)
        threading.Thread(target=self.reap, name="delicate-share-reaper", daemon=True).start()
        threading.Thread(target=self.answer_refused, name="delicate-share-refuser", daemon=True).start()

    def process_request(self, request, client_address):
        if not self.slots.acquire(blocking=False):
            return self.refuse(request)
        with self.live_lock:
            self.live[request] = time.monotonic()
        try:
            super().process_request(request, client_address)
        except BaseException:
            # The thread never started, so it will not free its slot itself.
            self.forget(request)
            self.slots.release()
            raise

    def process_request_thread(self, request, client_address):
        try:
            super().process_request_thread(request, client_address)
        finally:
            self.forget(request)
            self.slots.release()

    def forget(self, request):
        with self.live_lock:
            self.live.pop(request, None)

    def reap(self):
        while not self.stopping.wait(0.25):
            cutoff = time.monotonic() - self.lifetime
            with self.live_lock:
                late = [request for request, started in self.live.items() if started < cutoff]
            for request in late:
                try:
                    request.shutdown(socket.SHUT_RDWR)
                except OSError:
                    pass

    def server_close(self):
        self.stopping.set()
        super().server_close()

    def refuse(self, request):
        """Called on the accept thread: no reading and no waiting here. The 503 is a few hundred bytes, which a fresh
        socket's send buffer takes whole; reading what the client sent and closing is left to the refuser thread."""
        try:
            request.setblocking(False)
            request.send(BUSY_RESPONSE)
            request.shutdown(socket.SHUT_WR)
            self.refused.put_nowait(request)
            return
        except (OSError, queue.Full):
            pass
        self.shutdown_request(request)

    def answer_refused(self):
        while not self.stopping.is_set():
            try:
                request = self.refused.get(timeout=0.5)
            except queue.Empty:
                continue
            try:
                # What the client already sent is read first, so closing does not reset the connection before it reads the 503.
                request.settimeout(0.05)
                request.recv(65536)
            except OSError:
                pass
            self.shutdown_request(request)

    def handle_error(self, request, client_address):
        # One line, and never the address the request came from.
        sys.stderr.write("%s error while handling a request: %s\n" % (stamp(), sys.exc_info()[0].__name__))


def stamp():
    return time.strftime("%d/%b/%Y %H:%M:%S")


def start_pruner(store, every=PRUNE_EVERY):
    """Prunes [store] every [every] seconds on a daemon thread, logging how many configs went."""

    def loop():
        while True:
            time.sleep(every)
            try:
                sys.stderr.write("%s pruned %d configs\n" % (stamp(), store.prune()))
            except Exception as e:
                sys.stderr.write("%s prune failed: %s\n" % (stamp(), e.__class__.__name__))
            sys.stderr.flush()

    thread = threading.Thread(target=loop, name="delicate-share-pruner", daemon=True)
    thread.start()
    return thread


def make_server(store, host="127.0.0.1", port=8085, trust_proxy=False, request_timeout=REQUEST_TIMEOUT, max_concurrent=MAX_CONCURRENT,
                max_new_per_hour=NEW_PER_HOUR, parse_wait=PARSE_WAIT, max_new_kb_per_hour=NEW_KB_PER_HOUR, upload_kb_per_hour=UPLOAD_KB_PER_HOUR):
    """A server on [host]:[port] with its own handler class, so two servers in one process never share limits."""

    class BoundHandler(Handler):
        pass

    BoundHandler.store = store
    BoundHandler.trust_proxy = trust_proxy
    BoundHandler.timeout = request_timeout
    BoundHandler.uploads = RateLimit(UPLOADS_PER_HOUR, 3600)
    BoundHandler.upload_bytes = RateLimit(upload_kb_per_hour * 1024, 3600)
    BoundHandler.requests = RateLimit(REQUESTS_PER_MINUTE, 60)
    BoundHandler.new_configs = RateLimit(max_new_per_hour, 3600)
    BoundHandler.new_bytes = RateLimit(max_new_kb_per_hour * 1024, 3600)
    BoundHandler.inflight = InFlight(MAX_PER_ADDRESS)
    BoundHandler.parse_slots = threading.BoundedSemaphore(PARSE_SLOTS)
    BoundHandler.parse_wait = parse_wait
    httpd = CappedServer((host, port), BoundHandler, max_concurrent, request_timeout)
    httpd.parse_slots = BoundHandler.parse_slots
    httpd.parse_wait = parse_wait
    return httpd


SNAPSHOT = re.compile(r"^configs-\d{8}-\d{6}\.db$")


def snapshot(store, folder, keep, now=None):
    """A dated backup of [store] in [folder], then deletes all but the newest [keep] of them. Returns the new file's path."""
    os.makedirs(folder, mode=0o700, exist_ok=True)
    name = time.strftime("configs-%Y%m%d-%H%M%S.db", time.gmtime(now))
    path = os.path.join(folder, name)
    store.backup(path)
    old = sorted(f for f in os.listdir(folder) if SNAPSHOT.match(f))
    for stale in old[:-keep] if keep > 0 else []:
        os.remove(os.path.join(folder, stale))
    return path


def health_problems(url, store, timeout=10):
    """What is wrong with the server at [url] and its database, as short lines; empty when all is well."""
    problems = []
    try:
        with urllib.request.urlopen(url.rstrip("/") + "/health", timeout=timeout) as reply:
            if reply.status != 200 or reply.read(16) != b"ok":
                problems.append("%s/health did not answer ok" % url.rstrip("/"))
    except Exception as e:
        problems.append("%s/health did not answer (%s)" % (url.rstrip("/"), e.__class__.__name__))
    used = store.size() / store.max_bytes if store.max_bytes else 0
    if used >= 1:
        problems.append("the database is full, so new configs get 507; run purge or prune")
    elif used >= 0.9:
        problems.append("the database is %d%% full" % int(used * 100))
    return problems


def check(url, store, state_path, webhook=None, timeout=10):
    """Checks the server and posts to [webhook] (a Discord webhook URL) when the problems change, so a long outage is one
    alert and one all-clear, not one every few minutes. Returns the problems found."""
    problems = health_problems(url, store, timeout)
    try:
        with open(state_path) as f:
            before = json.load(f).get("problems", [])
    except (OSError, ValueError):
        before = []
    if problems != before:
        if webhook:
            text = ("Delicate share server: " + "; ".join(problems)) if problems else "Delicate share server is back to normal"
            data = json.dumps({"content": text[:1900], "allowed_mentions": {"parse": []}}).encode("utf-8")
            request = urllib.request.Request(webhook, data=data, headers={"Content-Type": "application/json", "User-Agent": "DelicateShare"})
            try:
                urllib.request.urlopen(request, timeout=timeout).close()
            except Exception as e:
                # Not saved, so the next run tries the alert again.
                sys.stderr.write("%s alert failed: %s\n" % (stamp(), e.__class__.__name__))
                return problems
        tmp = state_path + ".tmp"
        with open(tmp, "w") as f:
            json.dump({"problems": problems}, f)
        os.replace(tmp, state_path)
    return problems


def main():
    parser = argparse.ArgumentParser(description="Delicate config share server")
    commands = parser.add_subparsers(dest="command", required=True)
    serve = commands.add_parser("serve")
    serve.add_argument("--host", default="127.0.0.1")
    serve.add_argument("--port", type=int, default=8085)
    serve.add_argument("--trust-proxy", action="store_true", help="take the address from X-Forwarded-For on requests from localhost")
    serve.add_argument("--max-db-mb", type=int, default=512, help="refuse new configs past this database size")
    serve.add_argument("--request-timeout", type=float, default=REQUEST_TIMEOUT, help="seconds a client may go quiet mid-request")
    serve.add_argument("--max-new-per-hour", type=int, default=NEW_PER_HOUR, help="new configs stored per hour, all clients together")
    serve.add_argument("--max-new-kb-per-hour", type=int, default=NEW_KB_PER_HOUR, help="KB of new configs stored per hour, all clients together")
    serve.add_argument("--upload-kb-per-hour", type=int, default=UPLOAD_KB_PER_HOUR, help="KB of new configs one client may store per hour")
    serve.add_argument("--max-concurrent", type=int, default=MAX_CONCURRENT, help="requests handled at once; the next gets 503")
    delete = commands.add_parser("delete")
    delete.add_argument("code")
    stats = commands.add_parser("stats")
    prune = commands.add_parser("prune")
    prune.add_argument("--days", type=int, default=EXPIRE_DAYS, help="delete configs not fetched for this many days")
    purge = commands.add_parser("purge", help="delete configs created in the last N hours, then VACUUM")
    purge.add_argument("--since", type=float, required=True, metavar="HOURS", help="delete configs created in the last this many hours")
    backup = commands.add_parser("backup", help="copy the database to PATH (a consistent copy, safe while the server runs)")
    backup.add_argument("path")
    snap = commands.add_parser("snapshot", help="a dated backup in DIR, keeping the newest KEEP")
    snap.add_argument("--dir", required=True)
    snap.add_argument("--keep", type=int, default=14)
    health = commands.add_parser("check", help="check URL/health and the database size; alert DELICATE_SHARE_WEBHOOK on a change")
    health.add_argument("--url", required=True)
    health.add_argument("--state", required=True, help="file that remembers the last problems, so an alert goes out once")
    health.add_argument("--max-db-mb", type=int, default=512, help="the same limit the server runs with")
    for command in (serve, delete, stats, prune, purge, backup, snap, health):
        command.add_argument("--db", default="configs.db", help="SQLite database file")
    args = parser.parse_args()
    db = args.db

    store = Store(db, getattr(args, "max_db_mb", 512) * 1024 * 1024)
    if args.command == "delete":
        code = normalize(args.code)
        print("deleted" if code and store.delete(code) else "no config has that code")
        return
    if args.command == "prune":
        print("removed %d configs" % store.prune(days=args.days))
        return
    if args.command == "purge":
        print("removed %d configs" % store.purge(args.since))
        return
    if args.command == "backup":
        os.umask(0o077)
        try:
            store.backup(args.path)
        except (OSError, sqlite3.Error) as e:
            sys.exit("backup failed: %s" % e)
        print("backed up to %s" % args.path)
        return
    if args.command == "snapshot":
        os.umask(0o077)
        try:
            print("backed up to %s" % snapshot(store, args.dir, args.keep))
        except (OSError, sqlite3.Error) as e:
            sys.exit("backup failed: %s" % e)
        return
    if args.command == "check":
        problems = check(args.url, store, args.state, os.environ.get("DELICATE_SHARE_WEBHOOK", "").strip() or None)
        for problem in problems:
            print(problem)
        sys.exit(1 if problems else 0)
    if args.command == "stats":
        count, size = store.stats()
        print("%d configs, %.1f KB of codes" % (count, size / 1024))
        return

    sys.stderr.write("%s pruned %d configs\n" % (stamp(), store.prune()))
    httpd = make_server(store, args.host, args.port, args.trust_proxy, args.request_timeout, args.max_concurrent, args.max_new_per_hour,
                        max_new_kb_per_hour=args.max_new_kb_per_hour, upload_kb_per_hour=args.upload_kb_per_hour)
    start_pruner(store)
    print("Delicate share server on http://%s:%d, database %s" % (args.host, args.port, db), flush=True)
    try:
        httpd.serve_forever()
    except KeyboardInterrupt:
        pass


if __name__ == "__main__":
    main()
