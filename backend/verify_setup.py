#!/usr/bin/env python3
"""Read-only checks for a Family Care bring-your-own-cloud setup.

This tool deliberately has no deploy, link, migration, or database-write mode.
It sends GET requests only to the explicit URLs supplied by the operator. The
publishable key is sent as Supabase's ``apikey`` header and is never logged or
stored. The explicit ``--print-connection-link`` option displays that public
key in a generated link after all requested probes pass. Checks cover Auth,
all four PostgREST schemas (using a deliberately absent table, never the
admin-only root OpenAPI route), JWKS reachability, and PowerSync liveness. A
successful probe is not proof that PowerSync replication, JWT audience/key
alignment, RLS, Sync Streams, or an end-to-end sync round-trip works; the
report lists those manual checks separately.
"""

from __future__ import print_function

import argparse
import json
import os
import re
import sys
from http.client import InvalidURL
from dataclasses import dataclass
from typing import Callable, Mapping, Optional, Sequence
from urllib.error import HTTPError, URLError
from urllib.parse import urlencode, urlsplit
from urllib.request import HTTPRedirectHandler, Request, build_opener


SCHEMAS = ("core", "meds", "appointments", "info")
SCHEMA_PROBE_TABLE = "__familycare_schema_probe__"
LOCAL_HOSTS = frozenset(("localhost", "127.0.0.1", "10.0.2.2"))
PUBLISHABLE_PREFIX = "sb_publishable_"
MAX_BODY_BYTES = 4096


@dataclass(frozen=True)
class FetchResult:
    status: Optional[int]
    body: str = ""
    error: Optional[str] = None


@dataclass(frozen=True)
class Check:
    name: str
    status: str  # PASS or FAIL; manual limitations are printed separately.
    detail: str


Fetcher = Callable[[str, Mapping[str, str], float], FetchResult]


def normalize_url(raw: Optional[str]) -> str:
    """Return a safe base URL, rejecting credentials and non-local plain HTTP."""
    value = (raw or "").strip().rstrip("/")
    if not value or any(character.isspace() for character in value):
        raise ValueError("Enter a complete URL without spaces.")
    parsed = urlsplit(value)
    scheme = parsed.scheme.lower()
    host = (parsed.hostname or "").lower()
    if scheme not in ("https", "http") or not host:
        raise ValueError("Enter an absolute http(s) URL with a host.")
    if parsed.username or parsed.password or parsed.query or parsed.fragment:
        raise ValueError("The URL must not contain credentials, a query, or a fragment.")
    try:
        port = parsed.port
    except ValueError:
        raise ValueError("Enter a valid TCP port between 1 and 65535.")
    if port is not None and not 1 <= port <= 65535:
        raise ValueError("Enter a valid TCP port between 1 and 65535.")
    if scheme == "http" and host not in LOCAL_HOSTS:
        raise ValueError("Plain HTTP is allowed only for localhost, 127.0.0.1, or 10.0.2.2.")
    return value


def validate_publishable_key(raw: Optional[str]) -> str:
    """Accept the current public-key format and reject obvious secret keys."""
    value = (raw or "").strip()
    if len(value) < 20 or any(character.isspace() for character in value):
        raise ValueError("Enter the Supabase publishable key, without spaces.")
    if value.startswith("sb_secret_"):
        raise ValueError("Use the publishable key, never a Supabase secret key.")
    if not value.startswith(PUBLISHABLE_PREFIX):
        raise ValueError("Expected a publishable key beginning with sb_publishable_.")
    return value


class _NoRedirect(HTTPRedirectHandler):
    """Keep an explicit target explicit; never forward its key to a redirect."""

    def redirect_request(self, req, fp, code, msg, headers, newurl):
        return None


_OPENER = build_opener(_NoRedirect)


def fetch_url(url: str, headers: Mapping[str, str], timeout: float) -> FetchResult:
    """Perform one direct GET, without following redirects or returning headers."""
    try:
        request = Request(url, headers=dict(headers), method="GET")
        with _OPENER.open(request, timeout=timeout) as response:
            body = response.read(MAX_BODY_BYTES).decode("utf-8", "replace")
            return FetchResult(status=response.status, body=body)
    except HTTPError as error:
        # An HTTP error is still a response from the requested host. Read only a
        # small body so a PGRST error code can be classified without dumping it.
        try:
            body = error.read(MAX_BODY_BYTES).decode("utf-8", "replace")
        except Exception:
            body = ""
        finally:
            error.close()
        return FetchResult(status=error.code, body=body)
    except (InvalidURL, URLError, TimeoutError, OSError) as error:
        # Do not include the exception text: it can contain a URL or proxy
        # details. The caller only needs to know that the probe did not answer.
        return FetchResult(status=None, error=type(error).__name__)


def _error_code(body: str) -> Optional[str]:
    match = re.search(r"PGRST[0-9]+", body)
    return match.group(0) if match else None


def _json_value(body: str):
    try:
        return json.loads(body)
    except (TypeError, ValueError, json.JSONDecodeError):
        return None


def _object_string(value, key: str) -> Optional[str]:
    if not isinstance(value, dict):
        return None
    item = value.get(key)
    return item if isinstance(item, str) else None


def _is_gotrue_health(body: str) -> bool:
    value = _json_value(body)
    return _object_string(value, "name") == "GoTrue" and bool(_object_string(value, "version"))


def _has_nonempty_jwks(body: str) -> bool:
    value = _json_value(body)
    if not isinstance(value, dict) or not isinstance(value.get("keys"), list) or not value["keys"]:
        return False
    private_fields = {"k", "d", "p", "q", "dp", "dq", "qi", "oth"}
    for key in value["keys"]:
        if not isinstance(key, dict) or not isinstance(key.get("kty"), str) or not key["kty"]:
            return False
        if key["kty"] == "oct" or private_fields.intersection(key):
            return False
    return True


def _has_powersync_probe_state(body: str) -> bool:
    value = _json_value(body)
    if not isinstance(value, dict) or not isinstance(value.get("started"), bool):
        return False
    return isinstance(value.get("touched_at"), str) and bool(value["touched_at"])


def _is_empty_json_array(body: str) -> bool:
    value = _json_value(body)
    return isinstance(value, list) and not value


def _network_failure(name: str, result: FetchResult) -> Check:
    return Check(name, "FAIL", "No HTTP answer ({}); check the URL, DNS, TLS, and network.".format(result.error or "network error"))


def run_checks(
    supabase_url: str,
    publishable_key: str,
    powersync_url: Optional[str],
    timeout: float = 10.0,
    fetcher: Fetcher = fetch_url,
) -> Sequence[Check]:
    """Run the requested read-only probes and return their individual results."""
    checks = []
    auth = fetcher(
        supabase_url + "/auth/v1/health",
        {"apikey": publishable_key, "Accept": "application/json"},
        timeout,
    )
    if auth.error:
        checks.append(_network_failure("Supabase Auth health", auth))
    elif auth.status is not None and 200 <= auth.status < 300:
        if _is_gotrue_health(auth.body):
            checks.append(Check("Supabase Auth health", "PASS", "GoTrue answered with its named/versioned health payload; gateway key enforcement is not proven by this endpoint."))
        else:
            checks.append(Check("Supabase Auth health", "FAIL", "HTTP {} did not return the expected GoTrue health payload.".format(auth.status)))
    elif auth.status in (401, 403):
        checks.append(Check("Supabase Auth health", "FAIL", "Supabase rejected the publishable key (HTTP {}).".format(auth.status)))
    else:
        checks.append(Check("Supabase Auth health", "FAIL", "Unexpected HTTP {}; check the Supabase URL and key.".format(auth.status)))

    for schema in SCHEMAS:
        name = "PostgREST schema " + schema
        result = fetcher(
            supabase_url + "/rest/v1/" + SCHEMA_PROBE_TABLE + "?select=id&limit=0",
            {
                "apikey": publishable_key,
                "Accept": "application/json",
                "Accept-Profile": schema,
            },
            timeout,
        )
        if result.error:
            checks.append(_network_failure(name, result))
            continue
        code = _error_code(result.body)
        if result.status == 406 and code == "PGRST106":
            checks.append(Check(name, "FAIL", "PGRST106: expose this schema under Data API → Exposed schemas."))
        elif result.status == 404 and code == "PGRST205":
            checks.append(Check(name, "PASS", "The deliberately absent probe table returned PGRST205 after the schema was accepted; no table rows were read."))
        elif result.status is not None and 200 <= result.status < 300:
            if _is_empty_json_array(result.body):
                checks.append(Check(name, "PASS", "The schema exposure probe returned the expected empty JSON array; no table rows were read."))
            else:
                checks.append(Check(name, "FAIL", "HTTP {} did not return the expected empty PostgREST array.".format(result.status)))
        else:
            checks.append(Check(name, "FAIL", "Could not confirm exposure (HTTP {}, {}); verify Data API → Exposed schemas manually.".format(result.status, code or "no PostgREST error code")))

    jwks = fetcher(
        supabase_url + "/auth/v1/.well-known/jwks.json",
        {"Accept": "application/json"},
        timeout,
    )
    if jwks.error:
        checks.append(_network_failure("Supabase JWKS reachability", jwks))
    elif jwks.status is not None and 200 <= jwks.status < 300:
        if _has_nonempty_jwks(jwks.body):
            checks.append(Check("Supabase JWKS reachability", "PASS", "The JWKS endpoint returned non-empty public keys without symmetric/private key material; this does not prove PowerSync audience or key alignment."))
        else:
            checks.append(Check("Supabase JWKS reachability", "FAIL", "HTTP {} did not return a non-empty public JWKS key set free of symmetric/private key material.".format(jwks.status)))
    elif jwks.status is not None and 300 <= jwks.status < 400:
        checks.append(Check("Supabase JWKS reachability", "FAIL", "HTTP {} redirect; use the final HTTPS URL explicitly (redirects are not followed).".format(jwks.status)))
    else:
        checks.append(Check("Supabase JWKS reachability", "FAIL", "Could not confirm JWKS reachability (HTTP {}); check the Supabase URL and Auth service.".format(jwks.status)))

    if powersync_url:
        result = fetcher(powersync_url + "/probes/liveness", {"Accept": "application/json"}, timeout)
        if result.error:
            checks.append(_network_failure("PowerSync liveness", result))
        elif result.status is not None and 200 <= result.status < 300:
            if _has_powersync_probe_state(result.body):
                checks.append(Check("PowerSync liveness", "PASS", "The liveness endpoint returned HTTP {} and its probe-state JSON. This proves liveness only, not sync configuration, JWT audience, or replication.".format(result.status)))
            else:
                checks.append(Check("PowerSync liveness", "FAIL", "HTTP {} did not return the expected PowerSync probe-state JSON.".format(result.status)))
        elif result.status is not None and 300 <= result.status < 400:
            checks.append(Check("PowerSync liveness", "FAIL", "HTTP {} redirect; use the final HTTPS instance URL explicitly (redirects are not followed).".format(result.status)))
        else:
            checks.append(Check("PowerSync liveness", "FAIL", "The liveness endpoint answered HTTP {}; check the instance URL and service health.".format(result.status)))
    return checks


def validate_google_client_id(raw: Optional[str]) -> Optional[str]:
    value = (raw or "").strip()
    if not value:
        return None
    if any(character.isspace() for character in value) or not value.endswith(".apps.googleusercontent.com"):
        raise ValueError("Enter a Google client ID ending in .apps.googleusercontent.com, or leave it empty.")
    return value


def build_connection_link(
    supabase_url: str,
    publishable_key: str,
    powersync_url: str,
    google_client_id: Optional[str] = None,
) -> str:
    """Build the public, prefill-only payload; never include credentials."""
    values = [
        ("supabase_url", supabase_url),
        ("supabase_key", publishable_key),
        ("powersync_url", powersync_url),
    ]
    if google_client_id:
        values.append(("google_client_id", google_client_id))
    return "familycare://connect?" + urlencode(values)


def format_report(supabase_url: str, powersync_url: Optional[str], checks: Sequence[Check]) -> str:
    """Format a report without including the publishable key or response bodies."""
    lines = [
        "Family Care setup verification — read-only GET probes only",
        "Supabase target: " + supabase_url,
        "Publishable key: supplied (not displayed in this report)",
        "PowerSync target: " + (powersync_url or "not supplied; reachability not checked"),
        "",
    ]
    for check in checks:
        lines.append("[{}] {}: {}".format(check.status, check.name, check.detail))
    failures = sum(1 for check in checks if check.status == "FAIL")
    lines.extend(
        [
            "",
            "Result: {} check(s) failed.".format(failures),
            "This is not a complete setup certification. It does not prove RLS, the replication role/publication, PowerSync JWT audience or JWKS/key alignment, deployed Sync Streams, or an authenticated sync round-trip.",
            "Still verify manually: effective/inherited replication-role privileges; PowerSync database connection, Client Auth (JWKS/key alignment and audience authenticated), Sync Streams deployment and Health; email/provider settings; backups; and a sign-in/write/read smoke test on a second phone.",
        ]
    )
    return "\n".join(lines)


def main(argv: Optional[Sequence[str]] = None, fetcher: Fetcher = fetch_url) -> int:
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--supabase-url", default=os.environ.get("FAMILYCARE_SUPABASE_URL"), help="Explicit Supabase project URL (or FAMILYCARE_SUPABASE_URL).")
    parser.add_argument("--publishable-key", default=os.environ.get("FAMILYCARE_SUPABASE_PUBLISHABLE_KEY"), help="Publishable key (or FAMILYCARE_SUPABASE_PUBLISHABLE_KEY); never a secret key.")
    parser.add_argument("--powersync-url", default=os.environ.get("FAMILYCARE_POWERSYNC_URL"), help="Optional PowerSync instance URL for a reachability-only probe.")
    parser.add_argument("--google-client-id", default=os.environ.get("FAMILYCARE_GOOGLE_CLIENT_ID"), help="Optional public Google web client ID for the generated link.")
    parser.add_argument("--print-connection-link", action="store_true", help="After all requested probes pass, print a prefill-only familycare://connect link (displays the public key).")
    parser.add_argument("--timeout", type=float, default=10.0, help="Per-request timeout in seconds (default: 10).")
    args = parser.parse_args(argv)
    try:
        supabase_url = normalize_url(args.supabase_url)
        publishable_key = validate_publishable_key(args.publishable_key)
        powersync_url = normalize_url(args.powersync_url) if args.powersync_url else None
        google_client_id = validate_google_client_id(args.google_client_id)
        if args.print_connection_link and powersync_url is None:
            raise ValueError("--print-connection-link requires --powersync-url.")
        if not 0 < args.timeout <= 60:
            raise ValueError("Timeout must be greater than 0 and at most 60 seconds.")
    except ValueError as error:
        parser.error(str(error))
    checks = run_checks(supabase_url, publishable_key, powersync_url, args.timeout, fetcher)
    failures = any(check.status == "FAIL" for check in checks)
    print(format_report(supabase_url, powersync_url, checks))
    if args.print_connection_link:
        if failures:
            print("\nConnection link not generated: fix the failed checks first.")
        else:
            print("\nExplicit connection link (public identifiers only; the publishable key is visible):")
            print(build_connection_link(supabase_url, publishable_key, powersync_url, google_client_id))
    return 1 if failures else 0


if __name__ == "__main__":
    sys.exit(main())
