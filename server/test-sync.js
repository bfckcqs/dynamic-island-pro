#!/usr/bin/env node
'use strict';

/**
 * 服务端同步协议自测（无需人工操作）：
 *   cd server && npm install && npm test
 *
 * 覆盖场景：
 *   1. 握手：hello(id/clients) + sync(collapsed)
 *   2. 广播：A 切换展开 → B 收到 toggle(expanded, from=A)，A 不回收到广播
 *   3. 反向：B 切换折叠 → A 收到 toggle(collapsed, from=B)
 *   4. 心跳：{"type":"ping"} → {"type":"pong"}
 *   5. 新端握手收敛：C 以 expanded 状态接入 → A/B 收到 toggle(expanded)，C 收到 sync(expanded)
 */

const { spawn } = require('child_process');
const path = require('path');
const WebSocket = require('ws');

const PORT = 18090;
const URL = `ws://127.0.0.1:${PORT}`;

function sleep(ms) {
  return new Promise((resolve) => setTimeout(resolve, ms));
}

function assert(cond, message) {
  if (!cond) {
    console.error(`  ✗ FAIL: ${message}`);
    process.exitCode = 1;
    throw new Error(message);
  }
  console.log(`  ✓ ${message}`);
}

class TestClient {
  constructor(name) {
    this.name = name;
    this.messages = [];
    this.waiters = [];
    this.ws = new WebSocket(URL);
    this.ws.on('message', (raw) => {
      let msg;
      try {
        msg = JSON.parse(raw.toString());
      } catch (_) {
        return;
      }
      this.messages.push(msg);
      for (const waiter of [...this.waiters]) {
        if (waiter.predicate(msg)) {
          this.waiters.splice(this.waiters.indexOf(waiter), 1);
          clearTimeout(waiter.timer);
          waiter.resolve(msg);
        }
      }
    });
  }

  open() {
    return new Promise((resolve, reject) => {
      this.ws.once('open', resolve);
      this.ws.once('error', reject);
    });
  }

  send(obj) {
    this.ws.send(JSON.stringify(obj));
  }

  /** 等待满足条件的消息（包含已收到的历史消息） */
  waitFor(predicate, timeoutMs = 3000) {
    const existed = this.messages.find(predicate);
    if (existed) return Promise.resolve(existed);
    return new Promise((resolve, reject) => {
      const waiter = { predicate, resolve };
      waiter.timer = setTimeout(() => {
        const idx = this.waiters.indexOf(waiter);
        if (idx >= 0) this.waiters.splice(idx, 1);
        reject(new Error(`[${this.name}] timeout waiting for message; got=${JSON.stringify(this.messages)}`));
      }, timeoutMs);
      this.waiters.push(waiter);
    });
  }

  clear() {
    this.messages.length = 0;
  }

  close() {
    try {
      this.ws.close();
    } catch (_) {
      /* ignore */
    }
  }
}

function waitHealth(timeoutMs = 8000) {
  const http = require('http');
  const deadline = Date.now() + timeoutMs;
  return new Promise((resolve, reject) => {
    const attempt = () => {
      const req = http.get({ host: '127.0.0.1', port: PORT, path: '/health', timeout: 800 }, (res) => {
        let body = '';
        res.on('data', (chunk) => (body += chunk));
        res.on('end', () => {
          try {
            const json = JSON.parse(body);
            if (json.ok) return resolve(json);
          } catch (_) {
            /* retry */
          }
          retry();
        });
      });
      req.on('error', retry);
      req.on('timeout', () => {
        req.destroy();
        retry();
      });
    };
    const retry = () => {
      if (Date.now() > deadline) return reject(new Error('server /health not ready'));
      setTimeout(attempt, 150);
    };
    attempt();
  });
}

async function main() {
  console.log(`启动测试服务端端口 ${PORT} …`);
  const child = spawn(process.execPath, [path.join(__dirname, 'server.js')], {
    env: { ...process.env, PORT: String(PORT), HOST: '127.0.0.1' },
    stdio: ['ignore', 'pipe', 'pipe'],
  });
  child.stdout.on('data', (d) => process.stdout.write(`    [server] ${d}`));
  child.stderr.on('data', (d) => process.stderr.write(`    [server!] ${d}`));

  try {
    const health = await waitHealth();
    assert(health.ok === true && health.status === 'collapsed', 'GET /health 正常，初始状态 collapsed');

    // 1. 握手
    const a = new TestClient('A');
    await a.open();
    const helloA = await a.waitFor((m) => m.type === 'hello');
    assert(typeof helloA.id === 'string' && helloA.clients === 1, 'A 收到 hello（id + clients=1）');
    const syncA = await a.waitFor((m) => m.action === 'sync');
    assert(syncA.status === 'collapsed', 'A 收到初始快照 sync(collapsed)');

    const b = new TestClient('B');
    await b.open();
    await b.waitFor((m) => m.type === 'hello' && m.clients === 2);
    await b.waitFor((m) => m.action === 'sync' && m.status === 'collapsed');
    assert(true, 'B 接入并收到 hello(clients=2) + sync(collapsed)');

    // 2. A → B
    a.clear();
    b.clear();
    a.send({ action: 'toggle', status: 'expanded' });
    const toggleAtB = await b.waitFor((m) => m.action === 'toggle' && m.status === 'expanded');
    assert(toggleAtB.from === helloA.id, 'B 收到 toggle(expanded)，from=A');
    await sleep(250);
    assert(!a.messages.some((m) => m.action === 'toggle'), 'A 未收到自己的广播（无回声）');

    // 3. B → A
    a.clear();
    b.clear();
    b.send({ action: 'toggle', status: 'collapsed' });
    const toggleAtA = await a.waitFor((m) => m.action === 'toggle' && m.status === 'collapsed');
    assert(typeof toggleAtA.from === 'string', 'A 收到 B 的 toggle(collapsed)');
    await sleep(250);
    assert(!b.messages.some((m) => m.action === 'toggle'), 'B 未收到自己的广播（无回声）');

    // 4. 心跳
    a.clear();
    const t0 = Date.now();
    a.send({ type: 'ping' });
    const pong = await a.waitFor((m) => m.type === 'pong');
    assert(typeof pong.ts === 'number' && pong.ts >= t0, 'ping → pong 正常');

    // 5. 新端握手收敛
    a.clear();
    b.clear();
    const c = new TestClient('C');
    await c.open();
    await c.waitFor((m) => m.type === 'hello');
    c.send({ type: 'hello', status: 'expanded' });
    const syncC = await c.waitFor((m) => m.action === 'sync' && m.status === 'expanded');
    assert(syncC.clients === 3, 'C 收到 sync(expanded)，clients=3');
    const [ta, tb] = await Promise.all([
      a.waitFor((m) => m.action === 'toggle' && m.status === 'expanded'),
      b.waitFor((m) => m.action === 'toggle' && m.status === 'expanded'),
    ]);
    assert(ta.from === tb.from, 'A / B 同时收到 C 的状态收敛广播');

    // 幂等：重复广播同状态不产生 toggle
    a.clear();
    b.clear();
    a.send({ action: 'toggle', status: 'expanded' });
    const ack = await a.waitFor((m) => m.action === 'sync' && m.status === 'expanded');
    await sleep(250);
    assert(ack.status === 'expanded' && !b.messages.some((m) => m.action === 'toggle'), '同状态重复 toggle 仅回 ack，不广播');

    a.close();
    b.close();
    c.close();
    console.log('\nALL SYNC TESTS PASSED');
  } finally {
    child.kill();
  }
}

main().catch((err) => {
  console.error('\nTEST FAILED:', err.message);
  process.exit(1);
});
