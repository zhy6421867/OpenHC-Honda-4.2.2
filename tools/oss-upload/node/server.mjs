import { createHmac, randomBytes, timingSafeEqual } from 'node:crypto';
import { createServer } from 'node:http';
import { pathToFileURL } from 'node:url';

const bucket = 'civic-openhc';
const region = 'cn-beijing';
const endpoint = `https://${bucket}.oss-${region}.aliyuncs.com`;
const maxFileBytes = 5 * 1024 * 1024;
const maxRequestBytes = 1024;
const signatureVersion = 'OSS4-HMAC-SHA256';
const grantLifetimeMs = 5 * 60_000;

function hmac(key, text) {
  return createHmac('sha256', key).update(text).digest();
}

// Each signed policy permits an upload to exactly one OSS object.
export function signGrant({ id, secret, token }, now = new Date()) {
  const date = now.toISOString().slice(0, 10).replaceAll('-', '');
  const receipt = now.toISOString().slice(0, 19).replace(/\D/g, '') + '-' + randomBytes(8).toString('hex');
  const folder = now.toISOString().slice(0, 10).replaceAll('-', '/');
  const fields = {
    key: `diagnostics/${folder}/${receipt}.zip`,
    'x-oss-signature-version': signatureVersion,
    'x-oss-credential': `${id}/${date}/${region}/oss/aliyun_v4_request`,
    'x-oss-date': now.toISOString().slice(0, 19).replace(/[-:]/g, '') + 'Z',
    'x-oss-forbid-overwrite': 'true',
    success_action_status: '204',
  };
  if (token) fields['x-oss-security-token'] = token;

  const policy = {
    expiration: new Date(now.getTime() + grantLifetimeMs).toISOString(),
    conditions: [
      { bucket },
      ['content-length-range', 1, maxFileBytes],
      ...Object.entries(fields).map(([key, value]) => ({ [key]: value })),
    ],
  };
  fields.policy = Buffer.from(JSON.stringify(policy)).toString('base64');
  const signingKey = [date, region, 'oss', 'aliyun_v4_request'].reduce(hmac, `aliyun_v4${secret}`);
  fields['x-oss-signature'] = hmac(signingKey, fields.policy).toString('hex');
  return { endpoint, receipt, fields };
}

function readCredentials() {
  // Function Compute injects its execution role credentials as environment variables.
  const id = process.env.ALIBABA_CLOUD_ACCESS_KEY_ID;
  const secret = process.env.ALIBABA_CLOUD_ACCESS_KEY_SECRET;
  const token = process.env.ALIBABA_CLOUD_SECURITY_TOKEN;
  if (!id || !secret || (process.env.FC_FUNCTION_NAME && !token)) return null;
  return { id, secret, token };
}

function reply(response, status, payload, headers = {}) {
  const body = JSON.stringify(payload);
  response.writeHead(status, {
    'Content-Type': 'application/json; charset=utf-8',
    'Content-Length': Buffer.byteLength(body),
    'Cache-Control': 'no-store',
    ...headers,
  });
  response.end(body);
}

function matchesCode(input, expected) {
  const candidate = Buffer.from(input);
  const secret = Buffer.from(expected);
  return candidate.length === secret.length && timingSafeEqual(candidate, secret);
}

async function readRequest(request) {
  const chunks = [];
  let bytes = 0;
  // Stop buffering after the limit, then close the connection after sending the error.
  for await (const chunk of request.iterator({ destroyOnReturn: false })) {
    bytes += chunk.length;
    if (bytes > maxRequestBytes) return { status: 413, error: 'request too large' };
    chunks.push(chunk);
  }

  let data;
  try {
    data = JSON.parse(Buffer.concat(chunks).toString('utf8'));
  } catch {
    return { status: 400, error: 'invalid JSON' };
  }

  if (typeof data?.code !== 'string' || !Number.isSafeInteger(data.bytes) ||
      data.bytes < 1 || data.bytes > maxFileBytes) {
    return { status: 400, error: 'invalid upload request' };
  }
  return { code: data.code };
}

export function createGrantServer({
  publicMode = process.env.OPENHC_UPLOAD_PUBLIC === '1',
  uploadCode = process.env.OPENHC_UPLOAD_CODE ?? '',
  credentials = readCredentials,
  now = Date.now,
} = {}) {
  let recentGrants = [];
  const enabled = publicMode || Buffer.byteLength(uploadCode) >= 16;

  async function availableCredentials() {
    try {
      return await credentials();
    } catch {
      return null;
    }
  }

  return createServer({ requestTimeout: 8_000, headersTimeout: 5_000, connectionsCheckingInterval: 1_000 },
    async (request, response) => {
      if (request.method === 'GET' && request.url === '/healthz') {
        const ready = enabled && Boolean(await availableCredentials());
        return reply(response, ready ? 200 : 503, { ready });
      }
      if (request.url !== '/grant') return reply(response, 404, { error: 'not found' });
      if (request.method !== 'POST') {
        return reply(response, 405, { error: 'use POST' }, { Allow: 'POST' });
      }

      const contentType = request.headers['content-type']?.split(';')[0].trim().toLowerCase();
      if (contentType !== 'application/json') {
        return reply(response, 415, { error: 'use application/json' });
      }
      if (Number(request.headers['content-length']) > maxRequestBytes) {
        return reply(response, 413, { error: 'request too large' }, { Connection: 'close' });
      }
      if (!enabled) return reply(response, 503, { error: 'grant service not configured' });

      try {
        const result = await readRequest(request);
        if (result.error) {
          return reply(response, result.status, { error: result.error },
            result.status === 413 ? { Connection: 'close' } : {});
        }
        if (!publicMode && !matchesCode(result.code, uploadCode)) {
          return reply(response, 403, { error: 'invalid code' });
        }

        const roleCredentials = await availableCredentials();
        if (!roleCredentials) return reply(response, 503, { error: 'OSS role not configured' });

        const timestamp = now();
        recentGrants = recentGrants.filter(time => timestamp - time < 86_400_000);
        const lastMinute = recentGrants.filter(time => timestamp - time < 60_000);
        if (recentGrants.length >= 100 || lastMinute.length >= 12) {
          const waitMs = recentGrants.length >= 100
            ? 86_400_000 - (timestamp - recentGrants[0])
            : 60_000 - (timestamp - lastMinute[0]);
          return reply(response, 429, { error: 'grant limit reached' },
            { 'Retry-After': Math.max(1, Math.ceil(waitMs / 1000)) });
        }
        const grant = signGrant(roleCredentials, new Date(timestamp));
        recentGrants.push(timestamp);
        return reply(response, 200, grant);
      } catch {
        if (!response.headersSent && !response.destroyed) {
          reply(response, 500, { error: 'grant failed' });
        }
      }
    });
}

if (process.argv[1] && import.meta.url === pathToFileURL(process.argv[1]).href) {
  const port = Number(process.env.FC_CUSTOM_LISTEN_PORT ?? process.env.PORT ?? 9000);
  const host = process.env.OPENHC_BIND ?? (process.env.FC_FUNCTION_NAME ? '0.0.0.0' : '127.0.0.1');
  createGrantServer().listen(port, host, () => console.log(`OpenHC grant service listening on ${port}`));
}
