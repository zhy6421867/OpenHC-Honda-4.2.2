import { createGrantServer } from './server.mjs';

const metadata = 'http://100.100.100.200/latest';
const role = process.env.OPENHC_ECS_ROLE ?? '';
if (!/^[a-zA-Z0-9.@_-]{1,64}$/.test(role)) throw new Error('Set OPENHC_ECS_ROLE to the instance role name');

let cached = null;
let pending = null;
let retryAt = 0;

async function refresh() {
  const tokenResponse = await fetch(`${metadata}/api/token`, {
    method: 'PUT',
    redirect: 'error',
    signal: AbortSignal.timeout(2000),
    headers: { 'X-aliyun-ecs-metadata-token-ttl-seconds': '60' },
  });
  if (!tokenResponse.ok) throw new Error('metadata token unavailable');
  const token = await tokenResponse.text();
  const response = await fetch(`${metadata}/meta-data/ram/security-credentials/${encodeURIComponent(role)}`, {
    redirect: 'error',
    signal: AbortSignal.timeout(2000),
    headers: { 'X-aliyun-ecs-metadata-token': token },
  });
  if (!response.ok) throw new Error('instance role unavailable');
  const value = await response.json();
  const expires = Date.parse(value.Expiration);
  if (value.Code !== 'Success' || !value.AccessKeyId || !value.AccessKeySecret ||
      !value.SecurityToken || !(expires > Date.now() + 360_000)) {
    throw new Error('instance role credentials unavailable');
  }
  cached = { expires, id: value.AccessKeyId, secret: value.AccessKeySecret, token: value.SecurityToken };
}

async function credentials() {
  if (cached?.expires > Date.now() + 600_000) return cached;
  if (Date.now() >= retryAt) {
    pending ??= refresh().catch(() => { retryAt = Date.now() + 30_000; })
      .finally(() => { pending = null; });
    await pending;
  }
  return cached?.expires > Date.now() + 360_000 ? cached : null;
}

createGrantServer({ credentials }).listen(9000, '127.0.0.1', () => {
  console.log('OpenHC grant service listening on 127.0.0.1:9000');
});
