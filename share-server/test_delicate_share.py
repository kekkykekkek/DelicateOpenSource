"""Tests for the share server: each one runs the real server on 127.0.0.1 and talks to it over HTTP."""

import base64
import gzip
import http.client
import json
import os
import re
import socket
import sqlite3
import subprocess
import sys
import tempfile
import threading
import time
import unittest
from http.server import BaseHTTPRequestHandler, ThreadingHTTPServer

HERE = os.path.dirname(os.path.abspath(__file__))
sys.path.insert(0, HERE)
import delicate_share  # noqa: E402
SERVER = os.path.join(HERE, "delicate_share.py")
CODE_RE = r"[0-9A-HJKMNP-TV-Z]{4}-[0-9A-HJKMNP-TV-Z]{4}"


def free_port():
    with socket.socket() as s:
        s.bind(("127.0.0.1", 0))
        return s.getsockname()[1]


def pack(raw):
    return "DLC1:" + base64.urlsafe_b64encode(gzip.compress(raw)).decode("ascii").rstrip("=")


def make_code(**extra):
    """A valid share code; [extra] goes into its JSON so each test can make configs that differ."""
    return pack(json.dumps(dict({"format": 1, "client": "Delicate", "modules": {}}, **extra)).encode("utf-8"))


class ServerProcess:
    """The server in its own process. [db] is a folder to keep the database in across a restart; flags become CLI flags."""

    def __init__(self, db=None, **flags):
        self.dir = db
        self.flags = flags
        self.tmp = None
        self.proc = None
        self.port = None

    @property
    def db(self):
        return os.path.join(self.dir, "configs.db")

    def __enter__(self):
        if self.dir is None:
            self.tmp = tempfile.TemporaryDirectory()
            self.dir = self.tmp.name
        self.port = free_port()
        args = [sys.executable, SERVER, "serve", "--host", "127.0.0.1", "--port", str(self.port), "--db", self.db]
        for name, value in self.flags.items():
            flag = "--" + name.replace("_", "-")
            if value is True:
                args.append(flag)
            elif value is not False:
                args += [flag, str(value)]
        self.err = tempfile.TemporaryFile()
        self.proc = subprocess.Popen(args, stdout=subprocess.DEVNULL, stderr=self.err)
        deadline = time.monotonic() + 5
        while time.monotonic() < deadline:
            if self.proc.poll() is not None:
                raise RuntimeError("the server exited: " + self.log)
            try:
                status, _, body = self.request("GET", "/health")
                if status == 200 and body == b"ok":
                    return self
            except OSError:
                pass
            time.sleep(0.05)
        self.stop()
        raise RuntimeError("the server never answered /health: " + self.log)

    def stop(self):
        if self.proc and self.proc.poll() is None:
            self.proc.terminate()
            try:
                self.proc.wait(5)
            except subprocess.TimeoutExpired:
                self.proc.kill()
                self.proc.wait(5)

    def __exit__(self, *exc):
        self.stop()
        self.saved_log = self.log
        self.err.close()
        if self.tmp:
            self.tmp.cleanup()

    @property
    def log(self):
        if getattr(self, "saved_log", None) is not None:
            return self.saved_log
        self.err.seek(0)
        return self.err.read().decode("utf-8", "replace")

    def request(self, method, path, body=None, headers=None):
        conn = http.client.HTTPConnection("127.0.0.1", self.port, timeout=10)
        try:
            conn.request(method, path, body=body, headers=headers or {})
            response = conn.getresponse()
            return response.status, dict(response.getheaders()), response.read()
        finally:
            conn.close()

    def upload(self, code, headers=None):
        status, head, body = self.request("POST", "/v1/configs", code.encode("utf-8"), dict({"Content-Type": "text/plain"}, **(headers or {})))
        try:
            parsed = json.loads(body.decode("utf-8"))
        except ValueError:
            parsed = None
        return status, head, parsed


class UploadTests(unittest.TestCase):
    def test_upload_returns_code_and_token(self):
        with ServerProcess() as server:
            status, _, body = server.upload(make_code())
            self.assertEqual(201, status)
            self.assertTrue(re.fullmatch(CODE_RE, body["code"]), body)
            self.assertEqual(32, len(body["token"]))

    def test_reposting_a_config_gives_its_code_but_no_token(self):
        with ServerProcess() as server:
            code = make_code()
            _, _, first = server.upload(code)
            status, _, again = server.upload(code)
            self.assertEqual(200, status)
            self.assertEqual(first["code"], again["code"])
            self.assertNotIn("token", again)

    def test_duplicate_is_found_even_when_full(self):
        with tempfile.TemporaryDirectory() as db:
            a = make_code(n="a")
            with ServerProcess(db) as server:
                _, _, first = server.upload(a)
            with ServerProcess(db, max_db_mb=0) as server:
                status, _, again = server.upload(a)
                self.assertEqual(200, status)
                self.assertEqual(first["code"], again["code"])
                status, _, _ = server.upload(make_code(n="b"))
                self.assertEqual(507, status)

    def test_invalid_uploads_use_no_quota(self):
        with ServerProcess() as server:
            for _ in range(25):
                self.assertEqual(400, server.upload("DLC1:!!")[0])
            a = make_code(n=0)
            for n in range(20):
                self.assertEqual(201, server.upload(make_code(n=n))[0], n)
            status, head, _ = server.upload(make_code(n=20))
            self.assertEqual(429, status)
            self.assertIn("Retry-After", head)
            self.assertEqual(200, server.upload(a)[0])

    def test_body_over_256_kib_is_refused(self):
        with ServerProcess() as server:
            conn = http.client.HTTPConnection("127.0.0.1", server.port, timeout=10)
            try:
                # The length alone says it is too big; the server answers before any of the body is sent.
                conn.putrequest("POST", "/v1/configs")
                conn.putheader("Content-Length", str(262_145))
                conn.endheaders()
                self.assertEqual(413, conn.getresponse().status)
            finally:
                conn.close()

    def test_gzip_bomb_is_refused(self):
        with ServerProcess() as server:
            status, _, body = server.upload(pack(b" " * 5_000_000))
            self.assertEqual(400, status)
            self.assertEqual("too large to be a config", body["error"])


class DeleteTests(unittest.TestCase):
    def test_delete_needs_its_token(self):
        with ServerProcess() as server:
            _, _, body = server.upload(make_code())
            path = "/v1/configs/" + body["code"]
            self.assertEqual(403, server.request("DELETE", path, headers={"Authorization": "Bearer " + "x" * 32})[0])
            self.assertEqual(403, server.request("DELETE", path)[0])
            self.assertEqual(204, server.request("DELETE", path, headers={"Authorization": "Bearer " + body["token"]})[0])
            self.assertEqual(404, server.request("GET", path)[0])
            self.assertEqual(404, server.request("DELETE", path, headers={"Authorization": "Bearer " + body["token"]})[0])


class AbuseTests(unittest.TestCase):
    def test_slow_client_is_dropped(self):
        with ServerProcess(request_timeout=1) as server:
            with socket.create_connection(("127.0.0.1", server.port)) as s:
                s.sendall(b"GET /health HTTP/1.1\r\n")
                s.settimeout(3)
                self.assertEqual(b"", s.recv(1024))

    def test_busy_server_answers_503_and_recovers(self):
        with ServerProcess(max_concurrent=2, request_timeout=2) as server:
            held = [socket.create_connection(("127.0.0.1", server.port)) for _ in range(2)]
            for s in held:
                s.sendall(b"GET /health HTTP/1.1\r\n")
            time.sleep(0.3)
            status, head, _ = server.request("GET", "/health")
            self.assertEqual(503, status)
            self.assertEqual("5", head.get("Retry-After"))
            for s in held:
                s.close()
            for _ in range(40):
                with socket.create_connection(("127.0.0.1", server.port)) as s:
                    s.sendall(b"GET /v1/configs/AAAA")
            deadline = time.monotonic() + 3
            status = None
            while time.monotonic() < deadline:
                try:
                    status = server.request("GET", "/health")[0]
                except OSError:
                    status = None
                if status == 200:
                    break
                time.sleep(0.1)
            self.assertEqual(200, status)

    def test_forwarded_for_counts_the_real_client(self):
        with ServerProcess(trust_proxy=True) as server:
            for n in range(20):
                self.assertEqual(201, server.upload(make_code(n=n), {"X-Forwarded-For": "192.0.2.1, 203.0.113.9"})[0], n)
            self.assertEqual(429, server.upload(make_code(n=20), {"X-Forwarded-For": "192.0.2.1, 203.0.113.9"})[0])
            self.assertEqual(201, server.upload(make_code(n=21), {"X-Forwarded-For": "198.51.100.7"})[0])
        with ServerProcess() as server:
            for n in range(20):
                self.assertEqual(201, server.upload(make_code(n=n), {"X-Forwarded-For": "203.0.113.%d" % n})[0], n)
            self.assertEqual(429, server.upload(make_code(n=20), {"X-Forwarded-For": "198.51.100.7"})[0])

    def test_logs_never_hold_addresses(self):
        with ServerProcess(trust_proxy=True, request_timeout=1) as server:
            for n in range(21):
                server.upload(make_code(n=n), {"X-Forwarded-For": "192.0.2.1, 203.0.113.9"})
            server.upload(make_code(n=21), {"X-Forwarded-For": "198.51.100.7"})
            server.upload("DLC1:!!", {"X-Forwarded-For": "198.51.100.7"})
            server.request("GET", "/v1/configs/AAAA-BBBB", headers={"X-Forwarded-For": "198.51.100.7"})
            server.request("DELETE", "/v1/configs/AAAA-BBBB", headers={"X-Forwarded-For": "203.0.113.9"})
            with socket.create_connection(("127.0.0.1", server.port)) as s:
                s.sendall(b"GET /health HTTP/1.1\r\nX-Forwarded-For: 203.0.113.9\r\n")
                s.settimeout(3)
                s.recv(1024)
        log = server.log
        self.assertIn("POST", log)
        self.assertNotIn("203.0.113.9", log)
        self.assertNotIn("198.51.100.7", log)


class InProcess:
    """The server inside this process, for tests that reach into its slots or its sockets."""

    def __init__(self, **options):
        self.tmp = tempfile.TemporaryDirectory()
        self.store = delicate_share.Store(os.path.join(self.tmp.name, "configs.db"), 512 * 1024 * 1024)
        self.httpd = delicate_share.make_server(self.store, "127.0.0.1", 0, **options)
        self.port = self.httpd.server_address[1]
        self.thread = threading.Thread(target=self.httpd.serve_forever, daemon=True)

    def __enter__(self):
        self.thread.start()
        return self

    def __exit__(self, *exc):
        self.httpd.shutdown()
        self.httpd.server_close()
        self.tmp.cleanup()

    def post(self, code):
        conn = http.client.HTTPConnection("127.0.0.1", self.port, timeout=10)
        try:
            conn.request("POST", "/v1/configs", code.encode("utf-8"), {"Content-Type": "text/plain"})
            response = conn.getresponse()
            return response.status, dict(response.getheaders()), response.read()
        finally:
            conn.close()


class MemoryAbuseTests(unittest.TestCase):
    def test_inflate_cap_is_one_mib(self):
        self.assertEqual(1024 * 1024, delicate_share.MAX_JSON)

    def test_config_just_over_the_cap_is_refused_without_parsing(self):
        with ServerProcess() as server:
            padding = "x" * (1024 * 1024)
            status, _, body = server.upload(make_code(pad=padding))
            self.assertEqual(400, status)
            self.assertEqual("too large to be a config", body["error"])

    def test_parsing_waits_two_seconds_for_a_slot_then_answers_503(self):
        with InProcess(parse_wait=0.3) as server:
            self.assertTrue(server.httpd.parse_slots.acquire(timeout=1))
            self.assertTrue(server.httpd.parse_slots.acquire(timeout=1))
            started = time.monotonic()
            status, head, _ = server.post(make_code(n=1))
            self.assertEqual(503, status)
            self.assertIn("Retry-After", head)
            self.assertLess(time.monotonic() - started, 2)
            server.httpd.parse_slots.release()
            self.assertEqual(201, server.post(make_code(n=1))[0])

    def test_two_parse_slots_and_a_two_second_wait_by_default(self):
        with InProcess() as server:
            self.assertEqual(2.0, server.httpd.parse_wait)
            self.assertTrue(server.httpd.parse_slots.acquire(blocking=False))
            self.assertTrue(server.httpd.parse_slots.acquire(blocking=False))
            self.assertFalse(server.httpd.parse_slots.acquire(blocking=False))


def trickle(port, request, interval, seconds):
    """Sends [request] a byte at a time, one per [interval]; returns how long the server let it go on."""
    started = time.monotonic()
    with socket.create_connection(("127.0.0.1", port)) as s:
        s.settimeout(0.05)
        for byte in request:
            if time.monotonic() - started > seconds:
                break
            try:
                s.sendall(bytes([byte]))
            except OSError:
                break
            try:
                if s.recv(1024) == b"":
                    break
                break
            except socket.timeout:
                pass
            time.sleep(interval)
    return time.monotonic() - started


class SlowClientTests(unittest.TestCase):
    def test_a_trickled_body_is_cut_off_at_the_overall_deadline(self):
        head = b"POST /v1/configs HTTP/1.1\r\nContent-Length: 2000\r\n\r\n"
        with ServerProcess(request_timeout=2) as server:
            with socket.create_connection(("127.0.0.1", server.port)) as s:
                s.sendall(head)
                started = time.monotonic()
                dropped = None
                s.settimeout(0.05)
                while time.monotonic() - started < 6:
                    try:
                        s.sendall(b"x")
                        data = s.recv(1024)
                        dropped = time.monotonic() - started
                        self.assertTrue(data == b"" or b" 408 " in data, data)
                        break
                    except socket.timeout:
                        pass
                    except OSError:
                        dropped = time.monotonic() - started
                        break
                    time.sleep(0.5)
            self.assertIsNotNone(dropped, "the server never cut the trickle off")
            self.assertLess(dropped, 4)

    def test_trickled_headers_are_cut_off_too(self):
        with ServerProcess(request_timeout=2) as server:
            held = trickle(server.port, b"GET /health HTTP/1.1\r\nX-Pad: " + b"a" * 100, 0.5, 8)
            self.assertLess(held, 4)

    def test_slow_bodies_from_one_address_hold_at_most_four_slots(self):
        with ServerProcess(request_timeout=10) as server:
            head = b"POST /v1/configs HTTP/1.1\r\nContent-Length: 2000\r\n\r\n"
            held = []
            try:
                for _ in range(4):
                    s = socket.create_connection(("127.0.0.1", server.port))
                    s.sendall(head)
                    held.append(s)
                time.sleep(0.4)
                status, head_, _ = server.upload(make_code(n=1))
                self.assertEqual(429, status)
                self.assertIn("Retry-After", head_)
                self.assertEqual(200, server.request("GET", "/health")[0])
            finally:
                for s in held:
                    s.close()

    def test_in_flight_is_counted_per_forwarded_address(self):
        with ServerProcess(request_timeout=10, trust_proxy=True) as server:
            head = b"POST /v1/configs HTTP/1.1\r\nX-Forwarded-For: 192.0.2.1\r\nContent-Length: 2000\r\n\r\n"
            held = []
            try:
                for _ in range(4):
                    s = socket.create_connection(("127.0.0.1", server.port))
                    s.sendall(head)
                    held.append(s)
                time.sleep(0.4)
                self.assertEqual(429, server.upload(make_code(n=1), {"X-Forwarded-For": "192.0.2.1"})[0])
                self.assertEqual(201, server.upload(make_code(n=2), {"X-Forwarded-For": "198.51.100.7"})[0])
            finally:
                for s in held:
                    s.close()

    def test_the_busy_answer_does_not_read_the_socket_on_the_accept_thread(self):
        release = threading.Event()
        reads = []

        class Fake:
            def settimeout(self, value):
                pass

            def setblocking(self, flag):
                pass

            def recv(self, size):
                reads.append(threading.current_thread())
                release.wait(2)
                return b""

            def send(self, data):
                return len(data)

            def sendall(self, data):
                pass

            def shutdown(self, how):
                pass

            def close(self):
                pass

        with InProcess(max_concurrent=1) as server:
            self.assertTrue(server.httpd.slots.acquire(blocking=False))
            started = time.monotonic()
            server.httpd.process_request(Fake(), ("127.0.0.1", 1))
            self.assertLess(time.monotonic() - started, 0.5)
            release.set()
            time.sleep(0.2)
            self.assertNotIn(threading.current_thread(), reads)


class QuotaTests(unittest.TestCase):
    def test_ipv6_addresses_share_a_quota_by_their_64(self):
        key = delicate_share.quota_key
        self.assertEqual(key("2001:db8:1:2::1"), key("2001:db8:1:2:ffff:ffff:ffff:ffff"))
        self.assertNotEqual(key("2001:db8:1:2::1"), key("2001:db8:1:3::1"))
        self.assertEqual("192.0.2.5", key("192.0.2.5"))
        self.assertEqual("192.0.2.5", key("::ffff:192.0.2.5"))

    def test_one_64_cannot_dodge_the_upload_limit_with_many_addresses(self):
        with ServerProcess(trust_proxy=True) as server:
            for n in range(20):
                self.assertEqual(201, server.upload(make_code(n=n), {"X-Forwarded-For": "2001:db8:1:2::%x" % (n + 1)})[0], n)
            self.assertEqual(429, server.upload(make_code(n=20), {"X-Forwarded-For": "2001:db8:1:2::ffff"})[0])
            self.assertEqual(201, server.upload(make_code(n=21), {"X-Forwarded-For": "2001:db8:1:3::1"})[0])

    def test_global_cap_on_new_configs_per_hour(self):
        self.assertEqual(600, delicate_share.NEW_PER_HOUR)
        with ServerProcess(trust_proxy=True, max_new_per_hour=3) as server:
            first = None
            for n in range(3):
                status, _, body = server.upload(make_code(n=n), {"X-Forwarded-For": "192.0.2.%d" % (n + 1)})
                self.assertEqual(201, status)
                first = first or make_code(n=0)
            status, head, _ = server.upload(make_code(n=3), {"X-Forwarded-For": "192.0.2.50"})
            self.assertEqual(429, status)
            self.assertIn("Retry-After", head)
            # A config stored already still answers, and a bad upload costs nothing.
            self.assertEqual(200, server.upload(first, {"X-Forwarded-For": "192.0.2.50"})[0])
            self.assertEqual(400, server.upload("DLC1:!!", {"X-Forwarded-For": "192.0.2.50"})[0])

    def test_global_size_budget_lets_small_configs_through_and_stops_big_ones(self):
        self.assertEqual(8 * 1024, delicate_share.NEW_KB_PER_HOUR)
        # About 150 KB each, random so it does not compress: two fit in a 400 KB hour, a third does not.
        big = lambda n: make_code(n=n, blob=base64.b64encode(os.urandom(112_500)).decode("ascii"))
        with ServerProcess(trust_proxy=True, max_new_kb_per_hour=400) as server:
            self.assertEqual(201, server.upload(big(0), {"X-Forwarded-For": "192.0.2.1"})[0])
            self.assertEqual(201, server.upload(big(1), {"X-Forwarded-For": "192.0.2.2"})[0])
            status, head, body = server.upload(big(2), {"X-Forwarded-For": "192.0.2.3"})
            self.assertEqual(429, status, body)
            self.assertIn("Retry-After", head)
            # An ordinary small config still fits in what is left.
            self.assertEqual(201, server.upload(make_code(n=3), {"X-Forwarded-For": "192.0.2.4"})[0])

    def test_one_client_cannot_use_up_the_hour_with_big_configs(self):
        self.assertEqual(1024, delicate_share.UPLOAD_KB_PER_HOUR)
        big = lambda n: make_code(n=n, blob=base64.b64encode(os.urandom(112_500)).decode("ascii"))
        with ServerProcess(trust_proxy=True, upload_kb_per_hour=400) as server:
            self.assertEqual(201, server.upload(big(0), {"X-Forwarded-For": "192.0.2.1"})[0])
            self.assertEqual(201, server.upload(big(1), {"X-Forwarded-For": "192.0.2.1"})[0])
            self.assertEqual(429, server.upload(big(2), {"X-Forwarded-For": "192.0.2.1"})[0])
            # Someone else is not held up by it.
            self.assertEqual(201, server.upload(big(3), {"X-Forwarded-For": "192.0.2.2"})[0])

    def test_a_refused_upload_spends_no_other_limit(self):
        with ServerProcess(trust_proxy=True, max_new_per_hour=1) as server:
            self.assertEqual(201, server.upload(make_code(n=0), {"X-Forwarded-For": "192.0.2.1"})[0])
            # The global count says no, so this client's own count must not be spent on the refusal.
            for n in range(1, 25):
                self.assertEqual(429, server.upload(make_code(n=n), {"X-Forwarded-For": "192.0.2.9"})[0])
        limit = delicate_share.RateLimit(2, 3600)
        self.assertEqual(0, limit.peek("a"))
        self.assertEqual(0, limit.peek("a"))
        limit.take("a")
        limit.take("a")
        self.assertGreater(limit.peek("a"), 0)
        self.assertEqual(0, limit.peek("b"))

    def test_a_cost_bigger_than_what_is_left_waits_for_the_oldest_to_age_out(self):
        limit = delicate_share.RateLimit(100, 3600)
        self.assertEqual(0, limit.wait("a", 60))
        self.assertGreater(limit.wait("a", 60), 3500)
        self.assertEqual(0, limit.wait("a", 40))


class OperationsTests(unittest.TestCase):
    def setUp(self):
        self.tmp = tempfile.TemporaryDirectory()
        self.path = os.path.join(self.tmp.name, "configs.db")
        self.store = delicate_share.Store(self.path, 512 * 1024 * 1024)

    def tearDown(self):
        self.tmp.cleanup()

    def test_snapshot_keeps_only_the_newest(self):
        folder = os.path.join(self.tmp.name, "backups")
        made = [delicate_share.snapshot(self.store, folder, 3, now=1_800_000_000 + day * DAY) for day in range(5)]
        kept = sorted(os.listdir(folder))
        self.assertEqual([os.path.basename(p) for p in made[-3:]], kept)
        # A file that is not one of ours is never deleted.
        open(os.path.join(folder, "notes.txt"), "w").close()
        delicate_share.snapshot(self.store, folder, 1, now=1_800_000_000 + 9 * DAY)
        self.assertIn("notes.txt", os.listdir(folder))
        self.assertEqual(2, len(os.listdir(folder)))

    def test_snapshot_command(self):
        folder = os.path.join(self.tmp.name, "backups")
        done = subprocess.run([sys.executable, SERVER, "snapshot", "--dir", folder, "--keep", "2", "--db", self.path],
                              capture_output=True, text=True, timeout=30)
        self.assertEqual(0, done.returncode, done.stderr)
        self.assertEqual(1, len(os.listdir(folder)))

    def webhook(self):
        """A local stand-in for a Discord webhook: returns its URL and the list of messages it gets."""
        got = []

        class Hook(BaseHTTPRequestHandler):
            def do_POST(self):
                got.append(json.loads(self.rfile.read(int(self.headers["Content-Length"]))))
                self.send_response(204)
                self.end_headers()

            def log_message(self, *args):
                pass

        httpd = ThreadingHTTPServer(("127.0.0.1", 0), Hook)
        threading.Thread(target=httpd.serve_forever, daemon=True).start()
        self.addCleanup(httpd.server_close)
        self.addCleanup(httpd.shutdown)
        return "http://127.0.0.1:%d/hook" % httpd.server_address[1], got

    def test_check_alerts_once_when_down_and_once_when_back(self):
        hook, got = self.webhook()
        state = os.path.join(self.tmp.name, "state.json")
        with ServerProcess() as server:
            url = "http://127.0.0.1:%d" % server.port
            self.assertEqual([], delicate_share.check(url, self.store, state, hook))
            self.assertEqual([], got)
        # The server is gone now.
        self.assertTrue(delicate_share.check(url, self.store, state, hook, timeout=2))
        self.assertTrue(delicate_share.check(url, self.store, state, hook, timeout=2))
        self.assertEqual(1, len(got))
        self.assertIn("did not answer", got[0]["content"])
        with ServerProcess() as server:
            url = "http://127.0.0.1:%d" % server.port
            self.assertEqual([], delicate_share.check(url, self.store, state, hook))
        self.assertEqual(2, len(got))
        self.assertIn("back to normal", got[1]["content"])

    def test_check_warns_when_the_database_is_nearly_full(self):
        with ServerProcess() as server:
            url = "http://127.0.0.1:%d" % server.port
            tiny = delicate_share.Store(self.path, max(1, int(self.store.size() / 0.95)))
            problems = delicate_share.health_problems(url, tiny)
        self.assertEqual(1, len(problems), problems)
        self.assertIn("full", problems[0])

    def test_check_command_exits_nonzero_on_a_problem(self):
        state = os.path.join(self.tmp.name, "state.json")
        env = dict(os.environ, DELICATE_SHARE_WEBHOOK="")
        done = subprocess.run([sys.executable, SERVER, "check", "--url", "http://127.0.0.1:%d" % free_port(), "--state", state, "--db", self.path],
                              capture_output=True, text=True, timeout=30, env=env)
        self.assertEqual(1, done.returncode, done.stderr)
        self.assertIn("did not answer", done.stdout)


DAY = 86400


class ExpiryTests(unittest.TestCase):
    def setUp(self):
        self.tmp = tempfile.TemporaryDirectory()
        self.path = os.path.join(self.tmp.name, "configs.db")
        self.store = delicate_share.Store(self.path, 512 * 1024 * 1024)
        self.now = int(time.time())

    def tearDown(self):
        self.tmp.cleanup()

    def stored(self, created, last_fetch=None):
        body = make_code(created=created)
        code = self.store.insert(body, delicate_share.digest_of(body), None)
        db = sqlite3.connect(self.path)
        with db:
            db.execute("UPDATE configs SET created = ?, last_fetch = ? WHERE code = ?", (created, last_fetch, code))
        db.close()
        return code

    def test_unfetched_for_180_days_is_removed(self):
        code = self.stored(self.now - 181 * DAY)
        self.assertEqual(1, self.store.prune(self.now))
        self.assertIsNone(self.store.get(code))

    def test_179_days_is_kept(self):
        code = self.stored(self.now - 179 * DAY)
        self.assertEqual(0, self.store.prune(self.now))
        self.assertIsNotNone(self.store.get(code))

    def test_a_recent_fetch_keeps_an_old_config(self):
        code = self.stored(self.now - 400 * DAY, self.now - 10 * DAY)
        self.assertEqual(0, self.store.prune(self.now))
        self.assertIsNotNone(self.store.get(code))

    def test_prune_command_reports_what_it_removed(self):
        self.stored(self.now - 181 * DAY)
        done = subprocess.run([sys.executable, SERVER, "prune", "--db", self.path], capture_output=True, text=True, timeout=30)
        self.assertEqual(0, done.returncode, done.stderr)
        self.assertIn("removed 1 configs", done.stdout)

    def test_prune_frees_space_so_uploads_work_again(self):
        with tempfile.TemporaryDirectory() as folder:
            # The size budgets would stop this one client long before the database fills, so they are lifted here.
            with ServerProcess(folder, max_db_mb=1, upload_kb_per_hour=100_000, max_new_kb_per_hour=100_000) as server:
                statuses = []
                for n in range(19):
                    # Random text does not compress, so each config takes about 150 KB of the database.
                    status = server.upload(make_code(n=n, blob=base64.b64encode(os.urandom(112_500)).decode("ascii")))[0]
                    statuses.append(status)
                    if status == 507:
                        break
                self.assertEqual(507, statuses[-1], statuses)
            db = sqlite3.connect(server.db)
            with db:
                db.execute("UPDATE configs SET created = created - ?", (181 * DAY,))
            db.close()
            with ServerProcess(folder, max_db_mb=1) as server:
                self.assertEqual(201, server.upload(make_code(fresh=True))[0])
                self.assertLess(delicate_share.Store(server.db, 1024 * 1024).size(), 1024 * 1024)


class AdminTests(ExpiryTests):
    def test_prune_vacuums_only_when_it_removed_rows(self):
        calls = []
        self.store.compact = lambda: calls.append(1)
        self.stored(self.now - 5 * DAY)
        self.assertEqual(0, self.store.prune(self.now))
        self.assertEqual([], calls)
        self.stored(self.now - 181 * DAY)
        self.assertEqual(1, self.store.prune(self.now))
        self.assertEqual([1], calls)

    def test_purge_deletes_configs_made_in_the_last_hours(self):
        old = self.stored(self.now - 30 * 3600)
        recent = self.stored(self.now - 2 * 3600)
        newest = self.stored(self.now - 60)
        self.assertEqual(2, self.store.purge(3, self.now))
        self.assertIsNotNone(self.store.get(old))
        self.assertIsNone(self.store.get(recent))
        self.assertIsNone(self.store.get(newest))

    def test_purge_command_reports_and_vacuums(self):
        self.stored(self.now - 60)
        keep = self.stored(self.now - 30 * 3600)
        done = subprocess.run([sys.executable, SERVER, "purge", "--since", "2", "--db", self.path], capture_output=True, text=True, timeout=30)
        self.assertEqual(0, done.returncode, done.stderr)
        self.assertIn("removed 1 configs", done.stdout)
        self.assertIsNotNone(self.store.get(keep))

    def test_purge_needs_since(self):
        done = subprocess.run([sys.executable, SERVER, "purge", "--db", self.path], capture_output=True, text=True, timeout=30)
        self.assertNotEqual(0, done.returncode)

    def test_backup_command_copies_the_database(self):
        code = self.stored(self.now - 60)
        target = os.path.join(self.tmp.name, "copy.db")
        done = subprocess.run([sys.executable, SERVER, "backup", target, "--db", self.path], capture_output=True, text=True, timeout=30)
        self.assertEqual(0, done.returncode, done.stderr)
        db = sqlite3.connect(target)
        try:
            self.assertEqual([(code,)], db.execute("SELECT code FROM configs").fetchall())
        finally:
            db.close()
        self.assertEqual(0o600, os.stat(target).st_mode & 0o777)
        again = subprocess.run([sys.executable, SERVER, "backup", target, "--db", self.path], capture_output=True, text=True, timeout=30)
        self.assertNotEqual(0, again.returncode)
        self.assertIn("already exists", again.stderr)

    def test_backup_of_a_missing_database_makes_no_empty_copy(self):
        target = os.path.join(self.tmp.name, "never.db")
        done = subprocess.run([sys.executable, SERVER, "backup", target, "--db", os.path.join(self.tmp.name, "nope", "x.db")], capture_output=True, text=True, timeout=30)
        self.assertNotEqual(0, done.returncode)
        self.assertFalse(os.path.exists(target))


class DeployTests(unittest.TestCase):
    def read(self, name):
        with open(os.path.join(HERE, name)) as f:
            return f.read()

    def test_deploy_files_agree(self):
        unit = self.read("delicate-share.service")
        start = [line for line in unit.splitlines() if line.startswith("ExecStart=")]
        self.assertEqual(1, len(start), unit)
        for flag in ("--host 127.0.0.1", "--port 8085", "--db /var/lib/delicate-share/configs.db"):
            self.assertIn(flag, start[0])
        # Without it every player would share the proxy's address, and so one rate limit.
        self.assertIn("--trust-proxy", start[0])
        caddy = self.read("Caddyfile.share")
        self.assertIn("reverse_proxy 127.0.0.1:8085", caddy)
        self.assertIn("max_size 256KiB", caddy)
        self.assertEqual(256 * 1024, delicate_share.MAX_BODY)
        self.assertEqual(0, subprocess.run(["bash", "-n", os.path.join(HERE, "install.sh")]).returncode)

    def test_timers_agree_with_the_server(self):
        server = self.read("delicate-share.service")
        user = re.search(r"^User=(\S+)", server, re.M).group(1)
        max_db = re.search(r"--max-db-mb (\d+)", server)
        for name in ("delicate-share-backup.service", "delicate-share-check.service"):
            unit = self.read(name)
            self.assertIn("User=%s" % user, unit)
            self.assertIn("--db /var/lib/delicate-share/configs.db", unit)
            self.assertIn("ReadWritePaths=/var/lib/delicate-share", unit)
            self.assertIn("Type=oneshot", unit)
        check = self.read("delicate-share-check.service")
        # The check warns against the same limit the server refuses at.
        self.assertIn("--max-db-mb %s" % (max_db.group(1) if max_db else "512"), check)
        self.assertIn("--url https://share.delicateclient.dev", check)
        self.assertIn("EnvironmentFile=-/etc/delicate-share/alert.env", check)
        for timer in ("delicate-share-backup.timer", "delicate-share-check.timer"):
            self.assertIn("WantedBy=timers.target", self.read(timer))
        install = self.read("install.sh")
        for name in ("delicate-share-backup.service", "delicate-share-backup.timer", "delicate-share-check.service", "delicate-share-check.timer"):
            self.assertIn(name, install)
        self.assertIn("enable --now delicate-share-backup.timer delicate-share-check.timer", install)

    def test_readme_matches_the_deploy_files(self):
        readme = self.read("README.md")
        user = re.search(r"^User=(\S+)", self.read("delicate-share.service"), re.M).group(1)
        self.assertIn("sudo -u %s python3 /opt/delicate-share/delicate_share.py backup " % user, readme)
        self.assertNotIn("sqlite3 /var", readme)
        self.assertIn("purge --since", readme)
        self.assertNotIn("/tmp/delicate-share", readme)
        self.assertIn("error log", readme)
        self.assertIn("client addresses", readme)
        self.assertNotIn("no access log of\n  addresses", readme)
        self.assertIn("alert.env", readme)
        self.assertIn("DELICATE_SHARE_WEBHOOK", readme)
        self.assertIn("/var/lib/delicate-share/backups", readme)


if __name__ == "__main__":
    unittest.main()
