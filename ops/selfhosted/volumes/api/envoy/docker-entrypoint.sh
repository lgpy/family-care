#!/bin/sh
set -e

# Family Care security patch (2026-12-22), based on official Supabase pin
# 9a003b4ac08434d9b2cdce9d024ebf3785f653ca. The upstream entrypoint expanded
# ANON/SERVICE_ROLE/PUBLISHABLE/SECRET keys into sed's argv, visible through
# ps/proc. This version reads them only from ENVIRON and uses literal string
# concatenation (not regex replacement), so generated values need no escaping.
# The generated /etc/envoy/lds.yaml is hash-compared with the upstream output
# during verification; see ops/selfhosted/README.md.

# Generate SHA1 base64 hash for Envoy basic auth user list. printf is a shell
# builtin and OpenSSL reads the password from stdin; no secret enters argv.
PASSWORD_HASH=$(printf '%s' "${DASHBOARD_PASSWORD}" | openssl sha1 -binary | openssl base64)
DASHBOARD_BASIC_AUTH="${DASHBOARD_USERNAME}:{SHA}${PASSWORD_HASH}"
export ANON_KEY SERVICE_ROLE_KEY SUPABASE_PUBLISHABLE_KEY SUPABASE_SECRET_KEY
export ANON_KEY_ASYMMETRIC SERVICE_ROLE_KEY_ASYMMETRIC SUPABASE_PUBLIC_URL
export DASHBOARD_BASIC_AUTH

echo "Generating Envoy configuration..."

# Replace one literal placeholder per line. index/substr/concatenation avoid
# sed/awk replacement-string semantics for &, backslashes and delimiters.
awk '
function replace_once(line, needle, value,    pos) {
  pos = index(line, needle)
  if (pos == 0) return line
  return substr(line, 1, pos - 1) value substr(line, pos + length(needle))
}
{
  line = $0
  line = replace_once(line, "${ANON_KEY}", ENVIRON["ANON_KEY"])
  line = replace_once(line, "${ANON_KEY_ASYMMETRIC}", ENVIRON["ANON_KEY_ASYMMETRIC"])
  line = replace_once(line, "${SERVICE_ROLE_KEY}", ENVIRON["SERVICE_ROLE_KEY"])
  line = replace_once(line, "${SERVICE_ROLE_KEY_ASYMMETRIC}", ENVIRON["SERVICE_ROLE_KEY_ASYMMETRIC"])
  line = replace_once(line, "${SUPABASE_PUBLISHABLE_KEY}", ENVIRON["SUPABASE_PUBLISHABLE_KEY"])
  line = replace_once(line, "${SUPABASE_SECRET_KEY}", ENVIRON["SUPABASE_SECRET_KEY"])
  line = replace_once(line, "${SUPABASE_PUBLIC_URL}", ENVIRON["SUPABASE_PUBLIC_URL"])
  line = replace_once(line, "${DASHBOARD_BASIC_AUTH}", ENVIRON["DASHBOARD_BASIC_AUTH"])
  print line
}
' /etc/envoy/lds.template.yaml > /etc/envoy/lds.yaml

if grep -q '\${[A-Z_][A-Z_]*}' /etc/envoy/lds.yaml; then
  echo "Error: unresolved placeholder in generated Envoy configuration" >&2
  exit 1
fi

if [ -n "$SUPABASE_SECRET_KEY" ] && \
   [ -n "$SUPABASE_PUBLISHABLE_KEY" ] && \
   [ -n "$SERVICE_ROLE_KEY_ASYMMETRIC" ] && \
   [ -n "$ANON_KEY_ASYMMETRIC" ]; then
  echo "Envoy sb_ key translation enabled"
else
  echo "Envoy running in legacy API key mode (sb_ keys disabled)"
fi

echo "Envoy configuration generated successfully"
echo "Starting Envoy..."

exec envoy -c /etc/envoy/envoy.yaml "$@"
