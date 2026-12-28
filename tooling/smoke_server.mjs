import assert from 'node:assert/strict';
import { access, mkdir, readFile, rmdir, unlink, writeFile } from 'node:fs/promises';
import { spawn } from 'node:child_process';
import { createRequire } from 'node:module';
import net from 'node:net';
import path from 'node:path';
import { setTimeout as delay } from 'node:timers/promises';
import { fileURLToPath } from 'node:url';

const project = path.resolve(path.dirname(fileURLToPath(import.meta.url)), '..');
const game = path.join(project, 'android-app/src/main/assets/game');
const roomsDir = path.join(game, 'data', 'rooms');
await mkdir(roomsDir, {recursive: true});
const interruptedRoom = path.join(roomsDir, '9999.json');
await writeFile(interruptedRoom, '{}');
const gamePackage = JSON.parse(await readFile(path.join(game, 'package.json'), 'utf8'));
const require = createRequire(import.meta.url);
const WebSocket = require(path.join(game, 'node_modules/ws'));

const probe = net.createServer();
await new Promise((resolve, reject) => probe.once('error', reject).listen(0, '127.0.0.1', resolve));
const port = probe.address().port;
await new Promise((resolve, reject) => probe.close(error => error ? reject(error) : resolve()));

const child = spawn(process.execPath, ['server.js'], {
  cwd: game,
  env: {...process.env, PORT: String(port), HOST_IP: '127.0.0.1', DEEPSEEK_API_KEY: ''},
  stdio: ['ignore', 'pipe', 'pipe'],
});
let log = '';
child.stdout.setEncoding('utf8').on('data', data => { log += data; });
child.stderr.setEncoding('utf8').on('data', data => { log += data; });

const base = `http://127.0.0.1:${port}`;
let createdRoomCode = null;
const check = async () => {
  for (let attempt = 0; attempt < 60; attempt++) {
    if (child.exitCode !== null) throw new Error(`game server exited early\n${log}`);
    try {
      const response = await fetch(`${base}/api/version`);
      if (response.ok) return;
    } catch { }
    await delay(150);
  }
  throw new Error(`game server did not start\n${log}`);
};

try {
  await check();
  const version = await (await fetch(`${base}/api/version`)).json();
  assert.equal(version.version, gamePackage.version);
  assert.equal(version.version, '3.4.0');
  await assert.rejects(access(interruptedRoom));
  for (const [route, text] of [['/', '今夜，'], ['/host', '房主面板'], ['/play', '加入房间']]) {
    const response = await fetch(`${base}${route}`);
    assert.equal(response.status, 200, route);
    assert.match(await response.text(), new RegExp(text));
  }
  assert.match(await (await fetch(`${base}/`)).text(), /关于与设置/);

  const list = await (await fetch(`${base}/api/scenarios`)).json();
  assert.equal(list.scenarios.length, 3);
  assert.deepEqual(list.scenarios.map(item => item.id).sort(), [
    'mei-xia-che-de-ren', 'qing-si-zhe-an-ling', 'shuangyuan',
  ]);

  const hostResponse = await fetch(`${base}/api/host/create`, {
    method: 'POST',
    headers: {'content-type': 'application/json'},
    body: JSON.stringify({}),
  });
  assert.equal(hostResponse.status, 200);
  const host = await hostResponse.json();
  createdRoomCode = host.code;
  assert.equal(host.scenarioId, 'mei-xia-che-de-ren');
  assert.match(host.code, /^\d{4}$/);
  assert.equal(host.joinUrl, `${base}/play?code=${host.code}`);

  const qr = await fetch(`${base}/qr?text=${encodeURIComponent(host.joinUrl)}`);
  assert.equal(qr.status, 200);
  assert.match(qr.headers.get('content-type'), /image\/svg\+xml/);
  assert.match(await qr.text(), /<svg/);

  const joinResponse = await fetch(`${base}/api/join`, {
    method: 'POST',
    headers: {'content-type': 'application/json'},
    body: JSON.stringify({code: host.code, name: '本机冒烟测试'}),
  });
  assert.equal(joinResponse.status, 200);
  const player = await joinResponse.json();
  assert.ok(player.playerToken);
  const actionPage = await (await fetch(`${base}/play`)).text();
  assert.match(actionPage, /AI 提供行动建议/);
  const unavailable = await fetch(`${base}/api/action/suggest`, {
    method: 'POST',
    headers: {'content-type': 'application/json'},
    body: JSON.stringify({code: host.code, token: player.playerToken}),
  });
  assert.equal(unavailable.status, 409);
  const state = await (await fetch(`${base}/api/state?code=${host.code}&token=${player.playerToken}`)).json();
  assert.equal(state.status, 'lobby');

  const wsUrl = `ws://127.0.0.1:${port}/ws?code=${host.code}&token=${player.playerToken}`;
  const socket = new WebSocket(wsUrl);
  const greeting = await new Promise((resolve, reject) => {
    const timer = setTimeout(() => reject(new Error('WebSocket hello timed out')), 2_000);
    socket.once('error', reject);
    socket.once('message', value => { clearTimeout(timer); resolve(JSON.parse(value)); });
  });
  assert.equal(greeting.type, 'hello');
  socket.close();
  await delay(150);
  const afterDisconnect = await fetch(`${base}/api/state?code=${host.code}&token=${host.hostToken}`);
  const hostState = await afterDisconnect.json();
  assert.equal(hostState.players.some(item => item.id === player.playerId), false);

  const purge = await fetch(`${base}/api/host/purge`, {
    method: 'POST',
    headers: {'content-type': 'application/json'},
    body: JSON.stringify({code: host.code, hostToken: host.hostToken}),
  });
  assert.equal(purge.status, 200);
  const removed = await fetch(`${base}/api/state?code=${host.code}&token=${host.hostToken}`);
  assert.equal(removed.status, 404);

  console.log('HTTP pages, version, built-in scenarios, room creation, invite QR, player join, action suggestion availability gate, disconnect exit, purge and WebSocket passed.');
} finally {
  if (child.exitCode === null) {
    child.kill('SIGINT');
    await Promise.race([
      new Promise(resolve => child.once('exit', resolve)),
      delay(2_500),
    ]);
  }
  if (child.exitCode === null) child.kill('SIGKILL');
  if (child.exitCode !== null && child.exitCode !== 0 && child.exitCode !== 130) throw new Error(`game server exited with ${child.exitCode}\n${log}`);
  if (createdRoomCode) {
    try {
      await unlink(path.join(roomsDir, `${createdRoomCode}.json`));
    } catch (error) {
      if (error.code !== 'ENOENT') throw error;
    }
    try {
      await rmdir(roomsDir);
    } catch (error) {
      if (error.code !== 'ENOENT' && error.code !== 'ENOTEMPTY') throw error;
    }
  }
}
