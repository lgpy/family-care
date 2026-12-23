import os
from pathlib import Path
import tempfile
import unittest

from filter_roles import filter_roles, statements, write_private_new_file


class RoleFilterTests(unittest.TestCase):
    def test_existing_roles_keep_their_secrets_and_settings(self):
        source = """
-- platform role
CREATE ROLE postgres;
ALTER ROLE postgres WITH LOGIN PASSWORD 'source-verifier';
ALTER ROLE postgres SET search_path TO 'source';
CREATE ROLE powersync_role;
ALTER ROLE powersync_role WITH LOGIN PASSWORD 'new-role-verifier';
GRANT powersync_role TO postgres WITH ADMIN OPTION GRANTED BY supabase_admin;
"""
        result, skipped = filter_roles(source, {"postgres"})
        self.assertEqual(skipped, 3)
        self.assertNotIn("source-verifier", result)
        self.assertNotIn("CREATE ROLE postgres", result)
        self.assertIn("CREATE ROLE powersync_role", result)
        self.assertIn("new-role-verifier", result)
        self.assertIn("GRANT powersync_role TO postgres WITH ADMIN OPTION;", result)
        self.assertNotIn("GRANTED BY", result)

    def test_quoted_identifier_and_grantor_are_handled(self):
        source = 'CREATE ROLE "odd role";\nALTER ROLE "odd role" WITH LOGIN;\nGRANT "odd role" TO postgres GRANTED BY "admin role";\n'
        result, skipped = filter_roles(source, {"odd role"})
        self.assertEqual(skipped, 2)
        self.assertNotIn('CREATE ROLE "odd role"', result)
        self.assertIn('GRANT "odd role" TO postgres;', result)

    def test_scanner_ignores_semicolons_in_quotes_and_dollar_bodies(self):
        source = "ALTER ROLE postgres SET x TO E'a\\';b';\nCREATE ROLE new_role;\nDO $tag$ begin perform ';'; end $tag$;\nCREATE ROLE last_role;\n"
        parts = list(statements(source))
        self.assertEqual(len(parts), 4)
        result, _ = filter_roles(source, {"postgres"})
        self.assertIn("CREATE ROLE new_role", result)
        self.assertIn("CREATE ROLE last_role", result)
        self.assertIn("DO $tag$", result)

    def test_missing_roles_are_retained(self):
        result, skipped = filter_roles("CREATE ROLE new_role;\n", set())
        self.assertEqual(skipped, 0)
        self.assertIn("CREATE ROLE new_role", result)

    def test_existing_role_comments_and_labels_are_preserved(self):
        source = "COMMENT ON ROLE postgres IS 'source comment';\nSECURITY LABEL ON ROLE postgres IS 'source label';\nCOMMENT ON ROLE new_role IS 'new comment';\n"
        result, skipped = filter_roles(source, {"postgres"})
        self.assertEqual(skipped, 2)
        self.assertNotIn("source comment", result)
        self.assertNotIn("source label", result)
        self.assertIn("COMMENT ON ROLE new_role IS 'new comment'", result)

    def test_granted_by_stripping_does_not_touch_quoted_identifiers(self):
        source = 'GRANT "a granted by b" TO postgres GRANTED BY "admin role";\n'
        result, _ = filter_roles(source, set())
        self.assertIn('GRANT "a granted by b" TO postgres;', result)
        self.assertNotIn("GRANTED BY", result)

    def test_standard_and_e_string_backslashes_follow_postgres_rules(self):
        standard = r"SELECT 'a\' AS x; SELECT 'after';"
        escaped = r"SELECT E'a\';b' AS x; SELECT 'after';"
        standard_parts = list(statements(standard))
        escaped_parts = list(statements(escaped))
        self.assertEqual(len(standard_parts), 2)
        self.assertEqual(len(escaped_parts), 2)
        self.assertNotIn(";b", standard_parts[0])
        self.assertIn(";b", escaped_parts[0])


    def test_private_output_is_exclusive_0600_and_never_overwritten(self):
        with tempfile.TemporaryDirectory() as directory:
            output = Path(directory) / "roles.sql"
            write_private_new_file(output, "CREATE ROLE new_role;\n")
            self.assertEqual(output.read_text(encoding="utf-8"), "CREATE ROLE new_role;\n")
            if os.name != "nt":
                self.assertEqual(output.stat().st_mode & 0o777, 0o600)
            with self.assertRaises(FileExistsError):
                write_private_new_file(output, "ALTER ROLE postgres PASSWORD 'replacement';\n")
            self.assertEqual(output.read_text(encoding="utf-8"), "CREATE ROLE new_role;\n")
            if os.name != "nt":
                link = Path(directory) / "link.sql"
                link.symlink_to(output)
                with self.assertRaises(FileExistsError):
                    write_private_new_file(link, "secret")


if __name__ == "__main__":
    unittest.main()
