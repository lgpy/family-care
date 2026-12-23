'use strict';

// Family Care reduced-stack key generator, derived from the official Supabase
// algorithms at pin 9a003b4ac08434d9b2cdce9d024ebf3785f653ca.
//
// Security properties:
// - No secret is accepted as a process argument; the only input is the
//   non-secret FAMILYCARE_PROFILE environment variable and the two env templates.
// - No generated value is printed. Files are written with mode 0600.
// - Only services in ops/selfhosted/docker-compose.yml receive keys; unused
//   Realtime/Storage/Logflare/Studio secrets from the full template are omitted.
//
// Requires Node.js >=16. The wrapper can run this file in node:26-alpine with
// the private temp directory mounted at /work; Docker receives no secret argv.

const crypto = require('crypto');
const fs = require('fs');
const path = require('path');

const profile = process.env.FAMILYCARE_PROFILE;
if (profile !== 'local' && profile !== 'production') {
  throw new Error('FAMILYCARE_PROFILE must be local or production');
}

const envPath = path.join(process.cwd(), '.env');
const secretsPath = path.join(process.cwd(), 'secrets.env');
let envText = fs.readFileSync(envPath, 'utf8');
let secretsText = fs.readFileSync(secretsPath, 'utf8');

function setKey(text, key, value) {
  const prefix = `${key}=`;
  const lines = text.split(/\r?\n/);
  let found = false;
  const output = lines.map((line) => {
    if (line.startsWith(prefix)) {
      found = true;
      return prefix + value;
    }
    return line;
  });
  if (!found) {
    const insertion = output.length > 0 && output[output.length - 1] === ''
      ? output.length - 1
      : output.length;
    output.splice(insertion, 0, prefix + value);
  }
  return output.join('\n');
}

function setKeys(text, values) {
  for (const [key, value] of Object.entries(values)) {
    text = setKey(text, key, value);
  }
  return text;
}

const base64urlJson = (value) => Buffer.from(JSON.stringify(value)).toString('base64url');
const iat = Math.floor(Date.now() / 1000);
const exp = iat + 5 * 365 * 24 * 3600;
const jwtSecret = crypto.randomBytes(30).toString('base64');

function legacyJwt(role) {
  const content = `${base64urlJson({ alg: 'HS256', typ: 'JWT' })}.${base64urlJson({ role, iss: 'supabase', iat, exp })}`;
  const signature = crypto.createHmac('sha256', jwtSecret).update(content).digest('base64url');
  return `${content}.${signature}`;
}

const { privateKey, publicKey } = crypto.generateKeyPairSync('ec', { namedCurve: 'P-256' });
const privateJwk = privateKey.export({ format: 'jwk' });
const publicJwk = publicKey.export({ format: 'jwk' });
const kid = crypto.randomUUID();

function asymmetricJwt(role) {
  const header = base64urlJson({ alg: 'ES256', typ: 'JWT', kid });
  const payload = base64urlJson({ role, iss: 'supabase', iat, exp });
  const content = `${header}.${payload}`;
  const signature = crypto.sign('SHA256', Buffer.from(content), {
    key: privateKey,
    dsaEncoding: 'ieee-p1363',
  }).toString('base64url');
  return `${content}.${signature}`;
}

const octKey = {
  kty: 'oct',
  k: Buffer.from(jwtSecret).toString('base64url'),
  alg: 'HS256',
};
const privateEcKey = {
  kty: 'EC',
  kid,
  use: 'sig',
  key_ops: ['sign', 'verify'],
  alg: 'ES256',
  ext: true,
  crv: privateJwk.crv,
  x: privateJwk.x,
  y: privateJwk.y,
  d: privateJwk.d,
};
const publicEcKey = {
  kty: 'EC',
  kid,
  use: 'sig',
  key_ops: ['verify'],
  alg: 'ES256',
  ext: true,
  crv: publicJwk.crv,
  x: publicJwk.x,
  y: publicJwk.y,
};

// Same opaque-key construction as the official utility: 22 random base64url
// characters, then an 8-character checksum bound to the self-hosted project id.
function opaqueKey(prefix) {
  const projectRef = 'supabase-self-hosted';
  const random = crypto.randomBytes(17).toString('base64url').slice(0, 22);
  const intermediate = prefix + random;
  const checksum = crypto.createHash('sha256')
    .update(`${projectRef}|${intermediate}`)
    .digest('base64url')
    .slice(0, 8);
  return `${intermediate}_${checksum}`;
}

const postgresPassword = crypto.randomBytes(16).toString('hex');
const rolePassword = crypto.randomBytes(32).toString('hex');
const storagePassword = crypto.randomBytes(32).toString('hex');

const values = {
  POSTGRES_PASSWORD: postgresPassword,
  JWT_SECRET: jwtSecret,
  ANON_KEY: legacyJwt('anon'),
  SERVICE_ROLE_KEY: legacyJwt('service_role'),
  SUPABASE_PUBLISHABLE_KEY: opaqueKey('sb_publishable_'),
  SUPABASE_SECRET_KEY: opaqueKey('sb_secret_'),
  ANON_KEY_ASYMMETRIC: asymmetricJwt('anon'),
  SERVICE_ROLE_KEY_ASYMMETRIC: asymmetricJwt('service_role'),
  JWT_KEYS: JSON.stringify([privateEcKey, octKey]),
  JWT_JWKS: JSON.stringify({ keys: [publicEcKey, octKey] }),
  DASHBOARD_PASSWORD: crypto.randomBytes(16).toString('hex'),
  PS_POWERSYNC_ROLE_PASSWORD: rolePassword,
  PS_POWERSYNC_STORAGE_PASSWORD: storagePassword,
  ENABLE_EMAIL_AUTOCONFIRM: profile === 'local' ? 'true' : 'false',
  POWERSYNC_SERVICE_CONFIG: profile === 'local'
    ? './powersync/service.local.yaml'
    : './powersync/service.yaml',
};

if (profile === 'local') {
  Object.assign(values, {
    SUPABASE_PUBLIC_URL: 'http://127.0.0.1:18000',
    API_EXTERNAL_URL: 'http://127.0.0.1:18000/auth/v1',
    SITE_URL: 'http://127.0.0.1:18000',
    PS_POWERSYNC_JWKS_URI: 'http://api-gw:8000/auth/v1/.well-known/jwks.json',
  });
}

envText = setKeys(envText, values);
secretsText = setKeys(secretsText, {
  PGHOST: '127.0.0.1',
  PGPORT: '15432',
  PGPASSWORD: postgresPassword,
  POWERSYNC_ROLE_PASSWORD: rolePassword,
  POWERSYNC_STORAGE_PASSWORD: storagePassword,
});

// mode only applies when writeFileSync creates a file. The wrapper copies
// templates first, so restrict the existing files BEFORE any generated secret
// is written. If chmod fails, no credential has been exposed; if a later write
// fails, the file is still 0600. This closes the permissive-mode window rather
// than merely repairing it after the secret reaches disk.
fs.chmodSync(envPath, 0o600);
fs.chmodSync(secretsPath, 0o600);
fs.writeFileSync(envPath, envText, { mode: 0o600 });
fs.writeFileSync(secretsPath, secretsText, { mode: 0o600 });
