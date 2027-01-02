// Central control: accounts, server assignments, status and commands. Game files never come here.
import crypto from 'node:crypto';

const ADMIN = 'kdoplagnt';
const SOFTWARE = ['paper', 'purpur', 'folia', 'vanilla', 'fabric', 'velocity'];
const AGENT = { 'User-Agent': 'KDHost/0.3 (https://github.com/KDOPLAGNT/kd-host)' };
class Bad extends Error { constructor(m, s = 400) { super(m); this.status = s; } }

const find = (...endings) => {
  for (const end of endings) {
    const key = Object.keys(process.env).find(k => k.endsWith(end));
    if (key) return process.env[key];
  }
};
const env = () => ({
  url: find('KV_REST_API_URL', 'UPSTASH_REDIS_REST_URL'),
  token: find('KV_REST_API_TOKEN', 'UPSTASH_REDIS_REST_TOKEN'),
});
async function redis(...command) {
  const { url, token } = env();
  if (!url || !token) throw new Bad('Database not connected. In Vercel open Storage, add Upstash for Redis, connect it to kd-host, then Redeploy.', 500);
  const r = await fetch(url, { method: 'POST', headers: { Authorization: `Bearer ${token}` }, body: JSON.stringify(command) });
  const j = await r.json();
  if (j.error) throw new Error(j.error);
  return j.result;
}
const all = async key => {
  const flat = await redis('HGETALL', key) || [];
  const out = [];
  for (let i = 1; i < flat.length; i += 2) out.push(JSON.parse(flat[i]));
  return out;
};
const one = async (key, field) => JSON.parse(await redis('HGET', key, field) || 'null');
const put = (key, field, value) => redis('HSET', key, field, JSON.stringify(value));

const secret = () => crypto.createHash('sha256').update('kd' + env().token).digest();
const sign = text => crypto.createHmac('sha256', secret()).update(text).digest('base64url');
const hash = (password, salt) => crypto.scryptSync(password, salt, 32).toString('hex');
const same = (a, b) => a.length === b.length && crypto.timingSafeEqual(Buffer.from(a), Buffer.from(b));

// A token carries the password version, so changing or deleting an account ends its sessions.
function makeToken(user) {
  const body = Buffer.from(JSON.stringify([user.name, user.salt, Date.now() + 30 * 864e5])).toString('base64url');
  return `${body}.${sign(body)}`;
}
async function whoIs(header) {
  const [body, mac] = String(header || '').replace('Bearer ', '').split('.');
  if (!mac || !same(mac, sign(body))) throw new Bad('Log in', 401);
  const [name, salt, expires] = JSON.parse(Buffer.from(body, 'base64url'));
  const user = await one('kd:users', name);
  if (!user || user.salt !== salt || expires < Date.now()) throw new Bad('Log in again', 401);
  return user;
}
async function makeUser(name, password, admin, display) {
  if (!/^[a-z0-9_]{3,20}$/.test(name) || password.length < 8 || password.length > 128)
    throw new Bad('User name: 3-20 of a-z, 0-9, _. Password: 8 or more.');
  const salt = crypto.randomBytes(16).toString('hex');
  const user = { name, display: String(display || '').trim().slice(0, 32) || name, salt, hash: hash(password, salt), admin };
  if (!await redis('HSETNX', 'kd:users', name, JSON.stringify(user))) throw new Bad('That name already exists');
  return user;
}

async function versions(kind) {
  const get = async u => (await fetch(u, { headers: AGENT })).json();
  if (['paper', 'folia', 'velocity'].includes(kind))
    return Object.values((await get(`https://fill.papermc.io/v3/projects/${kind}`)).versions).flat()
      .sort((a, b) => b.localeCompare(a, undefined, { numeric: true }));
  if (kind === 'purpur') return (await get('https://api.purpurmc.org/v2/purpur')).versions.reverse();
  if (kind === 'fabric') return (await get('https://meta.fabricmc.net/v2/versions/game')).filter(v => v.stable).map(v => v.version);
  return (await get('https://piston-meta.mojang.com/mc/game/version_manifest_v2.json')).versions
    .filter(v => v.type === 'release').map(v => v.id);
}

export async function handle(action, body, authorization) {
  if (action === 'first') return { first: !await redis('HEXISTS', 'kd:users', ADMIN) };
  if (action === 'setup') {
    const code = (process.env.ADMIN_SETUP_CODE || '').trim();
    if (!code) throw new Bad('ADMIN_SETUP_CODE is missing. Add it in Vercel Settings, Environment Variables, then Redeploy.', 500);
    if (!same(String(body.code || '').trim(), code)) throw new Bad('Wrong setup code', 403);
    return { token: makeToken(await makeUser(ADMIN, String(body.password || ''), true, body.display)) };
  }
  if (action === 'login') {
    const name = String(body.name || '').trim().toLowerCase(), password = String(body.password || '').slice(0, 129);
    const key = `kd:fail:${name}`;
    if (Number(await redis('GET', key)) >= 8) throw new Bad('Too many wrong tries. Wait 10 minutes.', 429);
    const user = await one('kd:users', name);
    if (!user || !same(user.hash, hash(password, user.salt))) {
      await redis('INCR', key); await redis('EXPIRE', key, 600);
      throw new Bad('Wrong name or password', 401);
    }
    return { token: makeToken(user) };
  }

  const user = await whoIs(authorization);
  const admin = () => { if (!user.admin) throw new Bad('Admin only', 403); };
  const mine = async () => {
    const s = await one('kd:servers', String(body.id));
    if (!s || !(user.admin || s.owner === user.name)) throw new Bad('Server not found', 404);
    return s;
  };

  if (action === 'me') return { name: user.name, display: user.display || user.name, admin: user.admin };
  if (action === 'versions') {
    if (!SOFTWARE.includes(body.software)) throw new Bad('Unknown software');
    return versions(body.software);
  }
  if (action === 'users') { admin(); return (await all('kd:users')).map(u => ({ name: u.name, display: u.display || u.name })).sort((a, b) => a.name.localeCompare(b.name)); }
  if (action === 'addUser') {
    admin();
    await makeUser(String(body.name || '').trim().toLowerCase(), String(body.password || ''), false, body.display);
    return {};
  }
  if (action === 'delUser') {
    admin();
    if (body.name === ADMIN) throw new Bad('The admin cannot be deleted');
    await redis('HDEL', 'kd:users', String(body.name));
    for (const s of await all('kd:servers')) if (s.owner === body.name) await put('kd:servers', s.id, { ...s, owner: '' });
    return {};
  }
  if (action === 'rename') {
    const display = String(body.display || '').trim().slice(0, 32);
    if (!display) throw new Bad('Enter a display name');
    await put('kd:users', user.name, { ...user, display });
    return {};
  }
  if (action === 'create') {
    admin();
    const { software, version } = body;
    if (!SOFTWARE.includes(software) || !/^[\w.\-]{1,32}$/.test(version || '')) throw new Bad('Bad software or version');
    const owner = String(body.owner || '').toLowerCase();
    if (!await redis('HEXISTS', 'kd:users', owner)) throw new Bad('No such user');
    const s = {
      id: crypto.randomBytes(4).toString('hex'), owner, software, version, eula: false,
      name: String(body.name || '').trim().slice(0, 32) || 'My Server',
      ram: Math.min(8192, Math.max(512, Number(body.ram) || 1024)),
    };
    await put('kd:servers', s.id, s);
    return s;
  }
  if (action === 'servers') {
    const list = (await all('kd:servers')).filter(s => user.admin || s.owner === user.name);
    for (const s of list) s.status = JSON.parse(await redis('GET', `kd:status:${s.id}`) || 'null');
    return list;
  }
  if (action === 'assign') {
    admin();
    const s = await mine(), owner = String(body.owner || '').toLowerCase();
    if (!await redis('HEXISTS', 'kd:users', owner)) throw new Bad('No such user');
    await put('kd:servers', s.id, { ...s, owner });
    return {};
  }
  if (action === 'delete') {
    admin();
    const s = await mine();
    await redis('HDEL', 'kd:servers', s.id);
    await redis('DEL', `kd:status:${s.id}`, `kd:cmd:${s.id}`);
    return {};
  }
  if (action === 'command') {
    const s = await mine(), type = body.type;
    if (!['start', 'stop', 'restart', 'console', 'install', 'playit'].includes(type)) throw new Bad('Unknown action');
    // Only the person whose phone runs the server can accept the Minecraft EULA.
    if (body.eula === true && s.owner === user.name) await put('kd:servers', s.id, { ...s, eula: true });
    else if (['start', 'restart'].includes(type) && !s.eula && s.software !== 'velocity')
      throw new Bad('The server owner must accept the EULA first');
    await redis('RPUSH', `kd:cmd:${s.id}`, JSON.stringify({ type, text: String(body.text || '').slice(0, 300) }));
    await redis('EXPIRE', `kd:cmd:${s.id}`, 300);
    return {};
  }
  if (action === 'agent') {
    // Called by the app: store what the phone reports and hand back its servers and pending commands.
    const list = (await all('kd:servers')).filter(s => s.owner === user.name);
    for (const s of list) {
      const report = body.status?.[s.id];
      if (report) await redis('SET', `kd:status:${s.id}`, JSON.stringify(report).slice(0, 8000), 'EX', 90);
      s.commands = (await redis('LPOP', `kd:cmd:${s.id}`, 10) || []).map(c => JSON.parse(c));
    }
    return list;
  }
  throw new Bad('Unknown action', 404);
}

export default async function handler(req, res) {
  res.setHeader('Cache-Control', 'no-store');
  try {
    if (req.method !== 'POST') throw new Bad('POST required', 405);
    const body = typeof req.body === 'string' ? JSON.parse(req.body || '{}') : req.body || {};
    res.status(200).json(await handle(String(req.query.action), body, req.headers.authorization));
  } catch (e) {
    if (!e.status) console.error(e);
    res.status(e.status || 500).json({ error: e.status ? e.message : 'Something went wrong' });
  }
}
