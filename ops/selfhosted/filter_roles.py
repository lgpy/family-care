#!/usr/bin/env python3
"""Filter a pg_dumpall roles dump for a fresh target cluster.

Existing target roles are left untouched (including their password verifiers,
role settings, comments and security labels). Missing roles are restored, and role-membership GRANT/REVOKE
statements are retained with the non-portable GRANTED BY clause removed. This
is intentionally a small SQL scanner for pg_dumpall output, not a general SQL
parser; tests cover quotes, dollar quotes, comments, and quoted identifiers.
"""
from __future__ import annotations

import argparse
import os
import re
from pathlib import Path

ROLE_RE = re.compile(
    r"^(CREATE|ALTER)\s+ROLE\s+(\"(?:[^\"]|\"\")*\"|[A-Za-z_][A-Za-z0-9_$]*)",
    re.IGNORECASE,
)
ROLE_METADATA_RE = re.compile(
    r"^(?:COMMENT\s+ON\s+ROLE|SECURITY\s+LABEL\s+ON\s+ROLE)\s+(\"(?:[^\"]|\"\")*\"|[A-Za-z_][A-Za-z0-9_$]*)",
    re.IGNORECASE,
)
GRANT_RE = re.compile(r"^(GRANT|REVOKE)\b", re.IGNORECASE)
GRANTED_BY_RE = re.compile(
    r"\s+GRANTED\s+BY\s+(\"(?:[^\"]|\"\")*\"|[A-Za-z_][A-Za-z0-9_$]*)(?=\s*;?\s*$)",
    re.IGNORECASE,
)


def identifier_name(token: str) -> str:
    if token.startswith('"'):
        return token[1:-1].replace('""', '"')
    return token


def leading_sql(text: str) -> str:
    """Remove whitespace and comments only for classifying a statement."""
    value = text
    while True:
        value = value.lstrip()
        if value.startswith("--"):
            end = value.find("\n")
            value = "" if end < 0 else value[end + 1 :]
            continue
        if value.startswith("/*"):
            end = value.find("*/", 2)
            value = "" if end < 0 else value[end + 2 :]
            continue
        return value


def statements(text: str):
    """Yield semicolon-terminated statements outside quotes/comments."""
    start = 0
    index = 0
    length = len(text)
    single = False
    single_backslash = False
    double = False
    line_comment = False
    block_comment = False
    dollar_tag = None
    while index < length:
        char = text[index]
        nxt = text[index + 1] if index + 1 < length else ""
        if line_comment:
            if char == "\n":
                line_comment = False
            index += 1
            continue
        if block_comment:
            if char == "*" and nxt == "/":
                block_comment = False
                index += 2
            else:
                index += 1
            continue
        if dollar_tag is not None:
            if text.startswith(dollar_tag, index):
                index += len(dollar_tag)
                dollar_tag = None
            else:
                index += 1
            continue
        if single:
            if single_backslash and char == "\\":
                index += 2
                continue
            if char == "'":
                if nxt == "'":
                    index += 2
                    continue
                single = False
                single_backslash = False
            index += 1
            continue
        if double:
            if char == '"':
                if nxt == '"':
                    index += 2
                    continue
                double = False
            index += 1
            continue
        if char == "-" and nxt == "-":
            line_comment = True
            index += 2
            continue
        if char == "/" and nxt == "*":
            block_comment = True
            index += 2
            continue
        if char == "'":
            single = True
            # Only E'...' strings give backslash its escape meaning under
            # standard_conforming_strings=on; plain strings do not.
            single_backslash = (
                index > 0
                and text[index - 1] in "Ee"
                and (index == 1 or not (text[index - 2].isalnum() or text[index - 2] in "_$"))
            )
            index += 1
            continue
        if char == '"':
            double = True
            index += 1
            continue
        if char == "$":
            match = re.match(r"\$[A-Za-z_0-9]*\$", text[index:])
            if match:
                dollar_tag = match.group(0)
                index += len(dollar_tag)
                continue
        if char == ";":
            yield text[start : index + 1]
            start = index + 1
        index += 1
    if text[start:].strip():
        yield text[start:]


def filter_roles(text: str, existing: set[str]) -> tuple[str, int]:
    output = []
    skipped = 0
    for statement in statements(text):
        classified = leading_sql(statement)
        match = ROLE_RE.match(classified)
        if match and identifier_name(match.group(2)) in existing:
            skipped += 1
            continue
        metadata = ROLE_METADATA_RE.match(classified)
        if metadata and identifier_name(metadata.group(1)) in existing:
            skipped += 1
            continue
        if GRANT_RE.match(classified):
            statement = GRANTED_BY_RE.sub("", statement)
        output.append(statement)
    return "".join(output), skipped


def write_private_new_file(path: Path, text: str) -> None:
    """Create a new 0600 output without following links or truncating a file.

    os.open's mode applies only at creation, so O_EXCL is also what prevents a
    pre-existing permissive file from receiving restored role verifiers. The
    caller's mktemp directory is 0700 as defense in depth.
    """
    flags = os.O_WRONLY | os.O_CREAT | os.O_EXCL
    if hasattr(os, "O_NOFOLLOW"):
        flags |= os.O_NOFOLLOW
    descriptor = os.open(str(path), flags, 0o600)
    with os.fdopen(descriptor, "w", encoding="utf-8", newline="\n") as handle:
        handle.write(text)


def main() -> int:
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--input", required=True, type=Path)
    parser.add_argument("--existing-roles", required=True, type=Path)
    parser.add_argument("--output", required=True, type=Path)
    args = parser.parse_args()
    existing = set(args.existing_roles.read_text(encoding="utf-8").splitlines())
    filtered, skipped = filter_roles(args.input.read_text(encoding="utf-8"), existing)
    write_private_new_file(args.output, filtered)
    print(f"role filter: preserved {len(existing)} existing roles; skipped {skipped} role statements")
    return 0


if __name__ == "__main__":
    raise SystemExit(main())
