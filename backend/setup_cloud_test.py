import contextlib
import io
import os
import stat
import subprocess
import sys
import tempfile
import threading
import unittest
from unittest import mock
from http.server import BaseHTTPRequestHandler, ThreadingHTTPServer
from pathlib import Path

import setup_cloud


REF = "abcdefghijklmnopqrst"  # 20 lowercase alphanumeric characters
HOST = "db." + REF + ".supabase.co"
ROLE_PW = "RolePw-" + "x" * 40
ADMIN_PW = "AdminPw-" + "y" * 40
KEY_ENV = setup_cloud.PASSWORD_ENV
JWKS_BODY = '{"keys":[{"kty":"EC","kid":"test"}]}'


def boom(*args, **kwargs):
    raise AssertionError("this callable must not be called")


class FakeStdin:
    def __init__(self, lines=(), interactive=False):
        self._lines = [line if line.endswith("\n") else line + "\n" for line in lines]
        self._interactive = interactive
        self.read_count = 0

    def isatty(self):
        return self._interactive

    def readline(self):
        self.read_count += 1
        if not self._lines:
            return ""
        return self._lines.pop(0)


class FakeRunner:
    def __init__(self, returncode=0, stdout="", stderr="", error=None):
        self.returncode = returncode
        self.stdout = stdout
        self.stderr = stderr
        self.error = error
        self.calls = []

    def __call__(self, args, input=None, env=None, capture_output=False, text=False):
        self.calls.append({"args": list(args), "input": input, "env": dict(env or {})})
        if self.error is not None:
            raise self.error
        return subprocess.CompletedProcess(args, self.returncode, self.stdout, self.stderr)


class FakeFetcher:
    def __init__(self, status=200, error=None, body=JWKS_BODY):
        self.status = status
        self.error = error
        self.body = body
        self.calls = []

    def __call__(self, url, headers, timeout):
        self.calls.append((url, dict(headers), timeout))
        return setup_cloud.FetchResult(status=self.status, error=self.error, body=self.body)


def fake_getpass_sequence(*values):
    prompts = []

    def getpass(prompt):
        prompts.append(prompt)
        if not values:
            raise AssertionError("getpass called more often than expected")
        return values[len(prompts) - 1]

    getpass.prompts = prompts
    return getpass


def run_main(argv, **kwargs):
    output = io.StringIO()
    with contextlib.redirect_stdout(output):
        result = setup_cloud.main(argv, **kwargs)
    return result, output.getvalue()


class ValidateRefTests(unittest.TestCase):
    def test_accepts_twenty_char_lowercase_alnum(self):
        self.assertEqual(setup_cloud.validate_project_ref(REF), REF)
        self.assertEqual(setup_cloud.validate_project_ref("  " + REF + "  "), REF)

    def test_rejects_malformed_refs(self):
        for bad in ("", "short", REF.upper(), REF + "x", "abc def", "ab" + "-" + "c" * 17, None):
            with self.assertRaises(ValueError):
                setup_cloud.validate_project_ref(bad)

    def test_derived_host_and_jwks_url(self):
        self.assertEqual(setup_cloud.derive_host(REF), HOST)
        self.assertEqual(
            setup_cloud.derive_jwks_url(REF),
            "https://" + REF + ".supabase.co/auth/v1/.well-known/jwks.json",
        )


class ValidatePasswordTests(unittest.TestCase):
    def test_accepts_generated_style_password(self):
        self.assertEqual(setup_cloud.validate_password(ROLE_PW), ROLE_PW)

    def test_rejects_short_long_and_whitespace_padded(self):
        with self.assertRaises(ValueError):
            setup_cloud.validate_password("short")
        with self.assertRaises(ValueError):
            setup_cloud.validate_password("x" * 300)
        with self.assertRaises(ValueError):
            setup_cloud.validate_password(" " + ROLE_PW)
        with self.assertRaises(ValueError):
            setup_cloud.validate_password(ROLE_PW + "\t")

    def test_rejects_backslash_control_non_ascii_and_dollar_tag(self):
        for bad in (ROLE_PW + "\\", ROLE_PW + "\n", ROLE_PW + "é", ROLE_PW + setup_cloud.DOLLAR_TAG):
            with self.assertRaises(ValueError):
                setup_cloud.validate_password(bad)

    def test_error_messages_never_echo_the_password(self):
        secret = "Sup3rSecretValue!"
        for bad in ("short", " " + secret, secret + "\\", secret + setup_cloud.DOLLAR_TAG):
            with self.assertRaises(ValueError) as ctx:
                setup_cloud.validate_password(bad)
            self.assertNotIn(secret, str(ctx.exception))
            self.assertNotIn(bad.strip(), str(ctx.exception))

    def test_sql_literal_escapes_single_quotes(self):
        password = "ab'cd" + "e" * 20
        self.assertEqual(setup_cloud.sql_literal(password), "'ab''cd" + "e" * 20 + "'")


class BuildSqlTests(unittest.TestCase):
    def test_idempotent_structure_and_exact_grants(self):
        sql = setup_cloud.build_sql(REF, ROLE_PW)
        self.assertIn("if not exists (select 1 from pg_roles where rolname = 'powersync_role')", sql)
        self.assertIn("if not exists (select 1 from pg_publication where pubname = 'powersync')", sql)
        self.assertNotIn("grant select on all tables", sql)
        self.assertNotIn("alter default privileges in schema core grant select", sql)
        for schema in setup_cloud.SCHEMAS:
            self.assertIn("grant usage on schema {0} to powersync_role;".format(schema), sql)
            self.assertIn("revoke all on schema {0} from powersync_role".format(schema), sql)
            self.assertIn("revoke all on all tables in schema {0} from powersync_role".format(schema), sql)
        for table in setup_cloud.PUBLISHED_TABLES:
            self.assertEqual(sql.count("grant select on table {0} to powersync_role;".format(table)), 1)
        self.assertEqual(sql.count("grant select on table "), len(setup_cloud.PUBLISHED_TABLES))
        # Broad revokes must precede every exact grant, otherwise they would
        # either leave excess access behind or remove the grants just added.
        self.assertLess(sql.index("revoke all on all tables in schema core"), sql.index("grant select on table core.care_circles"))
        for table in ("core.invitations", "core.audit_log", "core.patient_access_overrides", "core.member_removal_unlinks"):
            self.assertIn(table, sql)
        for removed in ("core.push_devices", "meds.escalations", "meds.stock_alerts"):
            self.assertNotIn(removed, sql)
        self.assertIn("raise exception 'powersync_role can SELECT non-published tables:", sql)

    def test_least_privilege_no_write_grants_and_no_auth_grants(self):
        sql = setup_cloud.build_sql(REF, ROLE_PW)
        lowered = sql.lower()
        for forbidden in ("grant insert", "grant update", "grant delete", "grant all", "grant execute", "grant trigger"):
            self.assertNotIn(forbidden, lowered)
        for line in sql.splitlines():
            if line.startswith("grant"):
                self.assertTrue(" select " in line or " usage " in line, line)
                self.assertNotIn("auth", line.lower(), line)
        # Auth access is excluded by construction and documented as a manual check.
        self.assertIn("has_schema_privilege('powersync_role', 'auth', 'usage')", sql)
        self.assertIn("has_table_privilege('powersync_role', 'auth.users', 'select')", sql)

    def test_password_appears_exactly_once_and_only_at_creation(self):
        sql = setup_cloud.build_sql(REF, ROLE_PW)
        self.assertEqual(sql.count(ROLE_PW), 1)
        create_line = next(line for line in sql.splitlines() if "create role" in line)
        self.assertIn(ROLE_PW, create_line)
        self.assertIn("with replication bypassrls login password", create_line)
        self.assertIn("execute '", create_line)  # dynamic EXECUTE form

    def test_header_names_the_explicit_target(self):
        sql = setup_cloud.build_sql(REF, ROLE_PW)
        header = "\n".join(sql.splitlines()[:6])
        self.assertIn(REF, header)
        self.assertIn(HOST, header)

    def test_placeholder_mode_embeds_no_real_password(self):
        sql = setup_cloud.build_sql(REF, ROLE_PW, placeholder=True)
        self.assertIn(setup_cloud.PLACEHOLDER, sql)
        self.assertIn("PREVIEW ONLY", sql)
        self.assertNotIn(ROLE_PW, sql)
        self.assertNotIn(setup_cloud.sql_literal(ROLE_PW), sql)

    def test_quoted_password_is_escaped_in_sql(self):
        password = "ab'cd" + "e" * 20
        sql = setup_cloud.build_sql(REF, password)
        statement = setup_cloud.create_role_statement(password)
        self.assertIn("'ab''cd" + "e" * 20 + "'", statement)  # single-escaped literal
        wrapped = setup_cloud.execute_literal(statement)
        self.assertIn(wrapped, sql)
        # One level of unescaping restores the inner CREATE ROLE statement.
        inner = wrapped[len("execute '"):-2]
        self.assertEqual(inner.replace("''", "'"), statement)


class DynamicExecuteFormTests(unittest.TestCase):
    def test_create_role_uses_dynamic_execute_inside_the_guard(self):
        sql = setup_cloud.build_sql(REF, ROLE_PW)
        self.assertIn("if not exists (select 1 from pg_roles where rolname = 'powersync_role')", sql)
        self.assertIn("execute 'create role powersync_role with replication bypassrls login password", sql)

    def test_execute_literal_double_escaping_round_trip(self):
        statement = "create role x with password 'a''b'"
        wrapped = setup_cloud.execute_literal(statement)
        self.assertEqual(wrapped, "execute 'create role x with password ''a''''b''';")
        inner = wrapped[len("execute '"):-2]
        self.assertEqual(inner.replace("''", "'"), statement)

    def test_verification_status_is_labeled_honestly(self):
        self.assertIn("live-executed twice", setup_cloud.VERIFICATION_NOTE)
        self.assertIn("remote --execute transport was NOT tested", setup_cloud.VERIFICATION_NOTE)
        result, output = run_main(["--project-ref", REF], env={}, stdin=FakeStdin([]))
        self.assertEqual(result, 0)
        self.assertIn("live-executed twice", output)
        self.assertIn("remote --execute transport was NOT tested", output)


class PreExistingOverPrivilegedRoleTests(unittest.TestCase):
    """SQL-text tests for the scenario where powersync_role already exists with
    excess direct grants - the case the enforcement block exists for."""

    def test_enforcement_revokes_each_excess_privilege_category(self):
        sql = setup_cloud.build_sql(REF, ROLE_PW)
        expected = [
            "revoke all on schema auth from powersync_role",
            "revoke all on all tables in schema auth from powersync_role",
            "revoke all on all sequences in schema auth from powersync_role",
            "revoke all on all functions in schema auth from powersync_role",
        ]
        for schema in setup_cloud.SCHEMAS:
            expected += [
                "revoke all on schema {0} from powersync_role".format(schema),
                "revoke all on all tables in schema {0} from powersync_role".format(schema),
                "revoke all on all sequences in schema {0} from powersync_role".format(schema),
                "revoke all on all functions in schema {0} from powersync_role".format(schema),
                "alter default privileges in schema {0} revoke select, insert, update, delete, truncate, references, trigger on tables from powersync_role".format(schema),
                "alter default privileges in schema {0} revoke all on sequences from powersync_role".format(schema),
                "alter default privileges in schema {0} revoke all on functions from powersync_role".format(schema),
            ]
        for statement in expected:
            self.assertIn("'{0}'".format(statement), sql)  # each runs via dynamic EXECUTE

    def test_each_revoke_runs_in_its_own_guarded_subblock(self):
        sql = setup_cloud.build_sql(REF, ROLE_PW)
        self.assertIn("foreach stmt in array stmts loop", sql)
        self.assertIn("execute stmt;", sql)
        self.assertIn(
            "when sqlstate '42501' or sqlstate '3F000' or sqlstate '42P01' or sqlstate '42704' then", sql
        )
        self.assertIn("raise warning 'least-privilege guard could not run: % (%)', stmt, sqlerrm;", sql)
        array_start = sql.index("stmts text[] := array[")
        array_end = sql.index("];", array_start)
        self.assertIn("revoke all on schema auth from powersync_role", sql[array_start:array_end])

    def test_enforcement_then_restores_only_required_privileges(self):
        sql = setup_cloud.build_sql(REF, ROLE_PW)
        lowered = sql.lower()
        # Broad revokes intentionally include SELECT/USAGE; exact grants are
        # emitted afterward, so the final state is still readable but narrow.
        self.assertIn("revoke all on all tables in schema core", lowered)
        self.assertIn("revoke select, insert", lowered)
        self.assertLess(sql.index("revoke all on schema core"), sql.index("grant usage on schema core"))
        # Database-level CONNECT is deliberately kept for login.
        self.assertNotIn("on database", lowered)
        for table in setup_cloud.PUBLISHED_TABLES:
            grant = "grant select on table {0} to powersync_role;".format(table)
            self.assertIn(grant, sql)
            self.assertLess(sql.index("revoke all on all tables in schema " + table.split(".")[0]), sql.index(grant))
        self.assertNotIn("alter default privileges in schema core grant select", lowered)

    def test_claims_are_scoped_to_what_the_guards_guarantee(self):
        sql = setup_cloud.build_sql(REF, ROLE_PW)
        self.assertIn("PUBLIC or inherited group roles", sql)
        self.assertIn("REVIEW EVERY WARNING", sql)
        self.assertIn("supabase_auth_admin", sql)
        self.assertNotIn("by construction", sql)
        # Read-only verification queries are provided for the manual checks.
        self.assertIn("has_schema_privilege('powersync_role', 'auth', 'usage')", sql)
        self.assertIn("has_table_privilege('powersync_role', 'auth.users', 'select')", sql)
        self.assertIn("has_function_privilege('powersync_role', 'auth.uid()', 'execute')", sql)
        self.assertIn("information_schema.role_table_grants", sql)
        self.assertIn("pg_default_acl", sql)


class SecretResolverTests(unittest.TestCase):
    def test_env_var_wins_over_prompt_and_stdin(self):
        resolver = setup_cloud.SecretResolver({KEY_ENV: ROLE_PW}, FakeStdin(["ignored"]), False, boom)
        value, source = resolver.resolve(KEY_ENV, "prompt: ")
        self.assertEqual(value, ROLE_PW)
        self.assertIn(KEY_ENV, source)

    def test_piped_stdin_line_when_not_interactive(self):
        stdin = FakeStdin([ROLE_PW])
        resolver = setup_cloud.SecretResolver({}, stdin, False, boom)
        value, source = resolver.resolve(KEY_ENV, "prompt: ")
        self.assertEqual(value, ROLE_PW)
        self.assertEqual(source, "piped stdin")
        self.assertEqual(stdin.read_count, 1)

    def test_hidden_prompt_when_interactive(self):
        getpass_fn = fake_getpass_sequence(ROLE_PW)
        resolver = setup_cloud.SecretResolver({}, FakeStdin([], interactive=True), True, getpass_fn)
        value, source = resolver.resolve(KEY_ENV, "prompt: ")
        self.assertEqual(value, ROLE_PW)
        self.assertEqual(source, "hidden prompt")
        self.assertEqual(getpass_fn.prompts, ["prompt: "])

    def test_exhausted_stdin_raises_without_echoing(self):
        resolver = setup_cloud.SecretResolver({}, FakeStdin([]), False, boom)
        with self.assertRaises(ValueError) as ctx:
            resolver.resolve(KEY_ENV, "prompt: ")
        self.assertIn(KEY_ENV, str(ctx.exception))


class WriteSqlModeTests(unittest.TestCase):
    def setUp(self):
        self.temp = tempfile.TemporaryDirectory()
        self.addCleanup(self.temp.cleanup)
        self.root = Path(self.temp.name)
        self.repo = self.root / "repo"
        self.repo.mkdir()
        self.out = self.root / "out" / "powersync_role.sql"
        self.out.parent.mkdir()

    def test_writes_file_with_password_and_never_prints_it(self):
        result, output = run_main(
            ["--write-sql", str(self.out), "--project-ref", REF],
            env={KEY_ENV: ROLE_PW},
            stdin=FakeStdin([]),
            getpass_fn=boom,
            repo_root=self.repo,
        )
        self.assertEqual(result, 0, output)
        content = self.out.read_text(encoding="utf-8")
        self.assertEqual(content.count(ROLE_PW), 1)
        self.assertIn("execute 'create role powersync_role", content)
        self.assertNotIn(ROLE_PW, output)
        self.assertIn("CANNOT perform", output)
        self.assertIn("cleartext", output)
        self.assertIn(REF, output)

    @unittest.skipIf(os.name == "nt", "Windows ignores most mode bits")
    def test_file_permissions_are_owner_only(self):
        run_main(
            ["--write-sql", str(self.out), "--project-ref", REF],
            env={KEY_ENV: ROLE_PW},
            stdin=FakeStdin([]),
            repo_root=self.repo,
        )
        mode = stat.S_IMODE(os.stat(str(self.out)).st_mode)
        self.assertEqual(mode, 0o600)

    def test_refuses_to_write_inside_the_repository(self):
        inside = self.repo / "backend" / "powersync_role.sql"
        inside.parent.mkdir()
        with self.assertRaises(SystemExit) as ctx:
            run_main(
                ["--write-sql", str(inside), "--project-ref", REF],
                env={KEY_ENV: ROLE_PW},
                stdin=FakeStdin([]),
                repo_root=self.repo,
            )
        self.assertEqual(ctx.exception.code, 2)
        self.assertFalse(inside.exists())

    def test_refuses_stdout_destination(self):
        with self.assertRaises(SystemExit) as ctx:
            run_main(
                ["--write-sql", "-", "--project-ref", REF],
                env={KEY_ENV: ROLE_PW},
                stdin=FakeStdin([]),
                repo_root=self.repo,
            )
        self.assertEqual(ctx.exception.code, 2)

    def test_refuses_overwrite_without_force(self):
        self.out.write_text("precious", encoding="utf-8")
        with self.assertRaises(SystemExit) as ctx:
            run_main(
                ["--write-sql", str(self.out), "--project-ref", REF],
                env={KEY_ENV: ROLE_PW},
                stdin=FakeStdin([]),
                repo_root=self.repo,
            )
        self.assertEqual(ctx.exception.code, 2)
        self.assertEqual(self.out.read_text(encoding="utf-8"), "precious")
        result, _ = run_main(
            ["--write-sql", str(self.out), "--project-ref", REF, "--force"],
            env={KEY_ENV: ROLE_PW},
            stdin=FakeStdin([]),
            repo_root=self.repo,
        )
        self.assertEqual(result, 0)
        self.assertIn("powersync_role", self.out.read_text(encoding="utf-8"))

    def test_requires_project_ref(self):
        with self.assertRaises(SystemExit) as ctx:
            run_main(["--write-sql", str(self.out)], env={}, stdin=FakeStdin([]), repo_root=self.repo)
        self.assertEqual(ctx.exception.code, 2)

    def test_password_from_piped_stdin(self):
        result, output = run_main(
            ["--write-sql", str(self.out), "--project-ref", REF],
            env={},
            stdin=FakeStdin([ROLE_PW]),
            getpass_fn=boom,
            repo_root=self.repo,
        )
        self.assertEqual(result, 0, output)
        self.assertIn(ROLE_PW, self.out.read_text(encoding="utf-8"))
        self.assertNotIn(ROLE_PW, output)
        self.assertIn("piped stdin", output)

    def test_password_from_hidden_prompt(self):
        getpass_fn = fake_getpass_sequence(ROLE_PW)
        result, output = run_main(
            ["--write-sql", str(self.out), "--project-ref", REF],
            env={},
            stdin=FakeStdin([], interactive=True),
            getpass_fn=getpass_fn,
            repo_root=self.repo,
        )
        self.assertEqual(result, 0, output)
        self.assertIn("hidden prompt", output)
        self.assertNotIn(ROLE_PW, output)

    def test_invalid_password_aborts_before_writing(self):
        with self.assertRaises(SystemExit) as ctx:
            run_main(
                ["--write-sql", str(self.out), "--project-ref", REF],
                env={KEY_ENV: "short"},
                stdin=FakeStdin([]),
                repo_root=self.repo,
            )
        self.assertEqual(ctx.exception.code, 2)
        self.assertFalse(self.out.exists())


class ExecuteModeTests(unittest.TestCase):
    def setUp(self):
        self.temp = tempfile.TemporaryDirectory()
        self.addCleanup(self.temp.cleanup)
        self.root = Path(self.temp.name)
        self.cert = self.root / "prod-ca-2021.crt"
        self.cert.write_text("fake CA", encoding="utf-8")
        self.repo = self.root / "repo"
        self.repo.mkdir()

    def execute_argv(self):
        return ["--execute", "--project-ref", REF, "--sslrootcert", str(self.cert)]

    def test_happy_path_piped_protocol_and_secret_hygiene(self):
        runner = FakeRunner(returncode=0, stdout="GRANT\n", stderr="NOTICE: created role\n")
        stdin = FakeStdin([REF, ROLE_PW, ADMIN_PW])
        result, output = run_main(
            self.execute_argv(),
            env={},
            stdin=stdin,
            input_fn=boom,
            getpass_fn=boom,
            runner=runner,
            repo_root=self.repo,
        )
        self.assertEqual(result, 0, output)
        self.assertEqual(stdin.read_count, 3)
        self.assertEqual(len(runner.calls), 1)
        call = runner.calls[0]
        argv_text = " ".join(call["args"])
        self.assertIn("--host", call["args"])
        self.assertIn(HOST, call["args"])
        self.assertNotIn(ROLE_PW, argv_text)
        self.assertNotIn(ADMIN_PW, argv_text)
        self.assertEqual(call["env"]["PGPASSWORD"], ADMIN_PW)
        self.assertEqual(call["env"]["PGSSLMODE"], "verify-full")
        self.assertEqual(call["env"]["PGSSLROOTCERT"], str(self.cert))
        # The SQL (with the role password) travels on the child's stdin only.
        self.assertEqual(call["input"].count(ROLE_PW), 1)
        self.assertNotIn(ADMIN_PW, call["input"])
        # Nothing secret in the printed report; the placeholder preview was shown.
        self.assertNotIn(ROLE_PW, output)
        self.assertNotIn(ADMIN_PW, output)
        self.assertIn(setup_cloud.PLACEHOLDER, output)
        self.assertIn("remote --execute transport was NOT tested", output)
        self.assertIn("CANNOT perform", output)

    def test_typed_confirmation_mismatch_aborts_before_any_send(self):
        runner = FakeRunner()
        result, output = run_main(
            self.execute_argv(),
            env={KEY_ENV: ROLE_PW, "PGPASSWORD": ADMIN_PW},
            stdin=FakeStdin(["wrong-ref-value"]),
            runner=runner,
            repo_root=self.repo,
        )
        self.assertEqual(result, 2)
        self.assertEqual(runner.calls, [])
        self.assertIn("Aborted", output)
        self.assertIn("nothing was sent", output)

    def test_typed_confirmation_interactive(self):
        runner = FakeRunner(returncode=0)
        answers = iter([REF])
        result, _ = run_main(
            self.execute_argv(),
            env={KEY_ENV: ROLE_PW, "PGPASSWORD": ADMIN_PW},
            stdin=FakeStdin([], interactive=True),
            input_fn=lambda prompt: next(answers),
            getpass_fn=boom,
            runner=runner,
            repo_root=self.repo,
        )
        self.assertEqual(result, 0)
        self.assertEqual(len(runner.calls), 1)

    def test_interactive_wrong_confirmation_aborts(self):
        runner = FakeRunner()
        result, output = run_main(
            self.execute_argv(),
            env={KEY_ENV: ROLE_PW, "PGPASSWORD": ADMIN_PW},
            stdin=FakeStdin([], interactive=True),
            input_fn=lambda prompt: "nope",
            runner=runner,
            repo_root=self.repo,
        )
        self.assertEqual(result, 2)
        self.assertEqual(runner.calls, [])

    def test_env_secrets_skip_stdin_lines(self):
        runner = FakeRunner(returncode=0)
        stdin = FakeStdin([REF])
        result, _ = run_main(
            self.execute_argv(),
            env={KEY_ENV: ROLE_PW, "PGPASSWORD": ADMIN_PW},
            stdin=stdin,
            runner=runner,
            repo_root=self.repo,
        )
        self.assertEqual(result, 0)
        self.assertEqual(stdin.read_count, 1)  # only the confirmation line
        self.assertEqual(runner.calls[0]["env"]["PGPASSWORD"], ADMIN_PW)

    def test_mixed_env_and_stdin(self):
        runner = FakeRunner(returncode=0)
        stdin = FakeStdin([REF, ADMIN_PW])
        result, _ = run_main(
            self.execute_argv(),
            env={KEY_ENV: ROLE_PW},
            stdin=stdin,
            runner=runner,
            repo_root=self.repo,
        )
        self.assertEqual(result, 0)
        self.assertEqual(stdin.read_count, 2)
        self.assertEqual(runner.calls[0]["env"]["PGPASSWORD"], ADMIN_PW)

    def test_interactive_secrets_via_hidden_prompt(self):
        runner = FakeRunner(returncode=0)
        getpass_fn = fake_getpass_sequence(ROLE_PW, ADMIN_PW)
        result, output = run_main(
            self.execute_argv(),
            env={},
            stdin=FakeStdin([], interactive=True),
            input_fn=lambda prompt: REF,
            getpass_fn=getpass_fn,
            runner=runner,
            repo_root=self.repo,
        )
        self.assertEqual(result, 0, output)
        self.assertEqual(len(getpass_fn.prompts), 2)
        self.assertNotIn(ROLE_PW, output)
        self.assertNotIn(ADMIN_PW, output)

    def test_psql_output_is_redacted(self):
        runner = FakeRunner(
            returncode=1,
            stdout="statement failed for " + ROLE_PW,
            stderr="ERROR: permission denied for " + ADMIN_PW,
        )
        result, output = run_main(
            self.execute_argv(),
            env={KEY_ENV: ROLE_PW, "PGPASSWORD": ADMIN_PW},
            stdin=FakeStdin([REF]),
            runner=runner,
            repo_root=self.repo,
        )
        self.assertEqual(result, 1)
        self.assertNotIn(ROLE_PW, output)
        self.assertNotIn(ADMIN_PW, output)
        self.assertIn("***", output)
        self.assertIn("permission denied", output)
        self.assertIn("NOT complete", output)

    def test_psql_missing_is_reported_without_sending(self):
        runner = FakeRunner(error=FileNotFoundError("psql"))
        result, output = run_main(
            self.execute_argv(),
            env={KEY_ENV: ROLE_PW, "PGPASSWORD": ADMIN_PW},
            stdin=FakeStdin([REF]),
            runner=runner,
            repo_root=self.repo,
        )
        self.assertEqual(result, 1)
        self.assertIn("psql was not found", output)
        self.assertIn("--write-sql", output)

    def test_requires_existing_sslrootcert(self):
        runner = FakeRunner()
        with self.assertRaises(SystemExit) as ctx:
            run_main(
                ["--execute", "--project-ref", REF, "--sslrootcert", str(self.root / "missing.crt")],
                env={KEY_ENV: ROLE_PW, "PGPASSWORD": ADMIN_PW},
                stdin=FakeStdin([REF]),
                runner=runner,
                repo_root=self.repo,
            )
        self.assertEqual(ctx.exception.code, 2)
        self.assertEqual(runner.calls, [])

    def test_requires_sslrootcert_flag(self):
        with self.assertRaises(SystemExit) as ctx:
            run_main(
                ["--execute", "--project-ref", REF],
                env={KEY_ENV: ROLE_PW, "PGPASSWORD": ADMIN_PW},
                stdin=FakeStdin([REF]),
                runner=FakeRunner(),
                repo_root=self.repo,
            )
        self.assertEqual(ctx.exception.code, 2)

    def test_requires_project_ref(self):
        with self.assertRaises(SystemExit) as ctx:
            run_main(
                ["--execute", "--sslrootcert", str(self.cert)],
                env={},
                stdin=FakeStdin([REF]),
                runner=FakeRunner(),
                repo_root=self.repo,
            )
        self.assertEqual(ctx.exception.code, 2)

    def test_no_host_override_flag_exists(self):
        with self.assertRaises(SystemExit) as ctx:
            run_main(
                self.execute_argv() + ["--host", "evil.example.com"],
                env={},
                stdin=FakeStdin([REF]),
                runner=FakeRunner(),
                repo_root=self.repo,
            )
        self.assertEqual(ctx.exception.code, 2)


class CheckJwksModeTests(unittest.TestCase):
    def test_pass_is_honest_about_limits(self):
        result, output = run_main(
            ["--check-jwks", "--project-ref", REF],
            env={},
            stdin=FakeStdin([]),
            fetcher=FakeFetcher(status=200),
        )
        self.assertEqual(result, 0, output)
        self.assertIn("[PASS]", output)
        self.assertIn("does NOT prove", output)
        self.assertIn("audience", output)
        self.assertIn(setup_cloud.derive_jwks_url(REF), output)

    def test_http_error_and_network_error_fail(self):
        for fetcher in (FakeFetcher(status=404), FakeFetcher(status=None, error="URLError")):
            result, output = run_main(
                ["--check-jwks", "--project-ref", REF],
                env={},
                stdin=FakeStdin([]),
                fetcher=fetcher,
            )
            self.assertEqual(result, 1)
            self.assertIn("[FAIL]", output)

    def test_redirect_is_not_followed(self):
        result, output = run_main(
            ["--check-jwks", "--project-ref", REF],
            env={},
            stdin=FakeStdin([]),
            fetcher=FakeFetcher(status=302),
        )
        self.assertEqual(result, 1)
        self.assertIn("redirect", output)

    def test_rejects_non_local_plain_http_url(self):
        with self.assertRaises(SystemExit) as ctx:
            run_main(
                ["--check-jwks", "--jwks-url", "http://example.com/jwks.json"],
                env={},
                stdin=FakeStdin([]),
                fetcher=boom,
            )
        self.assertEqual(ctx.exception.code, 2)

    def test_real_local_http_server(self):
        seen = []

        class Handler(BaseHTTPRequestHandler):
            def do_GET(self):
                seen.append((self.command, self.path))
                if self.path == "/auth/v1/.well-known/jwks.json":
                    body = JWKS_BODY.encode()
                    self.send_response(200)
                elif self.path == "/redirect":
                    self.send_response(302)
                    self.send_header("Location", "/auth/v1/.well-known/jwks.json")
                    body = b""
                else:
                    self.send_response(404)
                    body = b"{}"
                self.send_header("Content-Type", "application/json")
                self.end_headers()
                self.wfile.write(body)

            def log_message(self, format, *args):
                pass

        server = ThreadingHTTPServer(("127.0.0.1", 0), Handler)
        thread = threading.Thread(target=server.serve_forever, daemon=True)
        thread.start()
        base = "http://127.0.0.1:{0}".format(server.server_port)
        try:
            result, output = run_main(
                ["--check-jwks", "--jwks-url", base + "/auth/v1/.well-known/jwks.json"],
                env={},
                stdin=FakeStdin([]),
            )
            self.assertEqual(result, 0, output)
            self.assertIn(("GET", "/auth/v1/.well-known/jwks.json"), seen)

            seen.clear()
            result, output = run_main(
                ["--check-jwks", "--jwks-url", base + "/redirect"],
                env={},
                stdin=FakeStdin([]),
            )
            self.assertEqual(result, 1)
            self.assertEqual(seen, [("GET", "/redirect")])  # redirect target never requested
        finally:
            server.shutdown()
            server.server_close()
            thread.join(timeout=2)


class AdversarialRegressionTests(unittest.TestCase):
    def test_redaction_covers_nested_sql_escaped_passwords(self):
        password = "ab'cd" + ("e" * 20)
        escaped = password.replace("'", "''")
        double_escaped = escaped.replace("'", "''")
        for rendered in (password, escaped, double_escaped):
            redacted = setup_cloud.redact("psql ERROR: " + rendered + " LINE 1", [password])
            self.assertNotIn(rendered, redacted)
            self.assertNotIn(password, redacted)

    def test_redaction_handles_overlapping_secrets_globally(self):
        redacted = setup_cloud.redact("abcdef and abc", ["abc", "abcdef"])
        self.assertNotIn("abcdef", redacted)
        self.assertNotIn("abc", redacted)
        self.assertEqual(redacted.count("***"), 2)

    def test_malformed_ports_are_clean_errors(self):
        for raw in ("https://example.com:badport", "https://example.com:99999999"):
            with self.assertRaises(ValueError):
                setup_cloud.normalize_url(raw)
        result = setup_cloud.fetch_url("https://example.com:badport", {}, 0.01)
        self.assertIsNone(result.status)
        self.assertEqual(result.error, "InvalidURL")
        with self.assertRaises(SystemExit) as ctx:
            run_main(["--execute", "--project-ref", REF, "--port", "0"], env={}, stdin=FakeStdin([]))
        self.assertEqual(ctx.exception.code, 2)

    def test_jwks_with_symmetric_or_private_keys_is_not_a_pass(self):
        public = '{"kty":"EC","kid":"public"}'
        for bad in ('{"kty":"oct","kid":"x"}', '{"kty":"EC","d":"fake"}', '{"kty":"RSA","p":"fake"}'):
            with self.subTest(key=bad):
                result, output = run_main(
                    ["--check-jwks", "--project-ref", REF],
                    env={},
                    stdin=FakeStdin([]),
                    fetcher=FakeFetcher(status=200, body='{"keys":[' + public + "," + bad + "]}"),
                )
                self.assertEqual(result, 1)
                self.assertIn("FAIL", output)

    def test_empty_jwks_is_not_a_pass(self):
        result, output = run_main(
            ["--check-jwks", "--project-ref", REF],
            env={},
            stdin=FakeStdin([]),
            fetcher=FakeFetcher(status=200, body='{"keys":[]}'),
        )
        self.assertEqual(result, 1)
        self.assertIn("non-empty", output)

    @unittest.skipIf(os.name == "nt", "POSIX device and symlink semantics")
    def test_secret_output_rejects_devices_and_symlinks(self):
        with tempfile.TemporaryDirectory() as directory:
            root = Path(directory)
            target = root / "target.sql"
            target.write_text("unchanged", encoding="utf-8")
            link = root / "link.sql"
            link.symlink_to(target)
            with self.assertRaises((OSError, ValueError)):
                setup_cloud.write_secret_file(link, "secret sql", force=True)
            self.assertEqual(target.read_text(encoding="utf-8"), "unchanged")
            # The device is rejected before os.open, so no device-side open or
            # truncate side effect can occur even with force=True.
            with mock.patch.object(setup_cloud.os, "open", side_effect=AssertionError("device was opened")):
                with self.assertRaises(ValueError):
                    setup_cloud.write_secret_file(Path("/dev/null"), "secret sql", force=True)


class PlanAndCliTests(unittest.TestCase):
    def test_plan_is_a_true_dry_run(self):
        result, output = run_main(
            [],
            env={KEY_ENV: ROLE_PW},
            stdin=FakeStdin([]),
            fetcher=boom,
            runner=boom,
            getpass_fn=boom,
        )
        self.assertEqual(result, 0, output)
        self.assertIn("PLAN (dry-run)", output)
        self.assertIn("No network requests, no writes", output)
        self.assertIn(setup_cloud.PLACEHOLDER, output)
        self.assertIn("CANNOT perform", output)
        self.assertNotIn(ROLE_PW, output)

    def test_plan_names_the_explicit_target(self):
        result, output = run_main(["--project-ref", REF], env={}, stdin=FakeStdin([]))
        self.assertEqual(result, 0)
        self.assertIn(REF, output)
        self.assertIn(HOST, output)

    def test_emit_sql_prints_preview_only(self):
        result, output = run_main(["--emit-sql", "--project-ref", REF], env={}, stdin=FakeStdin([]))
        self.assertEqual(result, 0)
        self.assertTrue(output.startswith("-- Family Care PowerSync replication role"))
        self.assertIn(setup_cloud.PLACEHOLDER, output)
        self.assertIn("grant select on table core.care_circles to powersync_role;", output)
        self.assertNotIn("grant select on all tables", output)
        self.assertNotIn(ROLE_PW, output)

    def test_no_secret_argv_flags_exist(self):
        for argv in (["--password", "x"], ["--admin-password", "x"], ["--role-password", "x"], ["--db-password", "x"]):
            with self.assertRaises(SystemExit) as ctx:
                run_main(argv, env={}, stdin=FakeStdin([]))
            self.assertEqual(ctx.exception.code, 2, argv)

    def test_modes_are_mutually_exclusive(self):
        with self.assertRaises(SystemExit) as ctx:
            run_main(["--emit-sql", "--check-jwks", "--project-ref", REF], env={}, stdin=FakeStdin([]))
        self.assertEqual(ctx.exception.code, 2)

    def test_mode_modifiers_are_rejected_outside_their_mode(self):
        cases = (
            ["--sslrootcert", "x"],
            ["--force"],
            ["--jwks-url", "https://example.com/jwks.json"],
            ["--port", "5433"],
        )
        for argv in cases:
            with self.assertRaises(SystemExit) as ctx:
                run_main(argv, env={}, stdin=FakeStdin([]))
            self.assertEqual(ctx.exception.code, 2, argv)

    def test_invalid_project_ref_is_rejected(self):
        with self.assertRaises(SystemExit) as ctx:
            run_main(["--project-ref", "Not-A-Ref"], env={}, stdin=FakeStdin([]))
        self.assertEqual(ctx.exception.code, 2)


class ManualStepsReportTests(unittest.TestCase):
    def test_report_is_honest_and_complete(self):
        report = setup_cloud.manual_steps_report(REF)
        for phrase in (
            "CANNOT perform",
            "Exposed schemas",
            "Client Auth",
            "audience",
            "authenticated",
            "PSYNC_S2105",
            "Sync Streams",
            "sync-config.yaml",
            "READ-ONLY",
            "supabase_read_only_user",
            "second-phone sync smoke test",
            "effective privileges",
            "WARNING from the enforcement",
            "WARNING",
            REF,
        ):
            self.assertIn(phrase, report)
        self.assertIn(setup_cloud.derive_jwks_url(REF), report)

    def test_report_does_not_claim_dashboard_steps_are_done(self):
        report = setup_cloud.manual_steps_report(REF).lower()
        for claim in ("configured the powersync", "deployed the sync", "audience is set", "jwks is configured"):
            self.assertNotIn(claim, report)


if __name__ == "__main__":
    unittest.main()
