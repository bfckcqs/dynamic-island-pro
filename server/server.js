#!/usr/bin/env node
'use strict';

/**
 * 灵动岛双端同步服务端（零构建依赖，仅需 `ws`）。
 *
 * 端口：默认 8080（env.PORT 可覆盖），监听 0.0.0.0 以便局域网真机 / 模拟器访问。
 * 职责：
 *   1. 维护在线客户端列表（id / 最近活跃时间 / 远端地址）；
 *   2. 广播展开/折叠状态：{"action":"toggle","status":"expanded"|"collapsed","from":"<id>","ts":...}；
 *   3. 应用层心跳：客户端 {"type":"ping"} → 应答 {"type":"pong"}；65s 无任何消息判定半开连接并踢掉；
 *   4. 握手收敛：新端 {"type":"hello","status":...} 上报自身状态，若与服务端状态不同则更新并广播给其他端，
 *      随后下发 {"action":"sync","status":...,"clients":N} 全量快照；
 *   5. 同端口托管 Web/PWA 端（GET / → web/index.html）与健康检查（GET /health），手机浏览器直接打开即可用。
 *
 * 启动：node server/server.js        （或 cd server && npm install && npm start）
 */

const http = require('http');
const fs = require('fs');
const path = require('path');
const os = require('os');
const crypto = require('crypto');
const { WebSocketServer, WebSocket } = require('ws');

const PORT = Number(process.env.PORT || 8080);
const HOST = process.env.HOST || '0.0.0.0';
const WEB_INDEX = path.resolve(__dirname, '..', 'web', 'index.html');

/** 超过该时长未收到任何消息（含 ping）视为半开连接，主动 terminate */
const CLIENT_TIMEOUT_MS = 65_000;
const SWEEP_INTERVAL_MS = 15_000;

/** 当前岛状态（服务端保存最近一次确认的状态，作为新端接入时的快照） */
let islandState = 'collapsed';

/** ws -> { id, lastSeenAt, remote } */
const clients = new Map();

// ------------------------------------------------------------------ 工具函数

function log(...args) {
  const ts = new Date().toISOString().slice(11, 23);
  console.log(`[${ts}]`, ...args);
}

function normalizeStatus(status) {
  return status === 'expanded' || status === 'collapsed' ? status : null;
}

function sendJson(ws, payload) {
  if (ws.readyState !== WebSocket.OPEN) return false;
  try {
    ws.send(JSON.stringify(payload));
    return true;
  } catch (err) {
    log('send failed:', err.message);
    return false;
  }
}

function broadcast(payload, exceptWs) {
  const raw = JSON.stringify(payload);
  for (const ws of clients.keys()) {
    if (ws === exceptWs) continue;
    if (ws.readyState !== WebSocket.OPEN) continue;
    try {
      ws.send(raw);
    } catch (err) {
      log('broadcast failed:', err.message);
    }
  }
}

function lanAddresses() {
  const result = [];
  const interfaces = os.networkInterfaces();
  for (const name of Object.keys(interfaces)) {
    for (const info of interfaces[name] || []) {
      if (info.family === 'IPv4' && !info.internal) result.push(info.address);
    }
  }
  return result;
}

// ------------------------------------------------------------------ HTTP：托管 Web 端 + 健康检查

const server = http.createServer((req, res) => {
  let pathname = '/';
  try {
    pathname = new URL(req.url, 'http://localhost').pathname;
  } catch (_) {
    pathname = '/';
  }

  if (req.method === 'GET' && pathname === '/health') {
    const body = JSON.stringify({
      ok: true,
      status: islandState,
      clients: clients.size,
      uptimeSec: Math.round(process.uptime()),
    });
    res.writeHead(200, {
      'Content-Type': 'application/json; charset=utf-8',
      'Access-Control-Allow-Origin': '*',
      'Cache-Control': 'no-store',
    });
    res.end(body);
    return;
  }

  // Web/PWA 端直接由同端口提供：手机浏览器访问 http://<电脑IP>:8080 即可
  if (req.method === 'GET' && (pathname === '/' || pathname === '/index.html')) {
    fs.readFile(WEB_INDEX, (err, data) => {
      if (err) {
        res.writeHead(404, { 'Content-Type': 'text/plain; charset=utf-8' });
        res.end('web/index.html not found');
        return;
      }
      res.writeHead(200, {
        'Content-Type': 'text/html; charset=utf-8',
        'Cache-Control': 'no-cache',
      });
      res.end(data);
    });
    return;
  }

  res.writeHead(404, { 'Content-Type': 'text/plain; charset=utf-8' });
  res.end('Not Found. Try GET / (Web 端) or GET /health');
});

// ------------------------------------------------------------------ WebSocket 同步逻辑

const wss = new WebSocketServer({ server, maxPayload: 16 * 1024 });

wss.on('connection', (ws, req) => {
  const id = crypto.randomBytes(2).toString('hex');
  const info = { id, lastSeenAt: Date.now(), remote: req.socket.remoteAddress || '-' };
  clients.set(ws, info);
  log(`+ client ${id} (${info.remote}) online=${clients.size}`);

  // 握手：分配 id + 下发当前全量快照
  sendJson(ws, { type: 'hello', id, clients: clients.size });
  sendJson(ws, { action: 'sync', status: islandState, clients: clients.size });

  ws.on('message', (raw) => {
    info.lastSeenAt = Date.now();
    let msg;
    try {
      msg = JSON.parse(raw.toString());
    } catch (_) {
      return; // 非法 JSON 直接忽略
    }
    if (!msg || typeof msg !== 'object') return;

    if (msg.type === 'ping') {
      sendJson(ws, { type: 'pong', ts: Date.now() });
      return;
    }
    if (msg.type === 'hello') {
      handleHello(ws, info, msg);
      return;
    }
    if (msg.action === 'toggle') {
      applyState(msg.status, info, ws);
    }
  });

  ws.on('close', () => {
    clients.delete(ws);
    log(`- client ${id} closed, online=${clients.size}`);
  });

  ws.on('error', (err) => {
    log(`! client ${id} error: ${err.message}`);
  });
});

/** 新端握手：把它上报的自身状态纳入服务端，若与其他端不一致则广播纠正；最后只给它发快照 */
function handleHello(ws, info, msg) {
  const status = normalizeStatus(msg.status);
  if (status && status !== islandState) {
    islandState = status;
    log(`state -> ${islandState} (adopted from hello ${info.id}) online=${clients.size}`);
    broadcast({ action: 'toggle', status: islandState, from: info.id, ts: Date.now() }, ws);
  }
  sendJson(ws, { action: 'sync', status: islandState, clients: clients.size });
}

/** 本地切换后广播：状态未变化时仅回一份 sync 给发送方确认，不产生无意义广播 */
function applyState(rawStatus, info, senderWs) {
  const status = normalizeStatus(rawStatus);
  if (!status) return;
  if (status === islandState) {
    sendJson(senderWs, { action: 'sync', status: islandState, clients: clients.size });
    return;
  }
  islandState = status;
  log(`state -> ${islandState} by ${info.id} online=${clients.size}`);
  // 不回送给发送方，避免其重复动画（客户端也有状态去重，双保险）
  broadcast({ action: 'toggle', status: islandState, from: info.id, ts: Date.now() }, senderWs);
}

// ------------------------------------------------------------------ 半开连接清理

const sweeper = setInterval(() => {
  const now = Date.now();
  for (const [ws, info] of clients) {
    if (now - info.lastSeenAt > CLIENT_TIMEOUT_MS) {
      log(`! client ${info.id} timeout ${now - info.lastSeenAt}ms, terminating`);
      clients.delete(ws);
      try {
        ws.terminate();
      } catch (_) {
        /* ignore */
      }
    }
  }
}, SWEEP_INTERVAL_MS);
if (typeof sweeper.unref === 'function') sweeper.unref();

// ------------------------------------------------------------------ 启动 / 退出

server.listen(PORT, HOST, () => {
  log(`Dynamic Island sync server listening on ws://${HOST}:${PORT}`);
  log(`Web 端: http://localhost:${PORT}`);
  for (const ip of lanAddresses()) {
    log(`  局域网 Web 端:   http://${ip}:${PORT}`);
    log(`  局域网 Android:  ws://${ip}:${PORT}`);
  }
  log('等待客户端连接…（Ctrl+C 退出）');
});

server.on('error', (err) => {
  if (err.code === 'EADDRINUSE') {
    console.error(`[FATAL] 端口 ${PORT} 已被占用，请关闭占用进程或使用 PORT=8081 node server/server.js`);
  } else {
    console.error('[FATAL] server error:', err);
  }
  process.exit(1);
});

function shutdown(signal) {
  log(`${signal} received, shutting down…`);
  clearInterval(sweeper);
  for (const ws of clients.keys()) {
    try {
      ws.close(1001, 'server shutting down');
    } catch (_) {
      /* ignore */
    }
  }
  wss.close(() => {
    server.close(() => process.exit(0));
  });
  setTimeout(() => process.exit(0), 1500).unref();
}

process.on('SIGINT', () => shutdown('SIGINT'));
process.on('SIGTERM', () => shutdown('SIGTERM'));
