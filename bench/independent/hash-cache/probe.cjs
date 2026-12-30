"use strict";
/**
 * Offline direct-mapped-cache geometry probe, not a gameplay or timing test.
 * No libraries, no file I/O. Rerun with: node probe.cjs > replay.json
 * The low 11-bit slot is compared; full packed keys are never replaced by slots.
 * Every mode restarts the same signed xorshift32 sequence for matched comparisons.
 */
const SEED = 0x51A7C0DE;
const SAMPLES = 5000;
const MASK = 2047n;
const LETTERS = "ABCDEFGHIJKLMNOPQRSTUVWXYZabcdefghijklmnopqrstuvwxyz0123456789+/";
const u64 = x => BigInt.asUintN(64, x);

function pack(dim, x, z) {
  return u64(BigInt(x) << 32n) ^ BigInt.asUintN(32, BigInt(z))
    ^ u64(BigInt(dim) * 0x9E3779B97F4A7C15n);
}

function slots(key) {
  let v = u64((key ^ (key >> 33n)) * 0xFF51AFD7ED558CCDn);
  v ^= v >> 33n;
  let f = u64(v * 0xC4CEB9FE1A85EC53n);
  f ^= f >> 33n;
  return [Number(v & MASK), Number(f & MASK)];
}

function check(ok, label) {
  if (!ok) throw Error("failed assertion: " + label);
}

// Full key comparisons under 100 identical sweeps; no invalidations or epoch changes.
function replay(dim, x0, z0, secondHub) {
  const keys = [];
  for (const xoff of secondHub ? [0, 32] : [0]) {
    for (let x = x0 - 4; x <= x0 + 4; x++)
      for (let z = z0 - 4; z <= z0 + 4; z++) {
        const k = pack(dim, x + xoff, z);
        const lowGrid = Number((((k >> 32n) & 31n) << 6n) | (k & 63n));
        keys.push([k, ...slots(k), lowGrid]);
      }
  }
  const hits = [];
  const builds = [];
  for (let candidate = 1; candidate <= 3; candidate++) {
    const tag = Array(2048);
    let hit = 0;
    for (let pass = 0; pass < 100; pass++)
      for (const row of keys) {
        const i = row[candidate];
        if (tag[i] === row[0]) hit++;
        else tag[i] = row[0];
      }
    hits.push(hit);
    builds.push(100 * keys.length - hit);
  }
  return {dim,x0,z0,secondHub,requests:100 * keys.length,hits,builds};
}

function summarize(list) {
  const sum = list.reduce((a,b) => a + b, 0);
  const sorted = list.slice().sort((a,b) => a - b);
  const q = p => sorted[Math.ceil(list.length*p) - 1];
  return {sum,mean:sum/list.length,p05:q(.05),p50:q(.50),p95:q(.95)};
}

// Exact sufficient statistic for one repeated fixed-order sweep of distinct keys:
// only a direct-map slot carrying ONE key hits on every subsequent sweep.
// All >=2 keys in a slot evict one another deterministically, all passes miss.
function experiment(mode) {
  let seed = SEED;
  function rng() {
    seed ^= seed << 13; seed ^= seed >>> 17; seed ^= seed << 5;
    return seed | 0;
  }
  const coord = () => ((rng() >>> 0) % 3600001) - 1800000;
  const counts = [new Uint16Array(2048), new Uint16Array(2048)];
  const before = [], after = [], delta = [];
  let worst = null, best = null, minCandidate = null, width = 0;
  let win = 0, tie = 0, loss = 0, n = 0, pairs = "";
  function add(dim, x, z) {
    const [i,j] = slots(pack(dim,x,z));
    counts[0][i]++; counts[1][j]++; n++;
  }
  function grid(dim, cx, cz, radius=4, stride=1) {
    for (let i=-radius; i<=radius; i++)
      for (let j=-radius; j<=radius; j++) add(dim, cx+i*stride, cz+j*stride);
  }
  for (let t=0; t<SAMPLES; t++) {
    counts[0].fill(0); counts[1].fill(0); n=0;
    const salt = rng(), x = coord(), z = coord();
    const dim = mode === "random9Positive" ? salt & 0x7fffffff : salt;
    switch (mode) {
      case "origin9": grid(dim,0,0); break;
      case "random9": case "random9Positive": grid(dim,x,z); break;
      case "random17": grid(dim,x,z,8); break;
      case "translated32": grid(dim,x,z); grid(dim,x+32,z); break;
      case "translated64": grid(dim,x,z); grid(dim,x,z+64); break;
      case "hubs8":
        for(let i=-48;i<=48;i+=48) for(let j=-48;j<=48;j+=48)
          if(i || j) grid(dim,x+i,z+j);
        break;
      case "stride": grid(dim,x,z,4,512); break;
      case "line": for(let i=-40;i<=40;i++) add(dim,x+i,z); break;
      case "spread": {
        const seen = new Set();
        while (seen.size < 81) {
          const j=coord(), k=coord(), id=j*4000000+k;
          if (seen.has(id)) continue;
          seen.add(id); add(dim,j,k);
        }
        break;
      }
      default: throw Error(mode);
    }
    const [old, now] = counts.map(c => {
      let singles=0;
      for (let i=0;i<c.length;i++) if (c[i]===1) singles++;
      return singles;
    });
    const d=now-old;
    const rec={t,dim,x:mode==="origin9"?0:x,z:mode==="origin9"?0:z,old,now,d};
    if (worst===null || d<worst.d) worst=rec;
    if (best===null || d>best.d) best=rec;
    if (minCandidate===null || now<minCandidate.now) minCandidate=rec;
    if (d>0) win++; else if (d<0) loss++; else tie++;
    before.push(old); after.push(now); delta.push(d);
    // Compact lossless raw pairs, trial order. N+1 is the radix of a count.
    width = Math.ceil(Math.log2((n+1)*(n+1))/6);
    const pair = old*(n+1)+now;
    for (let i=width-1;i>=0;i--) pairs+=LETTERS[(pair >>> (6*i))&63];
  }
  check(pairs.length===width*SAMPLES, "packed length");
  for(let t=0;t<SAMPLES;t++) {
    let p=0;
    for(let j=0;j<width;j++) p=p*64+LETTERS.indexOf(pairs[t*width+j]);
    check(Math.floor(p/(n+1))===before[t] && p%(n+1)===after[t], "packed pair "+t);
  }
  return {mode,n,width,baseline:summarize(before),candidate:summarize(after),
    difference:summarize(delta),win,tie,loss,worst,best,minCandidate,pairs};
}

const controls=[replay(2,0,0,false),replay(11,0,0,false),
  replay(79639366,0,0,false),replay(-94472740,145438,796921,false),
  replay(2,0,0,true)];
check(controls[0].hits[0]===5742 && controls[1].hits[0]===7623, "synthetic baseline");
check(controls[2].hits[0]===8019 && controls[2].hits[1]===7029, "positive counterexample");
check(controls[3].hits[0]===8019 && controls[3].hits[1]===6633, "translated counterexample");
check(controls[4].hits[2]===0, "discarded low grid aliases");
const results=["origin9","random9","random9Positive","random17","translated32",
  "translated64","hubs8","spread","stride","line"].map(experiment);
const output={seed:SEED,samplesPerMode:SAMPLES,slots:2048,
  controlsOrder:["baseline","candidate","discardedLowGrid"],controls,alphabet:LETTERS,results};
console.log(JSON.stringify(output));
