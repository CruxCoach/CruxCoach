import collections
import hashlib
import http.server
import os
import re
import shutil
import subprocess
import tempfile
import threading
import time
import unittest
from pathlib import Path

ROOT = Path(__file__).resolve().parents[1]
SCRIPT = ROOT / "scripts/ci_fetch_robolectric.sh"
JARS = ROOT / "scripts/robolectric-jars.txt"
SDK_OF_ANDROID = {"9": 28, "10": 29, "11": 30, "12": 31, "12.1": 32, "13": 33, "14": 34, "15": 35}


class Repository(http.server.BaseHTTPRequestHandler):
    """A Maven repository that answers a path with 429 as often as `busy` says (with `retry_after` if set), or falls
    silent in the middle of the file as often as `silent` says, then with its file."""

    files: dict = {}
    busy: collections.Counter = collections.Counter()
    silent: collections.Counter = collections.Counter()
    asked: collections.Counter = collections.Counter()
    retry_after: str | None = None
    over = threading.Event()

    def do_GET(self):
        name = self.path.rsplit("/", 1)[-1]
        self.asked[name] += 1
        if self.asked[name] <= self.busy[name]:
            self.send_response(429)
            if self.retry_after:
                self.send_header("Retry-After", self.retry_after)
            self.send_header("Content-Length", "0")
            self.end_headers()
            return
        body = self.files[name]
        self.send_response(200)
        self.send_header("Content-Length", str(len(body)))
        self.end_headers()
        if self.asked[name] <= self.silent[name]:
            self.wfile.write(body[:1])
            self.wfile.flush()
            self.over.wait(50)
            return
        self.wfile.write(body)

    def log_message(self, *_):
        pass


class FetchRobolectricTest(unittest.TestCase):
    def setUp(self):
        Repository.files, Repository.busy, Repository.asked = {}, collections.Counter(), collections.Counter()
        Repository.silent, Repository.over = collections.Counter(), threading.Event()
        Repository.retry_after = None
        self.server = http.server.ThreadingHTTPServer(("127.0.0.1", 0), Repository)
        threading.Thread(target=self.server.serve_forever, daemon=True).start()
        self.temp = tempfile.TemporaryDirectory()
        self.local = Path(self.temp.name) / "m2"
        self.list = Path(self.temp.name) / "jars.txt"

    def tearDown(self):
        Repository.over.set()
        self.server.shutdown()
        self.server.server_close()
        self.temp.cleanup()

    def serve(self, version, body, busy=0, sha256=None):
        name = f"android-all-instrumented-{version}.jar"
        Repository.files[name] = body
        Repository.busy[name] = busy
        with self.list.open("a") as out:
            out.write(f"{version} {sha256 or hashlib.sha256(body).hexdigest()}\n")
        return self.local / "org/robolectric/android-all-instrumented" / version / name

    def fetch(self, retries=2, path=os.environ["PATH"], late_pauses="0 0", late_seconds=30):
        return subprocess.run(
            [str(SCRIPT), str(self.list)],
            env={
                **os.environ,
                "PATH": path,
                "ROBOLECTRIC_BASE_URL": f"http://127.0.0.1:{self.server.server_address[1]}",
                "ROBOLECTRIC_LOCAL_REPO": str(self.local),
                "ROBOLECTRIC_RETRIES": str(retries),
                "ROBOLECTRIC_STALL_SECONDS": "2",
                "ROBOLECTRIC_PAUSES": "0 0",
                "ROBOLECTRIC_LATE_PAUSES": late_pauses,
                "ROBOLECTRIC_LATE_SECONDS": str(late_seconds),
            },
            capture_output=True, text=True, timeout=60,
        )

    def test_a_429_is_tried_again_and_a_present_file_is_not_fetched(self):
        jar = self.serve("1-x", b"one", busy=1)
        self.assertEqual(0, self.fetch().returncode)
        self.assertEqual(b"one", jar.read_bytes())
        self.assertEqual(2, Repository.asked[jar.name])

        result = self.fetch()
        self.assertEqual(0, result.returncode)
        self.assertIn("present  1-x", result.stdout)
        self.assertEqual(2, Repository.asked[jar.name])

    def test_a_connection_that_falls_silent_is_given_up_and_the_file_asked_for_again(self):
        jar = self.serve("1-x", b"one")
        Repository.silent[jar.name] = 1
        started = time.monotonic()
        self.assertEqual(0, self.fetch().returncode)
        self.assertLess(time.monotonic() - started, 30)
        self.assertEqual(b"one", jar.read_bytes())
        self.assertEqual(2, Repository.asked[jar.name])

    def test_a_runtime_that_stays_out_of_reach_is_a_warning_and_the_next_one_still_comes(self):
        gone = self.serve("1-x", b"one", busy=99)
        there = self.serve("2-x", b"two")
        result = self.fetch(retries=0)
        self.assertEqual(0, result.returncode, result.stderr)
        self.assertIn("::warning::", result.stdout)
        self.assertFalse(gone.exists())
        self.assertEqual(b"two", there.read_bytes())

    def test_what_is_missing_after_the_list_is_asked_for_again_at_its_end(self):
        # 2026-12-25: two runtimes got a 429 at once, after 20 and after 60 seconds; 94 tests failed without them.
        late = self.serve("1-x", b"one", busy=4)
        there = self.serve("2-x", b"two")
        result = self.fetch(retries=0)
        self.assertEqual(0, result.returncode, result.stderr)
        self.assertEqual(b"one", late.read_bytes())
        self.assertEqual(b"two", there.read_bytes())
        self.assertNotIn("::warning::", result.stdout)
        self.assertEqual(3 + 2, Repository.asked[late.name])
        self.assertEqual(1, Repository.asked[there.name])
        self.assertLess(result.stdout.index("fetched  2-x"), result.stdout.index("fetched  1-x"))

    def test_the_late_rounds_end_at_their_limit(self):
        gone = self.serve("1-x", b"one", busy=99)
        started = time.monotonic()
        result = self.fetch(retries=0, late_pauses="1 50", late_seconds=10)
        self.assertLess(time.monotonic() - started, 10)
        self.assertEqual(0, result.returncode, result.stderr)
        self.assertEqual(1, result.stdout.count("::warning::Robolectric runtime 1-x"))
        self.assertEqual(3 + 1, Repository.asked[gone.name])

    def test_a_wrong_checksum_in_a_late_round_fails_too(self):
        jar = self.serve("1-x", b"tampered", busy=3, sha256="0" * 64)
        result = self.fetch(retries=0)
        self.assertEqual(1, result.returncode)
        self.assertIn("::error::", result.stdout)
        self.assertEqual([], list(jar.parent.iterdir()))

    def test_a_retry_after_of_hours_is_not_waited_for_and_the_file_asked_for_again(self):
        jar = self.serve("1-x", b"one", busy=2)
        gone = self.serve("2-x", b"two", busy=99)
        Repository.retry_after = "21600"
        started = time.monotonic()
        result = self.fetch()
        self.assertLess(time.monotonic() - started, 30)
        self.assertEqual(0, result.returncode, result.stdout)
        self.assertEqual(b"one", jar.read_bytes())
        self.assertIn("::warning::Robolectric runtime 2-x", result.stdout)
        self.assertEqual([], list(gone.parent.iterdir()))
        self.assertEqual(3 + 2, Repository.asked[gone.name])

    def test_a_curl_that_reports_success_without_a_file_is_no_wrong_checksum(self):
        # What the runner's curl did after a 429 on 2026-12-24: the message, no file, exit code 0.
        for leaves in ("", ': > "$file"; '):
            with self.subTest(leaves=leaves):
                self.list.write_text("")
                version = f"1-{len(leaves)}"
                jar = self.serve(version, b"one")
                there = self.serve(f"2-{len(leaves)}", b"two")
                tools = Path(self.temp.name) / f"bin{len(leaves)}"
                tools.mkdir()
                curl = tools / "curl"
                curl.write_text(
                    '#!/usr/bin/env bash\n'
                    f'case "${{*: -1}}" in *{version}*) ;; *) exec {shutil.which("curl")} "$@";; esac\n'
                    f'file="${{*: -2:1}}"; {leaves}echo "curl: (22) The requested URL returned error: 429" >&2\n'
                )
                curl.chmod(0o755)
                result = self.fetch(path=f"{tools}:{os.environ['PATH']}")
                self.assertEqual(0, result.returncode, result.stdout)
                self.assertNotIn("::error::", result.stdout)
                self.assertIn(f"::warning::Robolectric runtime {version}", result.stdout)
                self.assertEqual(3 + 2, result.stderr.count("429"))
                self.assertEqual([], list(jar.parent.iterdir()))
                self.assertEqual(b"two", there.read_bytes())

    def test_a_wrong_checksum_fails_and_leaves_no_file(self):
        jar = self.serve("1-x", b"tampered", sha256="0" * 64)
        result = self.fetch()
        self.assertEqual(1, result.returncode)
        self.assertIn("::error::", result.stdout)
        self.assertEqual([], list(jar.parent.iterdir()))

    def test_the_list_covers_every_sdk_the_tests_use_and_this_robolectric(self):
        text = JARS.read_text()
        listed = {SDK_OF_ANDROID[line.split("-")[0]] for line in text.splitlines() if line and not line.startswith("#")}
        used = {35}  # the target SDK, for a test that names none
        for source in [*(ROOT / "androidApp/src/test").rglob("*.kt"), *(ROOT / "shared/src").rglob("*Test.kt")]:
            for sdks in re.findall(r"\bsdk = \[([0-9, ]+)]", source.read_text(encoding="utf-8")):
                used |= {int(sdk) for sdk in sdks.split(",")}
        self.assertEqual(set(), used - listed)
        version = re.search(r'^robolectric = "([^"]+)"', (ROOT / "gradle/libs.versions.toml").read_text(), re.M).group(1)
        self.assertIn(f"Robolectric {version} ", text)


if __name__ == "__main__":
    unittest.main()
