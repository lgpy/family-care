# Environment/key utilities

Use the wrapper from `ops/selfhosted/`:

```sh
sh utils/generate-env.sh --profile local
sh utils/generate-env.sh --profile production
```

It creates chmod-600 `.env` and `secrets.env`, refuses to overwrite existing
files, prints no generated secrets, and never edits `docker-compose.yml`.
Generation runs in a private temporary directory with Node.js 16+ or a
network-disabled `node:26-alpine` container. The Docker fallback may pull that
image if absent; no stack container or remote service is started.

## Why the upstream shell utilities are not shipped

The official Supabase `docker/` utilities at pin
`9a003b4ac08434d9b2cdce9d024ebf3785f653ca` were inspected before use. Their
key algorithms are retained, but the shell wrappers are deliberately not
included:

- both print generated secrets to stdout;
- `add-new-auth-keys.sh` passes `JWT_SECRET` as a Node/Docker argument;
- `generate-keys.sh` passes the JWT HMAC key in OpenSSL's `-hmac` argument.

Those are process-argument and terminal-log exposures, not merely stylistic
concerns. `generate-keys.js` is a small Family Care implementation derived
from the official algorithms at that pin. It reads and writes the env templates
directly, accepts no secret argument, prints no secret, and generates only the
keys used by this reduced stack. `generate-env.sh` validates cross-file
consistency before installing the results.

`volumes/SHA256SUMS` records current hashes. Eleven files under `volumes/`
remain byte-identical to the official pin. `volumes/api/envoy/docker-entrypoint.sh`
has a documented Family Care security patch: upstream expanded keys into
`sed` argv; this version uses `ENVIRON` and literal concatenation instead. Its
generated Envoy config was hash-verified byte-identical to the upstream output.
The generator is original Family Care code and is not represented as
upstream-byte-identical.
