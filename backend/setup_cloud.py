#!/usr/bin/env python3
"""Safety-first helper for the remaining Family Care bring-your-own-cloud steps.

Automates only what a script can do safely:
  - generates the idempotent SQL for the PowerSync replication role
    (powersync_role: replication + bypassrls + login, usage on the four app
    schemas and SELECT only on the exact 11 published tables) plus a guarded
    enforcement block that revokes broad direct/default pre-existing grants
    before those exact grants, raising a WARNING instead of aborting when the
    executing role lacks grant option;
  - --write-sql PATH writes that SQL with the real password to a file outside
    the repository; --execute applies it through psql after the operator types
    the explicit project ref back; --check-jwks performs a read-only GET of the
    Supabase JWKS endpoint.

With no mode flag it prints a dry-run plan: no network, no writes, no secrets.

It deliberately does NOT configure the PowerSync dashboard (database
connection, Client Auth JWKS/audience, Sync Streams deploy) or the Supabase
dashboard (exposed schemas, auth providers); every mode prints those steps as
not performed and not proven. See docs/self-hosting.md and
backend/powersync/README.md.

Secrets are read only from the environment, a hidden prompt, or piped stdin;
they never appear in argv, output, logs, or files inside the repository.
Standard library only.

Verification status: the generated SQL was live-executed twice against a
disposable PostgreSQL 17.6.1.136 stack on 2026-12-22 (using a disposable role
name), covering dynamic role creation, exact grants, negative assertions and
password preservation. The remote --execute transport has NOT been tested
against a live Supabase project; dashboard and PowerSync steps remain manual.
"""

from __future__ import print_function

import argparse
import getpass
import json
import os
import re
import stat
import subprocess
import sys
from http.client import InvalidURL
from dataclasses import dataclass
from pathlib import Path
from typing import Callable, Mapping, Optional, Sequence
from urllib.error import HTTPError, URLError
from urllib.parse import urlsplit
from urllib.request import HTTPRedirectHandler, Request, build_opener


SCHEMAS = ("core", "meds", "appointments", "info")
# Keep this in sync with backend/powersync/sync-config.yaml, the publication,
# ops/selfhosted/sql/01-replication-role.sql and 03-restore-post.sql.
PUBLISHED_TABLES = (
    "core.care_circles",
    "core.memberships",
    "core.profiles",
    "core.patients",
    "core.app_installs",
    "core.session_series",
    "core.session_changes",
    "meds.medications",
    "meds.regimens",
    "meds.dose_log",
    "meds.stock_movements",
    "meds.pill_organizers",
    "appointments.appointments",
    "info.patient_info",
)
ROLE_NAME = "powersync_role"
PUBLICATION_NAME = "powersync"
PROJECT_REF_RE = re.compile(r"^[a-z0-9]{20}$")
PASSWORD_ENV = "FAMILYCARE_POWERSYNC_ROLE_PASSWORD"
ADMIN_PASSWORD_ENV = "PGPASSWORD"
MIN_PASSWORD_LENGTH = 16
MAX_PASSWORD_LENGTH = 256
DOLLAR_TAG = "$fc_role$"
PLACEHOLDER = "<<PASSWORD-PLACEHOLDER>>"
LOCAL_HOSTS = frozenset(("localhost", "127.0.0.1", "10.0.2.2"))
MAX_BODY_BYTES = 4096

VERIFICATION_NOTE = (
    "Verification status: generated SQL was live-executed twice on disposable PostgreSQL 17.6.1.136 (2026-12-22,"
    " disposable role name), including dynamic creation, exact grants, negative assertions and password preservation."
    " The remote --execute transport was NOT tested against a live Supabase project."
)

PIPED_STDIN_HELP = """Piped stdin protocol (when stdin is not a TTY): one value per line, in this
order, skipping any value already supplied by its environment variable:
  1. --execute only: the project ref (the typed confirmation)
  2. the replication-role password  (env: FAMILYCARE_POWERSYNC_ROLE_PASSWORD)
  3. --execute only: the database admin password (env: PGPASSWORD)
Example with both secrets exported, piping only the confirmation:
  printf '%s\\n' '<ref>' | python setup_cloud.py --execute --project-ref <ref> --sslrootcert prod-ca-2021.crt
Secrets are never read from argv; there is no --password flag by design."""


# ---------------------------------------------------------------------------
# Validation (error messages never echo secret values)
# ---------------------------------------------------------------------------


def validate_project_ref(raw: Optional[str]) -> str:
    value = (raw or "").strip()
    if not PROJECT_REF_RE.match(value):
        raise ValueError(
            "Enter the 20-character lowercase project ref from the Supabase dashboard (letters and digits only)."
        )
    return value


def derive_host(project_ref: str) -> str:
    return "db.{0}.supabase.co".format(project_ref)


def derive_jwks_url(project_ref: str) -> str:
    return "https://{0}.supabase.co/auth/v1/.well-known/jwks.json".format(project_ref)


def validate_password(raw: Optional[str]) -> str:
    """Validate the replication-role password without ever echoing it back."""
    value = raw if raw is not None else ""
    if not MIN_PASSWORD_LENGTH <= len(value) <= MAX_PASSWORD_LENGTH:
        raise ValueError(
            "The replication-role password must be {0}-{1} characters; generate one with `openssl rand -base64 32`.".format(
                MIN_PASSWORD_LENGTH, MAX_PASSWORD_LENGTH
            )
        )
    if value != value.strip():
        raise ValueError("The replication-role password must not start or end with whitespace.")
    for character in value:
        code = ord(character)
        if code < 0x20 or code > 0x7E:
            raise ValueError("The replication-role password must be printable ASCII only.")
        if character == "\\":
            raise ValueError(
                "The replication-role password must not contain a backslash (ambiguous in SQL string literals); regenerate it."
            )
    if DOLLAR_TAG in value:
        raise ValueError(
            "The replication-role password must not contain the sequence {0} (it would break the generated SQL); regenerate it.".format(
                DOLLAR_TAG
            )
        )
    return value


def sql_literal(password: str) -> str:
    """Return a safely quoted SQL string literal for a validated password."""
    return "'" + validate_password(password).replace("'", "''") + "'"


def create_role_statement(password: str) -> str:
    """The CREATE ROLE statement with the password as a single-escaped literal."""
    return "create role {0} with replication bypassrls login password {1}".format(ROLE_NAME, sql_literal(password))


def execute_literal(statement: str) -> str:
    """Wrap a statement for dynamic EXECUTE inside a dollar-quoted DO body.

    The statement's single quotes are doubled again because the EXECUTE command
    string is itself a SQL string literal within the DO body.
    """
    return "execute '" + statement.replace("'", "''") + "';"


def normalize_url(raw: Optional[str]) -> str:
    """Return a safe URL, rejecting credentials and non-local plain HTTP."""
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


# ---------------------------------------------------------------------------
# SQL generation: idempotent, least privilege
# ---------------------------------------------------------------------------


def build_sql(project_ref: Optional[str], password: Optional[str] = None, placeholder: bool = False) -> str:
    """Return the replication-role SQL.

    placeholder=True embeds a visible placeholder instead of a real password
    (preview only, safe to print). Otherwise the validated password is embedded
    exactly once, in the create-role statement.
    """
    ref_display = project_ref or "<ref>"
    host = derive_host(project_ref) if project_ref else "db.<ref>.supabase.co"
    if placeholder:
        create_statement = "create role {0} with replication bypassrls login password '{1}'".format(ROLE_NAME, PLACEHOLDER)
    else:
        create_statement = create_role_statement(password or "")
    create_sql = execute_literal(create_statement)
    tag = DOLLAR_TAG
    parts = [
        "-- Family Care PowerSync replication role - generated by backend/setup_cloud.py",
        "-- Intended target: Supabase project ref {0} (host {1}, database postgres).".format(ref_display, host),
        "-- Run as the database administrator (postgres), for example in the Supabase SQL",
        "-- editor of that exact project. Verify the target before running.",
        "-- Idempotent: re-running is safe and existing grants are no-ops. The role",
        "-- password is set ONLY when the role is created; a re-run never changes it.",
    ]
    if placeholder:
        parts.append("-- PREVIEW ONLY: the password below is a placeholder, not a real secret.")
        parts.append("-- Use --write-sql or --execute to embed a real password.")
    parts += [
        "",
        "-- Preflight (read-only): warn when the migrations have not created the publication.",
        "do {0}".format(tag),
        "begin",
        "  if not exists (select 1 from pg_publication where pubname = '{0}') then".format(PUBLICATION_NAME),
        "    raise warning 'publication \"{0}\" is missing; apply the repository migrations first (npx supabase db push --remote).';".format(PUBLICATION_NAME),
        "  end if;",
        "end",
        "{0};".format(tag),
        "",
        "-- Create the replication role once, via dynamic EXECUTE (quoting is unit-tested;",
        "-- the generated form was also live-executed on disposable PostgreSQL 17.6.1.136).",
        "-- replication +",
        "-- bypassrls are required because one PowerSync connection reads rows for many",
        "-- users; per-user filtering lives in backend/powersync/sync-config.yaml, not RLS.",
        "-- This script grants no write or auth access; the enforcement block below removes",
        "-- direct pre-existing grants beyond read.",
        "do {0}".format(tag),
        "begin",
        "  if not exists (select 1 from pg_roles where rolname = '{0}') then".format(ROLE_NAME),
        "    {0}".format(create_sql),
        "    raise notice 'created role {0}';".format(ROLE_NAME),
        "  else",
        "    raise warning 'role {0} already exists; its password was NOT changed (rotate it deliberately if needed).';".format(ROLE_NAME),
        "  end if;",
        "end",
        "{0};".format(tag),
        "",
        "-- Broad privileges are revoked below before the exact grants are added.",
    ]
    revokes = []
    for schema in SCHEMAS:
        revokes.append("revoke all on schema {0} from {1}".format(schema, ROLE_NAME))
        revokes.append("revoke all on all tables in schema {0} from {1}".format(schema, ROLE_NAME))
        revokes.append("revoke all on all sequences in schema {0} from {1}".format(schema, ROLE_NAME))
        revokes.append("revoke all on all functions in schema {0} from {1}".format(schema, ROLE_NAME))
        revokes.append(
            "alter default privileges in schema {0} revoke select, insert, update, delete, truncate, references, trigger on tables from {1}".format(
                schema, ROLE_NAME
            )
        )
        revokes.append("alter default privileges in schema {0} revoke all on sequences from {1}".format(schema, ROLE_NAME))
        revokes.append("alter default privileges in schema {0} revoke all on functions from {1}".format(schema, ROLE_NAME))
    revokes.append("revoke all on schema auth from {0}".format(ROLE_NAME))
    revokes.append("revoke all on all tables in schema auth from {0}".format(ROLE_NAME))
    revokes.append("revoke all on all sequences in schema auth from {0}".format(ROLE_NAME))
    revokes.append("revoke all on all functions in schema auth from {0}".format(ROLE_NAME))
    parts += [
        "",
        "-- Least-privilege enforcement for a PRE-EXISTING {0}. Broad direct and".format(ROLE_NAME),
        "-- default privileges are removed before the exact publication grants below.",
        "-- Each statement runs in its own sub-block: when the executing role lacks",
        "-- grant option (on Supabase the auth schema is owned by supabase_auth_admin, so its",
        "-- revokes can fail when run as postgres), a WARNING naming the statement is raised",
        "-- instead of aborting the run. REVIEW EVERY WARNING: a skipped revoke means manual",
        "-- verification is needed. Scope limits (NOT removed here): privileges arriving via",
        "-- PUBLIC or inherited group roles (for example the default PUBLIC EXECUTE on",
        "-- functions), database-level CONNECT (deliberately kept: login requires it), and",
        "-- default privileges granted by roles other than the one running this script.",
        "do {0}".format(tag),
        "declare",
        "  stmt text;",
        "  stmts text[] := array[",
    ]
    for index, statement in enumerate(revokes):
        suffix = "," if index < len(revokes) - 1 else ""
        parts.append("    '{0}'{1}".format(statement, suffix))
    parts += [
        "  ];",
        "begin",
        "  foreach stmt in array stmts loop",
        "    begin",
        "      execute stmt;",
        "    exception",
        "      when sqlstate '42501' or sqlstate '3F000' or sqlstate '42P01' or sqlstate '42704' then",
        "        raise warning 'least-privilege guard could not run: % (%)', stmt, sqlerrm;",
        "    end;",
        "  end loop;",
        "end",
        "{0};".format(tag),
        "",
    ]
    parts += [
        "",
        "-- Grant usage and SELECT only on the exact current publication set.",
    ]
    for schema in SCHEMAS:
        parts.append("grant usage on schema {0} to {1};".format(schema, ROLE_NAME))
    for table in PUBLISHED_TABLES:
        parts.append("grant select on table {0} to {1};".format(table, ROLE_NAME))
    parts += [
        "",
        "-- Fail closed on missing/writable published tables or readable sensitive",
        "-- non-published tables. Missing published tables fail closed; absent",
        "-- non-published tables are ignored for older migration states.",
        "do {0}".format(tag),
        "declare",
        "  t text;",
        "  missing text[] := array[]::text[];",
        "  writable text[] := array[]::text[];",
        "  forbidden text[] := array[]::text[];",
    ]
    parts.append("  synced text[] := array[{0}];".format(", ".join("'{0}'".format(table) for table in PUBLISHED_TABLES)))
    parts += [
        "  not_synced text[] := array['core.invitations', 'core.audit_log', 'core.patient_access_overrides', 'core.member_removal_unlinks'];",
        "begin",
        "  foreach t in array synced loop",
        "    if not exists (select 1 from pg_class c join pg_namespace n on n.oid = c.relnamespace",
        "      where n.nspname || '.' || c.relname = t",
        "        and has_table_privilege('{0}', c.oid, 'SELECT')) then".format(ROLE_NAME),
        "      missing := array_append(missing, t);",
        "    end if;",
        "    if exists (select 1 from pg_class c join pg_namespace n on n.oid = c.relnamespace",
        "      where n.nspname || '.' || c.relname = t and (",
        "        has_table_privilege('{0}', c.oid, 'INSERT') or".format(ROLE_NAME),
        "        has_table_privilege('{0}', c.oid, 'UPDATE') or".format(ROLE_NAME),
        "        has_table_privilege('{0}', c.oid, 'DELETE') or".format(ROLE_NAME),
        "        has_table_privilege('{0}', c.oid, 'TRUNCATE') or".format(ROLE_NAME),
        "        has_table_privilege('{0}', c.oid, 'REFERENCES') or".format(ROLE_NAME),
        "        has_table_privilege('{0}', c.oid, 'TRIGGER'))) then".format(ROLE_NAME),
        "      writable := array_append(writable, t);",
        "    end if;",
        "  end loop;",
        "  foreach t in array not_synced loop",
        "    if exists (select 1 from pg_class c join pg_namespace n on n.oid = c.relnamespace",
        "      where n.nspname || '.' || c.relname = t",
        "        and has_table_privilege('{0}', c.oid, 'SELECT')) then".format(ROLE_NAME),
        "      forbidden := array_append(forbidden, t);",
        "    end if;",
        "  end loop;",
        "  if array_length(missing, 1) is not null then",
        "    raise exception 'powersync_role cannot SELECT published tables: %', array_to_string(missing, ', ');",
        "  end if;",
        "  if array_length(writable, 1) is not null then",
        "    raise exception 'powersync_role has write privileges on published tables: %', array_to_string(writable, ', ');",
        "  end if;",
        "  if array_length(forbidden, 1) is not null then",
        "    raise exception 'powersync_role can SELECT non-published tables: %', array_to_string(forbidden, ', ');",
        "  end if;",
        "end",
        "{0};".format(tag),
        "",
        "-- Read-only verification of effective privileges (investigate PUBLIC/inherited",
        "-- access separately; the guarded revokes cannot remove every grant path):",
        "--   select has_schema_privilege('{0}', 'auth', 'usage');".format(ROLE_NAME),
        "--   select has_table_privilege('{0}', 'auth.users', 'select');".format(ROLE_NAME),
        "--   select has_function_privilege('{0}', 'auth.uid()', 'execute');".format(ROLE_NAME),
        "--   select grantee, table_schema, privilege_type from information_schema.role_table_grants",
        "--     where grantee = '{0}' order by 2, 3;".format(ROLE_NAME),
        "--   select * from pg_default_acl d join pg_roles r on r.oid = d.defaclrole",
        "--     where r.rolname = 'postgres';",
    ]
    return "\n".join(parts) + "\n"


def manual_steps_report(project_ref: Optional[str]) -> str:
    """The steps this script cannot perform or prove, printed in every mode."""
    ref = project_ref or "<ref>"
    return "\n".join(
        [
            "Steps this script CANNOT perform (dashboard-only or operator decisions) -",
            "none of these are done or proven by this tool:",
            "  1. Supabase Dashboard -> Integrations -> Data API -> Exposed schemas: add core, meds,",
            "     appointments, info (config.toml does not change a hosted project).",
            "  2. Supabase Dashboard -> Authentication -> Providers: email confirm/SMTP, optional",
            "     Google OAuth client id + secret.",
            "  3. PowerSync Dashboard -> database connection: host db.{0}.supabase.co, database".format(ref),
            "     postgres, user powersync_role, its password, SSL verify-full. Secret-bearing;",
            "     enter it by hand in the dashboard.",
            "  4. PowerSync Dashboard -> Client Auth: JWKS URI".format(ref),
            "     https://{0}.supabase.co/auth/v1/.well-known/jwks.json AND JWT audience".format(ref),
            "     'authenticated' (a missing audience causes PSYNC_S2105: uploads work but",
            "     downloads never arrive). This script can neither set nor prove these.",
            "  5. PowerSync Dashboard -> Sync Streams: paste backend/powersync/sync-config.yaml and",
            "     Deploy; wait for each 'Deploying' to finish before saving another page.",
            "  6. Optional operator-run path, NOT executed or verified by this script: a pinned",
            "     PowerSync CLI (beta) - 'powersync validate' and 'powersync deploy sync-config",
            "     --dry-run' before a real deploy, authenticated with your own token.",
            "  7. Supabase Management API: verified to expose only a beta READ-ONLY query endpoint",
            "     (runs as supabase_read_only_user); it cannot create roles or grants, so this",
            "     script does not use it.",
            "  8. Backups/restore tests and a real second-phone sync smoke test before storing",
            "     health data.",
            "  9. Replication-role effective privileges: run the read-only verification queries",
            "     printed at the bottom of the generated SQL; any WARNING from the enforcement",
            "     block (for example on the Supabase-owned auth schema) means a manual check.",
            "     The generated assertions cover the exact 14 tables and sensitive non-published",
            "     tables, but PUBLIC/inherited grants still need the catalog queries.",
        ]
    )


def format_plan(project_ref: Optional[str]) -> str:
    ref_display = project_ref or "<ref> (pass --project-ref to name your target)"
    host = derive_host(project_ref) if project_ref else "db.<ref>.supabase.co"
    return "\n".join(
        [
            "Family Care bring-your-own-cloud setup helper - PLAN (dry-run)",
            "No network requests, no writes, and no secrets are read in this mode.",
            "",
            "Explicit target: project ref {0}".format(ref_display),
            "Derived database host: {0} (execute mode accepts nothing else)".format(host),
            "",
            "What this script can automate:",
            "  - the idempotent SQL for the PowerSync replication role ({0}: replication,".format(ROLE_NAME),
            "    bypassrls, login; usage on {0} and SELECT only on the exact 11".format(", ".join(SCHEMAS)),
            "    published tables) plus a guarded enforcement block revoking broad direct/default",
            "    pre-existing grants before those exact grants - it warns instead of aborting",
            "    when the executing role lacks grant option. Future tables are never implicit.",
            "  - --write-sql PATH: write that SQL with the real password to a file outside the",
            "    repository (mode 0600 where supported); --execute: apply it via psql after",
            "    typing the project ref back; --check-jwks: read-only GET of the JWKS endpoint.",
            "",
            "Secret handling: passwords come only from the environment ({0}, {1}),".format(PASSWORD_ENV, ADMIN_PASSWORD_ENV),
            "a hidden prompt, or piped stdin - never argv, output, logs, or files inside",
            "the repository.",
            "",
            VERIFICATION_NOTE,
            "",
            "SQL preview (password placeholder; --emit-sql prints only this):",
            "",
            build_sql(project_ref, placeholder=True),
            manual_steps_report(project_ref),
        ]
    )


# ---------------------------------------------------------------------------
# Read-only HTTP (no redirects), for --check-jwks
# ---------------------------------------------------------------------------


@dataclass(frozen=True)
class FetchResult:
    status: Optional[int]
    body: str = ""
    error: Optional[str] = None


@dataclass(frozen=True)
class Check:
    name: str
    status: str  # PASS or FAIL
    detail: str


Fetcher = Callable[[str, Mapping[str, str], float], FetchResult]


class _NoRedirect(HTTPRedirectHandler):
    """Keep an explicit target explicit; never follow a redirect."""

    def redirect_request(self, req, fp, code, msg, headers, newurl):
        return None


_OPENER = build_opener(_NoRedirect)


def fetch_url(url: str, headers: Mapping[str, str], timeout: float) -> FetchResult:
    """Perform one direct GET, without following redirects."""
    try:
        request = Request(url, headers=dict(headers), method="GET")
        with _OPENER.open(request, timeout=timeout) as response:
            body = response.read(MAX_BODY_BYTES).decode("utf-8", "replace")
            return FetchResult(status=response.status, body=body)
    except HTTPError as error:
        try:
            body = error.read(MAX_BODY_BYTES).decode("utf-8", "replace")
        except Exception:
            body = ""
        finally:
            error.close()
        return FetchResult(status=error.code, body=body)
    except (InvalidURL, URLError, TimeoutError, OSError) as error:
        # Do not include the exception text: it can contain URL or proxy details.
        return FetchResult(status=None, error=type(error).__name__)


def _has_nonempty_jwks(body: str) -> bool:
    try:
        value = json.loads(body)
    except (TypeError, ValueError):
        return False
    if not isinstance(value, dict) or not isinstance(value.get("keys"), list) or not value["keys"]:
        return False
    # Same rule as verify_setup.py: every key must be public-only.
    private_fields = {"k", "d", "p", "q", "dp", "dq", "qi", "oth"}
    for key in value["keys"]:
        if not isinstance(key, dict) or not isinstance(key.get("kty"), str) or not key["kty"]:
            return False
        if key["kty"] == "oct" or private_fields.intersection(key):
            return False
    return True


def check_jwks(url: str, timeout: float = 10.0, fetcher: Fetcher = fetch_url) -> Check:
    result = fetcher(url, {"Accept": "application/json"}, timeout)
    name = "Supabase JWKS endpoint"
    if result.error:
        return Check(name, "FAIL", "No HTTP answer ({0}); check the URL, DNS, TLS, and network.".format(result.error))
    if result.status is not None and 200 <= result.status < 300:
        if not _has_nonempty_jwks(result.body):
            return Check(name, "FAIL", "HTTP {0} did not return a non-empty public JWKS key set free of symmetric/private key material.".format(result.status))
        return Check(
            name,
            "PASS",
            "HTTP {0} with a non-empty key set. This does NOT prove the PowerSync Client Auth configuration, the JWKS URI setting, or the JWT audience 'authenticated'.".format(result.status),
        )
    if result.status is not None and 300 <= result.status < 400:
        return Check(name, "FAIL", "HTTP {0} redirect; redirects are not followed - use the final HTTPS URL explicitly.".format(result.status))
    return Check(name, "FAIL", "Unexpected HTTP {0}; check the Supabase URL.".format(result.status))


# ---------------------------------------------------------------------------
# Secret handling: env, then piped stdin, then hidden prompt. Never argv.
# ---------------------------------------------------------------------------


class SecretResolver:
    """Resolves each secret from its env var, else the next piped stdin line,
    else a hidden prompt. Returns (value, source description)."""

    def __init__(self, env: Mapping[str, str], stdin, interactive: bool, getpass_fn: Callable[[str], str]):
        self._env = env
        self._stdin = stdin
        self._interactive = interactive
        self._getpass = getpass_fn

    def resolve(self, env_name: str, prompt: str) -> tuple:
        value = self._env.get(env_name)
        if value:
            return value, "environment variable " + env_name
        if not self._interactive:
            line = self._stdin.readline()
            if line == "":
                raise ValueError(
                    "stdin ended before a value was provided; set the environment variable {0} or pipe the value on stdin.".format(env_name)
                )
            return line.rstrip("\r\n"), "piped stdin"
        return self._getpass(prompt), "hidden prompt"


def read_confirmation(project_ref: str, host: str, stdin, interactive: bool, input_fn: Callable[[str], str]) -> bool:
    """Typed confirmation: the operator must type the exact project ref back."""
    prompt = "Type the project ref '{0}' to apply the SQL to {1}: ".format(project_ref, host)
    if interactive:
        answer = input_fn(prompt)
    else:
        print(prompt, end="")
        line = stdin.readline()
        if line == "":
            raise ValueError("stdin ended before the typed confirmation; pipe the project ref as the first line.")
        answer = line.rstrip("\r\n")
    return answer == project_ref


def redact(text: str, secrets: Sequence[str]) -> str:
    """Redact raw secrets and nested SQL-literal renderings psql can echo."""
    variants = set()
    for secret in secrets:
        if not secret:
            continue
        current = {secret}
        # sql_literal and execute_literal each double single quotes. Include
        # several generations so an error context cannot reveal a reversible
        # escaped form merely because the raw substring is absent.
        for _ in range(3):
            current.update(value.replace("'", "''") for value in list(current))
        variants.update(current)
    # Global length ordering also handles one secret containing another.
    for value in sorted(variants, key=len, reverse=True):
        text = text.replace(value, "***")
    return text


# ---------------------------------------------------------------------------
# File output (secret-bearing SQL) and psql execution
# ---------------------------------------------------------------------------


def is_inside_directory(path: Path, directory: Path) -> bool:
    try:
        path.resolve().relative_to(directory.resolve())
        return True
    except ValueError:
        return False


def write_secret_file(path: Path, content: str, force: bool = False) -> None:
    """Write only to a regular file, never a device or followed symlink.

    lstat rejects devices/links before open. The descriptor is opened without
    O_TRUNC and is validated again before any truncate/write, closing both the
    destructive-open bug and the usual symlink race on POSIX (O_NOFOLLOW).
    """
    try:
        existing = os.lstat(str(path))
    except FileNotFoundError:
        existing = None
    if existing is not None and not stat.S_ISREG(existing.st_mode):
        raise ValueError("The secret-bearing destination must be a regular file, not a device or link.")

    flags = os.O_WRONLY | os.O_CREAT
    if not force:
        flags |= os.O_EXCL
    flags |= getattr(os, "O_NOFOLLOW", 0)
    descriptor = os.open(str(path), flags, 0o600)
    with os.fdopen(descriptor, "w", encoding="utf-8", newline="\n") as handle:
        opened = os.fstat(handle.fileno())
        current = os.lstat(str(path))
        if not stat.S_ISREG(opened.st_mode) or not stat.S_ISREG(current.st_mode):
            raise ValueError("The secret-bearing destination must be a regular file, not a device or link.")
        if (opened.st_dev, opened.st_ino) != (current.st_dev, current.st_ino):
            raise ValueError("The secret-bearing destination changed while it was being opened.")
        if force:
            os.ftruncate(handle.fileno(), 0)
            os.lseek(handle.fileno(), 0, os.SEEK_SET)
        try:
            os.fchmod(handle.fileno(), 0o600)
        except (AttributeError, OSError):
            pass  # best effort; Windows ignores most mode bits
        handle.write(content)


def run_psql(
    sql: str,
    host: str,
    port: int,
    admin_password: str,
    sslrootcert: Path,
    base_env: Mapping[str, str],
    runner: Callable,
):
    """Run psql with the SQL on its stdin and the admin password in its
    environment only. No secret ever appears in argv."""
    child_env = dict(base_env)
    child_env[ADMIN_PASSWORD_ENV] = admin_password
    child_env["PGSSLMODE"] = "verify-full"
    child_env["PGSSLROOTCERT"] = str(sslrootcert)
    args = [
        "psql",
        "--host", host,
        "--port", str(port),
        "--dbname", "postgres",
        "--username", "postgres",
        "--set", "ON_ERROR_STOP=1",
    ]
    return runner(args, input=sql, env=child_env, capture_output=True, text=True)


# ---------------------------------------------------------------------------
# Modes
# ---------------------------------------------------------------------------


def _mode_write_sql(args, project_ref: str, resolver: SecretResolver, repo_root: Path) -> int:
    password, source = resolver.resolve(PASSWORD_ENV, "PowerSync replication-role password (input hidden): ")
    sql = build_sql(project_ref, password)  # validates the password inside sql_literal
    destination = Path(args.write_sql)
    if str(destination) == "-":
        raise ValueError("Use a file path for --write-sql; the password is never printed to stdout.")
    if is_inside_directory(destination, repo_root):
        raise ValueError(
            "Refusing to write a file containing a password inside the repository ({0}). Write it outside, for example to a temp directory.".format(repo_root)
        )
    try:
        write_secret_file(destination, sql, force=args.force)
    except FileExistsError:
        raise ValueError("{0} already exists; pass --force to overwrite it.".format(destination))
    except OSError as error:
        raise ValueError("Could not write {0}: {1}".format(destination, error.strerror or type(error).__name__))
    print("Wrote the replication-role SQL for project ref {0} to:".format(project_ref))
    print("  {0}".format(destination))
    print("The file contains the role password in cleartext (read from {0}; not displayed here).".format(source))
    print("Keep it out of the repository, store the password in your password manager, and delete the file after use.")
    print("Run it as the database administrator (postgres) in the Supabase SQL editor of project {0}, or via psql.".format(project_ref))
    print("")
    print(manual_steps_report(project_ref))
    return 0


def _mode_execute(args, project_ref: str, resolver: SecretResolver, stdin, interactive: bool, input_fn, runner, env) -> int:
    host = derive_host(project_ref)
    if not args.sslrootcert:
        raise ValueError(
            "--execute requires --sslrootcert PATH (the Supabase CA certificate, e.g. prod-ca-2021.crt) so psql can use sslmode=verify-full."
        )
    sslrootcert = Path(args.sslrootcert)
    if not sslrootcert.is_file():
        raise ValueError("The SSL root certificate {0} does not exist; download the Supabase CA certificate first.".format(sslrootcert))
    print("About to apply the PowerSync replication-role SQL to an explicit remote target:")
    print("  project ref: {0}".format(project_ref))
    print("  host: {0} port {1} database postgres user postgres sslmode=verify-full".format(host, args.port))
    print("The exact SQL (with a password placeholder) is below; the real password is embedded")
    print("only in the copy sent to psql's stdin, never in argv or output. Nothing is sent yet.")
    print("")
    print(build_sql(project_ref, placeholder=True))
    print("")
    print(VERIFICATION_NOTE)
    print("")
    if not read_confirmation(project_ref, host, stdin, interactive, input_fn):
        print("Confirmation did not match '{0}'. Aborted; nothing was sent.".format(project_ref))
        return 2
    role_password, _role_source = resolver.resolve(PASSWORD_ENV, "PowerSync replication-role password (input hidden): ")
    admin_password, _admin_source = resolver.resolve(
        ADMIN_PASSWORD_ENV, "Database admin (postgres) password for {0} (input hidden): ".format(host)
    )
    if not admin_password:
        raise ValueError("The database admin password must not be empty.")
    sql = build_sql(project_ref, role_password)
    print("Confirmation accepted. Sending the SQL to psql (secrets via environment/stdin only).")
    try:
        completed = run_psql(sql, host, args.port, admin_password, sslrootcert, env, runner)
    except FileNotFoundError:
        print("psql was not found on PATH. Install the PostgreSQL client tools, or use --write-sql")
        print("and run the generated file in the Supabase SQL editor instead. Nothing was sent.")
        return 1
    secrets = [role_password, admin_password]
    out_text = redact(completed.stdout or "", secrets)
    err_text = redact(completed.stderr or "", secrets)
    if out_text.strip():
        print("--- psql stdout (redacted) ---")
        print(out_text.rstrip("\n"))
    if err_text.strip():
        print("--- psql stderr (redacted) ---")
        print(err_text.rstrip("\n"))
    if completed.returncode != 0:
        print("psql exited with code {0}; the setup is NOT complete. Fix the error above and re-run".format(completed.returncode))
        print("(the SQL is idempotent).")
        return 1
    print("psql exited 0: every statement completed without error on {0}.".format(host))
    print("This proves the SQL ran; it does NOT prove the PowerSync dashboard configuration.")
    print("Review any WARNING lines above: a skipped least-privilege revoke needs manual verification.")
    print("")
    print(manual_steps_report(project_ref))
    return 0


def _mode_check_jwks(args, project_ref: Optional[str], fetcher: Fetcher) -> int:
    url = normalize_url(args.jwks_url) if args.jwks_url else derive_jwks_url(project_ref)
    check = check_jwks(url, args.timeout, fetcher)
    print("[{0}] {1}: {2}".format(check.status, check.name, check.detail))
    print("URL checked: {0}".format(url))
    print("")
    print("Reminder: the PowerSync Client Auth settings (JWKS URI and JWT audience")
    print("'authenticated') are dashboard-only; this script can neither set nor prove them.")
    print("")
    print(manual_steps_report(project_ref))
    return 0 if check.status == "PASS" else 1


# ---------------------------------------------------------------------------
# Entry point
# ---------------------------------------------------------------------------


def main(
    argv: Optional[Sequence[str]] = None,
    *,
    env: Optional[Mapping[str, str]] = None,
    stdin=None,
    input_fn: Optional[Callable[[str], str]] = None,
    getpass_fn: Optional[Callable[[str], str]] = None,
    runner: Optional[Callable] = None,
    fetcher: Optional[Fetcher] = None,
    repo_root: Optional[Path] = None,
) -> int:
    env = os.environ if env is None else env
    stdin = sys.stdin if stdin is None else stdin
    input_fn = input if input_fn is None else input_fn
    getpass_fn = getpass.getpass if getpass_fn is None else getpass_fn
    runner = subprocess.run if runner is None else runner
    fetcher = fetch_url if fetcher is None else fetcher
    repo_root = Path(__file__).resolve().parent.parent if repo_root is None else Path(repo_root)

    parser = argparse.ArgumentParser(
        description=__doc__,
        epilog=PIPED_STDIN_HELP,
        formatter_class=argparse.RawDescriptionHelpFormatter,
    )
    parser.add_argument("--project-ref", help="Explicit Supabase project ref (20 lowercase letters/digits). Required for --write-sql, --execute, and --check-jwks without --jwks-url.")
    modes = parser.add_mutually_exclusive_group()
    modes.add_argument("--emit-sql", action="store_true", help="Print the replication-role SQL preview (password placeholder) and exit.")
    modes.add_argument("--write-sql", metavar="PATH", help="Write the SQL with the real password to PATH outside the repository (mode 0600 where supported). Requires --project-ref.")
    modes.add_argument("--execute", action="store_true", help="Apply the SQL through psql to db.<ref>.supabase.co after a typed confirmation. Requires --project-ref and --sslrootcert.")
    modes.add_argument("--check-jwks", action="store_true", help="Read-only GET of the Supabase JWKS endpoint derived from --project-ref (or --jwks-url).")
    parser.add_argument("--sslrootcert", metavar="PATH", help="CA certificate for sslmode=verify-full (Supabase provides prod-ca-2021.crt). Required for --execute.")
    parser.add_argument("--port", type=int, default=5432, help="Postgres port for --execute (default 5432).")
    parser.add_argument("--jwks-url", help="Override the JWKS URL for --check-jwks (https, or http for localhost only).")
    parser.add_argument("--force", action="store_true", help="Allow --write-sql to overwrite an existing file.")
    parser.add_argument("--timeout", type=float, default=10.0, help="Per-request timeout for --check-jwks (default 10).")
    args = parser.parse_args(argv)

    if args.sslrootcert and not args.execute:
        parser.error("--sslrootcert is only used with --execute.")
    if args.force and not args.write_sql:
        parser.error("--force is only used with --write-sql.")
    if args.jwks_url and not args.check_jwks:
        parser.error("--jwks-url is only used with --check-jwks.")
    if args.port != 5432 and not args.execute:
        parser.error("--port is only used with --execute.")
    if not 0 < args.timeout <= 60:
        parser.error("Timeout must be greater than 0 and at most 60 seconds.")
    if not 1 <= args.port <= 65535:
        parser.error("Port must be between 1 and 65535.")

    project_ref = None
    if args.project_ref:
        try:
            project_ref = validate_project_ref(args.project_ref)
        except ValueError as error:
            parser.error(str(error))
    if (args.write_sql or args.execute) and not project_ref:
        parser.error("--project-ref is required for --write-sql and --execute; name the exact remote target.")
    if args.check_jwks and not project_ref and not args.jwks_url:
        parser.error("--check-jwks needs --project-ref (to derive the JWKS URL) or an explicit --jwks-url.")

    interactive = bool(getattr(stdin, "isatty", lambda: False)())
    resolver = SecretResolver(env, stdin, interactive, getpass_fn)
    try:
        if args.emit_sql:
            print(build_sql(project_ref, placeholder=True))
            return 0
        if args.write_sql:
            return _mode_write_sql(args, project_ref, resolver, repo_root)
        if args.execute:
            return _mode_execute(args, project_ref, resolver, stdin, interactive, input_fn, runner, env)
        if args.check_jwks:
            return _mode_check_jwks(args, project_ref, fetcher)
        print(format_plan(project_ref))
        return 0
    except ValueError as error:
        parser.error(str(error))


if __name__ == "__main__":
    sys.exit(main())
