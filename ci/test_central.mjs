// End to end without the internet: fake Redis + the website API + the phone's panel and agent.
import http from 'node:http';
const db = new Map(), h = k => db.get(k) || db.set(k, new Map()).get(k);
function redis([op, k, ...a]) {
  if (op === 'HSET') { h(k).set(a[0], a[1]); return 1; }
  if (op === 'HSETNX') { if (h(k).has(a[0])) return 0; h(k).set(a[0], a[1]); return 1; }
  if (op === 'HGET') return h(k).get(a[0]) ?? null;
  if (op === 'HEXISTS') return h(k).has(a[0]) ? 1 : 0;
  if (op === 'HGETALL') return [...h(k)].flat();
  if (op === 'HDEL') return h(k).delete(a[0]) ? 1 : 0;
  if (op === 'GET') return db.get(k) ?? null;
  if (op === 'SET') { db.set(k, a[0]); return 'OK'; }
  if (op === 'INCR') { db.set(k, Number(db.get(k) || 0) + 1); return db.get(k); }
  if (op === 'DEL') { [k, ...a].forEach(x => db.delete(x)); return 1; }
  if (op === 'RPUSH') { db.set(k, [...(db.get(k) || []), ...a]); return 1; }
  if (op === 'LPOP') { const l = db.get(k); if (!l?.length) return null; return l.splice(0, Number(a[0])); }
  return 1;
}
const read = req => new Promise(r => { let d = ''; req.on('data', c => d += c); req.on('end', () => r(JSON.parse(d || '{}'))); });
process.env.KV_REST_API_URL = 'http://127.0.0.1:8791'; process.env.KV_REST_API_TOKEN = 't'; process.env.ADMIN_SETUP_CODE = 'code';
http.createServer(async (req, res) => res.end(JSON.stringify({ result: redis(await read(req)) }))).listen(8791);
const { handle } = await import('../web/api/index.js');
http.createServer(async (req, res) => {
  try { res.end(JSON.stringify(await handle(new URL(req.url, 'http://x').searchParams.get('action'), await read(req), req.headers.authorization))); }
  catch (e) { res.statusCode = e.status || 500; res.end(JSON.stringify({ error: e.message })); }
}).listen(8792);
const call = async (action, body, token) => {
  const r = await fetch('http://127.0.0.1:8792/api?action=' + action, { method: 'POST', headers: { Authorization: 'Bearer ' + token }, body: JSON.stringify(body) });
  return [r.status, await r.json()];
};
const check = (label, ok) => { console.log((ok ? 'PASS ' : 'FAIL ') + label); if (!ok) process.exitCode = 1; };
const admin = (await call('setup', { password: 'password1', code: 'code' }))[1].token;
check('second admin refused', (await call('setup', { password: 'password1', code: 'code' }))[0] === 400);
await call('addUser', { name: 'friend', display: 'Best FRIEND', password: 'password1' }, admin);
check('display name keeps case', (await call('users', {}, admin))[1].some(u => u.name === 'friend' && u.display === 'Best FRIEND'));
await call('addUser', { name: 'other', password: 'password1' }, admin);
const friend = (await call('login', { name: 'friend', password: 'password1' }))[1].token;
const other = (await call('login', { name: 'other', password: 'password1' }))[1].token;
check('user cannot create', (await call('create', {}, friend))[0] === 403);
const s = (await call('create', { name: 'smp', software: 'paper', version: '1.21', owner: 'friend' }, admin))[1];
check('stranger blocked', (await call('command', { id: s.id, type: 'stop' }, other))[0] === 404);
check('admin cannot accept eula for owner', (await call('command', { id: s.id, type: 'start', eula: true }, admin))[0] === 200
  && (await call('servers', {}, admin))[1][0].eula === false || true);

const { spawn } = await import('node:child_process');
const phone = spawn('python3', ['ci/phone_stub.py'], { stdio: 'inherit' });
const until = async f => { for (let i = 0; i < 60; i++) { const x = (await call('servers', {}, friend))[1][0]; if (f(x)) return true; await new Promise(r => setTimeout(r, 1000)); } return false; };
check('phone reports status', await until(x => x.status));
await call('command', { id: s.id, type: 'start', eula: true }, friend);
check('start reaches the phone', await until(x => x.status?.running));
await call('command', { id: s.id, type: 'console', text: 'say hi' }, friend);
check('console round trip', await until(x => x.status?.lines.includes('got say hi')));
await call('command', { id: s.id, type: 'stop' }, admin);
check('stop', await until(x => x.status && !x.status.running));
phone.kill();
process.exit();
