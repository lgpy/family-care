import contextlib
import io
import threading
import unittest
from http.server import BaseHTTPRequestHandler, ThreadingHTTPServer
from urllib.parse import parse_qs, urlsplit

import verify_setup


KEY = "sb_publishable_" + ("x" * 32)
PROBE_PATH = "/rest/v1/" + verify_setup.SCHEMA_PROBE_TABLE


class FakeFetcher:
    def __init__(self, schema_failures=(), auth_status=200, jwks_status=200, powersync_status=200, network_error=False):
        self.schema_failures = set(schema_failures)
        self.auth_status = auth_status
        self.jwks_status = jwks_status
        self.powersync_status = powersync_status
        self.network_error = network_error
        self.calls = []

    def __call__(self, url, headers, timeout):
        self.calls.append((url, dict(headers), timeout))
        if self.network_error:
            return verify_setup.FetchResult(status=None, error="URLError")
        if url.endswith("/auth/v1/health"):
            return verify_setup.FetchResult(status=self.auth_status, body="{}")
        if url.split("?", 1)[0].endswith(PROBE_PATH):
            schema = headers["Accept-Profile"]
            if schema in self.schema_failures:
                return verify_setup.FetchResult(status=406, body='{"code":"PGRST106"}')
            return verify_setup.FetchResult(status=404, body='{"code":"PGRST205"}')
        if url.endswith("/auth/v1/.well-known/jwks.json"):
            return verify_setup.FetchResult(status=self.jwks_status, body='{"keys":[]}')
        if url.endswith("/probes/liveness"):
            return verify_setup.FetchResult(status=self.powersync_status, body="{}")
        return verify_setup.FetchResult(status=404, body="{}")


class VerifySetupTests(unittest.TestCase):
    def test_url_rules_allow_only_local_plain_http(self):
        self.assertEqual(verify_setup.normalize_url("http://10.0.2.2:8000/"), "http://10.0.2.2:8000")
        with self.assertRaises(ValueError):
            verify_setup.normalize_url("http://example.com")
        with self.assertRaises(ValueError):
            verify_setup.normalize_url("https://user:password@example.com")

    def test_key_rules_reject_secrets_and_require_publishable_format(self):
        with self.assertRaises(ValueError):
            verify_setup.validate_publishable_key("sb_secret_" + ("x" * 32))
        with self.assertRaises(ValueError):
            verify_setup.validate_publishable_key("not-a-public-key")
        self.assertEqual(verify_setup.validate_publishable_key(KEY), KEY)

    def test_all_requested_probes_pass_without_printing_key(self):
        fetcher = FakeFetcher()
        checks = verify_setup.run_checks("https://example.supabase.co", KEY, "https://example.powersync.test", fetcher=fetcher)
        self.assertTrue(all(check.status == "PASS" for check in checks), checks)
        report = verify_setup.format_report("https://example.supabase.co", "https://example.powersync.test", checks)
        self.assertNotIn(KEY, report)
        self.assertIn("liveness only", report)
        schema_calls = [call for call in fetcher.calls if call[0].split("?", 1)[0].endswith(PROBE_PATH)]
        self.assertEqual({call[1]["Accept-Profile"] for call in schema_calls}, set(verify_setup.SCHEMAS))
        self.assertFalse(any(call[0].endswith("/rest/v1/") for call in fetcher.calls))
        self.assertTrue(any(call[0].endswith("/auth/v1/.well-known/jwks.json") for call in fetcher.calls))
        self.assertTrue(any(call[0].endswith("/probes/liveness") for call in fetcher.calls))

    def test_missing_schema_is_a_failure_with_actionable_code(self):
        fetcher = FakeFetcher(schema_failures=("meds",))
        checks = verify_setup.run_checks("https://example.supabase.co", KEY, None, fetcher=fetcher)
        meds = next(check for check in checks if check.name.endswith("meds"))
        self.assertEqual(meds.status, "FAIL")
        self.assertIn("PGRST106", meds.detail)

    def test_jwks_failure_is_not_a_pass(self):
        fetcher = FakeFetcher(jwks_status=500)
        checks = verify_setup.run_checks("https://example.supabase.co", KEY, None, fetcher=fetcher)
        jwks = next(check for check in checks if check.name == "Supabase JWKS reachability")
        self.assertEqual(jwks.status, "FAIL")
        self.assertIn("HTTP 500", jwks.detail)

    def test_powersync_404_is_not_reachability(self):
        fetcher = FakeFetcher(powersync_status=404)
        checks = verify_setup.run_checks(
            "https://example.supabase.co", KEY, "https://example.powersync.test", fetcher=fetcher,
        )
        liveness = next(check for check in checks if check.name == "PowerSync liveness")
        self.assertEqual(liveness.status, "FAIL")
        self.assertIn("HTTP 404", liveness.detail)

    def test_network_failure_is_not_a_pass(self):
        fetcher = FakeFetcher(network_error=True)
        checks = verify_setup.run_checks("https://example.supabase.co", KEY, None, fetcher=fetcher)
        self.assertTrue(all(check.status == "FAIL" for check in checks), checks)

    def test_real_http_probe_uses_get_and_keeps_key_out_of_report(self):
        expected_key = KEY
        seen = []

        class Handler(BaseHTTPRequestHandler):
            def do_GET(self):
                seen.append((self.command, self.path, self.headers.get("apikey"), self.headers.get("Accept-Profile")))
                if self.path == "/redirect":
                    self.send_response(302)
                    self.send_header("Location", "/redirected")
                    self.end_headers()
                    return
                path = self.path.split("?", 1)[0]
                if path == "/auth/v1/health":
                    status = 200 if self.headers.get("apikey") == expected_key else 401
                    body = "{}"
                elif path == PROBE_PATH:
                    status = 404
                    body = '{"code":"PGRST205"}'
                elif path in ("/auth/v1/.well-known/jwks.json", "/probes/liveness"):
                    status = 200
                    body = "{}"
                else:
                    status = 404
                    body = "{}"
                self.send_response(status)
                self.send_header("Content-Type", "application/json")
                self.end_headers()
                self.wfile.write(body.encode())

            def log_message(self, format, *args):
                pass

        server = ThreadingHTTPServer(("127.0.0.1", 0), Handler)
        thread = threading.Thread(target=server.serve_forever, daemon=True)
        thread.start()
        base = "http://127.0.0.1:{}".format(server.server_port)
        output = io.StringIO()
        try:
            with contextlib.redirect_stdout(output):
                result = verify_setup.main([
                    "--supabase-url", base,
                    "--publishable-key", expected_key,
                    "--powersync-url", base,
                ])
            redirect_result = verify_setup.fetch_url(base + "/redirect", {"apikey": expected_key}, 2)
        finally:
            server.shutdown()
            server.server_close()
            thread.join(timeout=2)
        self.assertEqual(result, 0, output.getvalue())
        self.assertNotIn(expected_key, output.getvalue())
        self.assertNotIn("familycare://", output.getvalue())
        self.assertTrue(all(method == "GET" for method, _, _, _ in seen))
        self.assertEqual({profile for _, path, _, profile in seen if path.split("?", 1)[0] == PROBE_PATH}, set(verify_setup.SCHEMAS))
        self.assertFalse(any(path == "/rest/v1/" for _, path, _, _ in seen))
        self.assertEqual(sum(1 for _, path, _, _ in seen if path == "/probes/liveness"), 1)
        self.assertEqual(redirect_result.status, 302)
        self.assertFalse(any(path == "/redirected" for _, path, _, _ in seen))
        self.assertTrue(all(key is None for _, path, key, _ in seen if path in ("/auth/v1/.well-known/jwks.json", "/probes/liveness")))

    def test_connection_link_contains_only_public_configuration(self):
        link = verify_setup.build_connection_link(
            "https://example.supabase.co",
            KEY,
            "https://example.powersync.test",
            "1234.apps.googleusercontent.com",
        )
        parsed = urlsplit(link)
        values = parse_qs(parsed.query)
        self.assertEqual(parsed.scheme, "familycare")
        self.assertEqual(parsed.netloc, "connect")
        self.assertEqual(set(values), {"supabase_url", "supabase_key", "powersync_url", "google_client_id"})
        self.assertEqual(values["supabase_key"], [KEY])
        self.assertNotIn("password", parsed.query.lower())
        self.assertNotIn("secret", parsed.query.lower())

    def test_connection_link_output_is_explicit_and_suppressed_on_failure(self):
        output = io.StringIO()
        with contextlib.redirect_stdout(output):
            result = verify_setup.main([
                "--supabase-url", "https://example.supabase.co",
                "--publishable-key", KEY,
                "--powersync-url", "https://example.powersync.test",
                "--print-connection-link",
            ], fetcher=FakeFetcher())
        self.assertEqual(result, 0, output.getvalue())
        self.assertIn("familycare://connect?", output.getvalue())
        self.assertIn(KEY, output.getvalue())  # Explicit opt-in displays the public key.

        failed_output = io.StringIO()
        with contextlib.redirect_stdout(failed_output):
            failed_result = verify_setup.main([
                "--supabase-url", "https://example.supabase.co",
                "--publishable-key", KEY,
                "--powersync-url", "https://example.powersync.test",
                "--print-connection-link",
            ], fetcher=FakeFetcher(auth_status=401))
        self.assertEqual(failed_result, 1)
        self.assertNotIn("familycare://connect?", failed_output.getvalue())
        self.assertIn("not generated", failed_output.getvalue())

    def test_google_client_id_validation(self):
        self.assertIsNone(verify_setup.validate_google_client_id(""))
        self.assertEqual(
            verify_setup.validate_google_client_id("1234.apps.googleusercontent.com"),
            "1234.apps.googleusercontent.com",
        )
        with self.assertRaises(ValueError):
            verify_setup.validate_google_client_id("not-a-google-client")


if __name__ == "__main__":
    unittest.main()
