'use strict';

// External Zero-Observer TCP Bot Fleet for MC 1.21.1 (Vanilla, NeoForge, Fabric, Moonrise, C2ME, Lithium, TachyonCore).
// Accepts 0x27 map_chunk packets both inside AND outside 0x0d/0x0c chunk batches so Moonrise works cleanly.
const fs = require('node:fs');
const path = require('node:path');
const {performance} = require('node:perf_hooks');

const port = Number.parseInt(process.argv[2], 10);
const botCount = Number.parseInt(process.argv[3] || '24', 10);
const holdSec = Number.parseInt(process.argv[4] || '35', 10);
const outJson = process.argv[5];
const readySignalFile = process.argv[6];

if (!Number.isInteger(port) || port < 1024 || port > 65535 || !outJson) {
  console.error('Usage: node arena_tcp_bots.cjs <port> <botCount> <holdSec> <outJson> [readySignalFile]');
  process.exit(2);
}

const dep = path.join(__dirname, 'cache', 'tcp-client-v1.68.0', 'node_modules', 'minecraft-protocol');
require('./recipe_protocol_767.cjs').applyLocalRecipeRegistry();
const mc = require(dep);
const delay = ms => new Promise(r => setTimeout(r, ms));

const bots = [];
const errors = [];
let ending = false;

function spawnBot(i) {
  const name = 'ArenaBot' + String(i).padStart(2, '0');
  const started = performance.now();
  const state = {
    name,
    login: false,
    position: false,
    chunks: 0,
    x: 0,
    y: 72,
    z: 0,
    movesSent: 0,
    keepAlives: 0,
    playLoginMs: -1,
    firstChunkMs: -1,
    chunk25Ms: -1,
  };
  const client = mc.createClient({
    host: '127.0.0.1',
    port,
    username: name,
    auth: 'offline',
    version: '1.21.1',
  });
  bots.push({client, state, started});

  // NeoForge 21.1.227 configuration ping/pong handshake
  client.on('ping', ({id}) => {
    try { client.write('pong', {id}); } catch (_) {}
  });
  // Accept chunk batch acks when server uses 0x0d/0x0c, without failing when Moonrise sends 0x27 standalone
  client.on('chunk_batch_finished', () => {
    try { client.write('chunk_batch_received', {chunksPerTick: 16.0}); } catch (_) {}
  });
  client.on('login', () => {
    state.login = true;
    state.playLoginMs = performance.now() - started;
  });
  client.on('position', p => {
    state.position = true;
    if (typeof p.x === 'number') state.x = p.x;
    if (typeof p.y === 'number') state.y = p.y;
    if (typeof p.z === 'number') state.z = p.z;
    if (Number.isInteger(p.teleportId)) {
      try { client.write('teleport_confirm', {teleportId: p.teleportId}); } catch (_) {}
    }
  });
  client.on('keep_alive', () => {
    state.keepAlives++;
  });
  client.on('map_chunk', () => {
    state.chunks++;
    const elapsed = performance.now() - started;
    if (state.firstChunkMs < 0) state.firstChunkMs = elapsed;
    if (state.chunks === 25 && state.chunk25Ms < 0) state.chunk25Ms = elapsed;
  });
  client.on('error', e => {
    if (!ending) errors.push(`${name}: ${String(e)}`);
  });
  client.on('end', why => {
    if (!ending) errors.push(`${name}: early close (${why})`);
  });
}

async function main() {
  const t0 = performance.now();
  // Staggered burst join (24 bots in ~600ms)
  for (let i = 0; i < botCount; i++) {
    spawnBot(i);
    if (i % 4 === 3) await delay(80);
  }

  const readyDeadline = performance.now() + 45_000;
  while (performance.now() < readyDeadline) {
    if (bots.every(b => b.state.login && b.state.position && b.state.chunks >= 25)) {
      break;
    }
    await delay(100);
  }
  const allReadyMs = performance.now() - t0;
  const readyCount = bots.filter(b => b.state.login && b.state.position && b.state.chunks >= 25).length;

  if (readySignalFile) {
    fs.writeFileSync(readySignalFile, JSON.stringify({readyCount, botCount, allReadyMs}), 'utf8');
  }

  // Gently orbit bots during the hold window to keep chunk trackers, TemptGoal, collisions & packets active
  const holdEnd = performance.now() + holdSec * 1000;
  let step = 0;
  while (performance.now() < holdEnd) {
    step++;
    const angle = (step * 0.15) % (Math.PI * 2);
    for (let i = 0; i < bots.length; i++) {
      const b = bots[i];
      if (b.client.state === mc.states.PLAY && b.state.position) {
        const radius = 1.5 + (i % 6) * 0.6;
        const nx = b.state.x + Math.cos(angle + i) * 0.08 * radius;
        const nz = b.state.z + Math.sin(angle + i) * 0.08 * radius;
        try {
          b.client.write('position', {x: nx, y: b.state.y, z: nz, onGround: true});
          b.state.movesSent++;
        } catch (_) {}
      }
    }
    await delay(250);
  }

  ending = true;
  const summary = {
    botCount,
    readyCount,
    allReadyMs: Number(allReadyMs.toFixed(2)),
    totalChunksReceived: bots.reduce((a, b) => a + b.state.chunks, 0),
    minChunksPerBot: Math.min(...bots.map(b => b.state.chunks)),
    totalMovesSent: bots.reduce((a, b) => a + b.state.movesSent, 0),
    medianPlayLoginMs: median(bots.map(b => b.state.playLoginMs).filter(v => v >= 0)),
    medianChunk25Ms: median(bots.map(b => b.state.chunk25Ms).filter(v => v >= 0)),
    errorCount: errors.length,
    errors: errors.slice(0, 10),
  };
  for (const b of bots) {
    try { b.client.end('arena_done'); } catch (_) {}
  }
  fs.writeFileSync(outJson, JSON.stringify(summary, null, 2) + '\n', 'utf8');
  // Flush clean TCP FIN packets before exiting so Windows Winsock does not emit 24 RST errors
  await delay(150);
  process.exit(readyCount === botCount && errors.length === 0 ? 0 : 1);
}

function median(arr) {
  if (!arr.length) return -1;
  const s = [...arr].sort((a, b) => a - b);
  const m = Math.floor(s.length / 2);
  return Number((s.length % 2 ? s[m] : (s[m - 1] + s[m]) / 2).toFixed(2));
}

main().catch(err => {
  console.error(err);
  process.exit(1);
});
