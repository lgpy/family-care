'use strict';

const test = require('node:test');
const assert = require('node:assert/strict');
const crypto = require('node:crypto');
const fs = require('node:fs');
const os = require('node:os');
const path = require('node:path');
const { spawnSync } = require('node:child_process');

const selfhostedDir = path.resolve(__dirname, '..');

function parseEnv(file) {
  const values = {};
  for (const line of fs.readFileSync(file, 'utf8').split(/\r?\n/)) {
    if (!line || line.startsWith('#')) continue;
    const index = line.indexOf('=');
    if (index > 0) values[line.slice(0, index)] = line.slice(index + 1);
  }
  return values;
}

function generate(profile, t) {
  const directory = fs.mkdtempSync(path.join(os.tmpdir(), 'family-care-keys-test-'));
  t.after(() => fs.rmSync(directory, { recursive: true, force: true }));
  fs.copyFileSync(path.join(selfhostedDir, '.env.example'), path.join(directory, '.env'));
  fs.copyFileSync(
    path.join(selfhostedDir, 'secrets.env.example'),
    path.join(directory, 'secrets.env'),
  );
  fs.copyFileSync(path.join(__dirname, 'generate-keys.js'), path.join(directory, 'generate-keys.js'));
  const result = spawnSync(process.execPath, ['generate-keys.js'], {
    cwd: directory,
    env: { ...process.env, FAMILYCARE_PROFILE: profile },
    encoding: 'utf8',
  });
  assert.equal(result.status, 0, result.stderr);
  assert.equal(result.stdout, '', 'generator must not print secrets or other output');
  assert.equal(result.stderr, '', 'generator must not print secrets or other output');
  const envFile = path.join(directory, '.env');
  const secretsFile = path.join(directory, 'secrets.env');
  if (process.platform !== 'win32') {
    assert.equal(fs.statSync(envFile).mode & 0o777, 0o600);
    assert.equal(fs.statSync(secretsFile).mode & 0o777, 0o600);
  }
  return {
    env: parseEnv(envFile),
    secrets: parseEnv(secretsFile),
    raw: fs.readFileSync(envFile, 'utf8'),
  };
}

function jwtParts(token) {
  const parts = token.split('.');
  assert.equal(parts.length, 3);
  return parts;
}

function payload(token) {
  return JSON.parse(Buffer.from(jwtParts(token)[1], 'base64url').toString('utf8'));
}

function verifyHs256(token, secret) {
  const parts = jwtParts(token);
  const expected = crypto.createHmac('sha256', secret)
    .update(`${parts[0]}.${parts[1]}`)
    .digest('base64url');
  return expected === parts[2];
}

function verifyEs256(token, jwk) {
  const parts = jwtParts(token);
  const key = crypto.createPublicKey({ key: jwk, format: 'jwk' });
  return crypto.verify(
    'SHA256',
    Buffer.from(`${parts[0]}.${parts[1]}`),
    { key, dsaEncoding: 'ieee-p1363' },
    Buffer.from(parts[2], 'base64url'),
  );
}

function assertOpaqueKey(key, prefix) {
  assert.ok(key.startsWith(prefix));
  assert.equal(key.length, prefix.length + 22 + 1 + 8);
  const intermediate = key.slice(0, prefix.length + 22);
  assert.equal(key[prefix.length + 22], '_');
  const expected = crypto.createHash('sha256')
    .update(`supabase-self-hosted|${intermediate}`)
    .digest('base64url')
    .slice(0, 8);
  assert.equal(key.slice(prefix.length + 23), expected);
}

function assertValidKeys(env, secrets) {
  assert.ok(!env.JWT_SECRET.startsWith('CHANGE_ME'));
  assert.ok(verifyHs256(env.ANON_KEY, env.JWT_SECRET));
  assert.ok(verifyHs256(env.SERVICE_ROLE_KEY, env.JWT_SECRET));

  // Regression: JWT_KEYS is an array, while JWT_JWKS is an object with keys.
  const privateKeys = JSON.parse(env.JWT_KEYS);
  const publicJwks = JSON.parse(env.JWT_JWKS);
  assert.ok(Array.isArray(privateKeys));
  assert.ok(Array.isArray(publicJwks.keys));
  const privateEc = privateKeys.find((key) => key.kty === 'EC');
  const publicEc = publicJwks.keys.find((key) => key.kty === 'EC');
  const publicOct = publicJwks.keys.find((key) => key.kty === 'oct');
  assert.ok(privateEc && publicEc && publicOct);
  assert.equal(publicEc.d, undefined, 'private key material must not be in JWT_JWKS');
  assert.equal(publicEc.kid, privateEc.kid);
  assert.equal(publicEc.x, privateEc.x);
  assert.equal(publicEc.y, privateEc.y);
  assert.equal(publicOct.k, Buffer.from(env.JWT_SECRET).toString('base64url'));

  assert.ok(verifyEs256(env.ANON_KEY_ASYMMETRIC, publicEc));
  assert.ok(verifyEs256(env.SERVICE_ROLE_KEY_ASYMMETRIC, publicEc));
  const anon = payload(env.ANON_KEY_ASYMMETRIC);
  const service = payload(env.SERVICE_ROLE_KEY_ASYMMETRIC);
  assert.equal(anon.role, 'anon');
  assert.equal(service.role, 'service_role');
  assert.ok(anon.exp > Math.floor(Date.now() / 1000));
  assert.ok(service.exp > Math.floor(Date.now() / 1000));
  const header = JSON.parse(Buffer.from(jwtParts(env.ANON_KEY_ASYMMETRIC)[0], 'base64url').toString());
  assert.equal(header.kid, publicEc.kid);

  assertOpaqueKey(env.SUPABASE_PUBLISHABLE_KEY, 'sb_publishable_');
  assertOpaqueKey(env.SUPABASE_SECRET_KEY, 'sb_secret_');
  assert.equal(secrets.PGPASSWORD, env.POSTGRES_PASSWORD);
  assert.equal(secrets.POWERSYNC_ROLE_PASSWORD, env.PS_POWERSYNC_ROLE_PASSWORD);
  assert.equal(secrets.POWERSYNC_STORAGE_PASSWORD, env.PS_POWERSYNC_STORAGE_PASSWORD);
  assert.equal(secrets.PGPORT, '15432');
}

test('local profile generates valid keys and matching host secrets without output', (t) => {
  const { env, secrets, raw } = generate('local', t);
  assertValidKeys(env, secrets);
  assert.ok(!raw.includes('CHANGE_ME_GENERATED_BY'));
  assert.equal(env.SUPABASE_PUBLIC_URL, 'http://127.0.0.1:18000');
  assert.equal(env.API_EXTERNAL_URL, 'http://127.0.0.1:18000/auth/v1');
  assert.equal(env.POWERSYNC_SERVICE_CONFIG, './powersync/service.local.yaml');
  assert.equal(env.PS_POWERSYNC_JWKS_URI, 'http://api-gw:8000/auth/v1/.well-known/jwks.json');
  assert.equal(env.ENABLE_EMAIL_AUTOCONFIRM, 'true');
});

test('production profile keeps public placeholders and safe JWKS defaults', (t) => {
  const { env, secrets } = generate('production', t);
  assertValidKeys(env, secrets);
  assert.equal(env.POWERSYNC_SERVICE_CONFIG, './powersync/service.yaml');
  assert.equal(env.ENABLE_EMAIL_AUTOCONFIRM, 'false');
  assert.equal(
    env.PS_POWERSYNC_JWKS_URI,
    'https://supabase.CHANGE_ME.example.com/auth/v1/.well-known/jwks.json',
  );
  const production = fs.readFileSync(path.join(selfhostedDir, 'powersync/service.yaml'), 'utf8');
  const local = fs.readFileSync(path.join(selfhostedDir, 'powersync/service.local.yaml'), 'utf8');
  assert.match(production, /^\s*block_local_jwks:\s*true\s*$/m);
  assert.match(local, /^\s*block_local_jwks:\s*false\s*$/m);
});
