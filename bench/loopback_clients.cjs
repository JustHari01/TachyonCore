'use strict';

// Deliberately supports only the process-owned, bounded 127.0.0.1 smoke fixture.
const fs = require('node:fs');
const path = require('node:path');
const {createHash} = require('node:crypto');
const {performance} = require('node:perf_hooks');
const run = fs.realpathSync(process.argv[2]);
const localRuns = fs.realpathSync(path.join(__dirname, 'runs'));
if (path.dirname(run) !== localRuns || !path.basename(run).startsWith('tcp-smoke-')) throw new Error('invalid fixture path');
const manifest = JSON.parse(fs.readFileSync(path.join(run,'manifest.json')));
if (manifest.state !== 'ready-for-local-clients' || manifest.host !== '127.0.0.1'
    || !Number.isInteger(manifest.port) || manifest.port < 1024 || manifest.port > 65535
    || manifest.clients !== 8 || manifest.gameVersion !== '1.21.1') throw new Error('unowned fixture endpoint');
process.kill(manifest.javaPid,0);
const dep = path.join(__dirname,'cache','tcp-client-v1.68.0','node_modules','minecraft-protocol');
if (require(path.join(dep,'package.json')).version !== '1.68.0') throw new Error('incorrect pinned client package');
require('./recipe_protocol_767.cjs').applyLocalRecipeRegistry();
const mc = require(dep);
const delay = ms => new Promise(r => setTimeout(r,ms));
const rows = [];
let ending=false;
let failures=[];
const fullView=manifest.initialViewProof==='VIEW4_FULL_109';
const echoProbe=manifest.echoProtocol==='PLAY_ECHO_V1';
if (echoProbe && !fullView) throw new Error('echo requires complete world delivery');
const probeId=(i,step)=>0x5a43000000000000n+(BigInt(i)<<8n)+BigInt(step);
const expectedView=new Set();
for(let x=-5;x<=5;x++) for(let z=-5;z<=5;z++){
  // Pinned ChunkTrackingView.isWithinDistance(0,0,4,x,z,true), strict outer radius.
  const a=Math.max(0,Math.abs(x)-1),b=Math.max(0,Math.abs(z)-1);
  if(Math.min(a,b)**2+Math.max(0,Math.max(a,b)-1)**2<16) expectedView.add(x+','+z);
}
if(expectedView.size!==109) throw new Error('view contract');

function begin(i) {
  const name = 'TCNet' + String(i).padStart(2,'0');
  const started = performance.now();
  const data = {name, login:false, position:false, chunks:0, movesSent:0, receivedPackets:0,
    configurationPongs:[], acknowledgedBatches:[], teleportsAcknowledged:0, states:[], uniqueRecipes:0};
  const client=mc.createClient({host:'127.0.0.1',port:manifest.port,username:name,auth:'offline',version:'1.21.1',
    profilesFolder:path.join(run,'unused-offline-credentials')});
  const seen=new Set();
  if(fullView) data.viewFrames=[];
  if(echoProbe) data.echo=[];
  rows.push({client,data,seen,started});
  if(echoProbe) client.on('ping_response', ({id})=>{
    const stamp=performance.now()-started;
    const identity=BigInt(id).toString();
    const row=data.echo.find(v=>v.sentId===identity);
    if(client.state!==mc.states.PLAY || !row || row.receivedMs!==undefined || !(stamp>row.sentMs)){
      failures.push(name+': late, unknown or repeated PLAY echo');
      return;
    }
    row.receivedMs=stamp;
    row.receivedId=identity;
    row.roundTripMs=stamp-row.sentMs;
  });
  client.on('state', state => {
    data.states.push(state);
    // FullPacketParser logs but drops PartialReadError without emitting 'error'.
    // Capture the exact bounded local payload so failures can be replayed offline.
    const parser=client.deserializer;
    const parse=parser.parsePacketBuffer.bind(parser);
    parser.parsePacketBuffer = buffer => {
      try {
        const result=parse(buffer);
        if(result.metadata.size!==buffer.length) throw new Error('non-exhaustive decode');
        return result;
      } catch (err) {
        const digest=createHash('sha256').update(buffer).digest('hex');
        const file=path.join(run,'partial-'+digest+'.bin');
        if(buffer.length<=1024*1024 && !fs.existsSync(file)) fs.writeFileSync(file,buffer,{flag:'wx'});
        failures.push(name+': '+state+' packet #'+buffer[0]+' len='+buffer.length+' sha256='+digest);
        throw err;
      }
    };
  });
  // NeoForge 21.1.227 sends ClientboundPing(0) after the optional channel query.
  // The server configuration listener waits for ServerboundPong(0) to continue.
  // This is not a keep-alive, and minecraft-protocol@1.68.0 does not echo it.
  client.on('ping', ({id}) => {
    if(client.state===mc.states.CONFIGURATION) data.configurationPongs.push(id);
    client.write('pong',{id});
  });
  client.on('chunk_batch_finished', ({batchSize}) => {
    data.acknowledgedBatches.push(batchSize);
    client.write('chunk_batch_received',{chunksPerTick: 10.0});
  });
  client.on('connect', () => {
    if (client.socket.remoteAddress !== '127.0.0.1' || client.socket.remotePort !== manifest.port)
      failures.push(name + ' remote endpoint mismatch');
    data.connectedMs=performance.now()-started;
  });
  client.on('login', () => {data.login=true; data.playLoginMs=performance.now()-started;});
  client.on('declare_recipes', ({recipes}) => {
    data.uniqueRecipes=new Set(recipes.map(x=>x.name)).size;
    if(data.uniqueRecipes!==recipes.length) failures.push(name+': duplicate recipes');
  });
  client.on('position', p => {
    data.position=true;
    if (Number.isInteger(p.teleportId)) {
      client.write('teleport_confirm',{teleportId:p.teleportId});
      data.teleportsAcknowledged++;
    }
  });
  client.on('packet', (_packet, meta, body, rawPacket) => {
    if (meta.state==='play') data.receivedPackets++;
    if (meta.state==='play' && meta.name==='map_chunk') {
      data.chunks++;
      if(fullView){
        const key=_packet.x+','+_packet.z;
        const binary=_packet.chunkData;
        if(!expectedView.has(key)||seen.has(key)||!Buffer.isBuffer(binary)||binary.length<100
           ||!Buffer.isBuffer(rawPacket)||rawPacket.length<binary.length||rawPacket[0]!==0x27){
          failures.push(name+': unexpected chunk envelope '+key+' occurrence '+data.chunks);
          return;
        }
        seen.add(key);
        data.viewFrames.push({x:_packet.x,z:_packet.z,sectionLength:binary.length,
          sectionSha256:createHash('sha256').update(binary).digest('hex'),
          packetLength:rawPacket.length,packetSha256:createHash('sha256').update(rawPacket).digest('hex')});
        if(seen.size===109) data.viewCompleteMs=performance.now()-started;
      }
    }
  });
  client.on('error', e => { if (!ending) failures.push(name+': '+String(e)); });
  client.on('end', why => { if (!ending) failures.push(name+': early close '+why); });
}
function check() {
  if (failures.length) throw new Error(failures.join('; '));
}
async function main() {
  for(let i=0;i<manifest.clients;i++) {begin(i); await delay(100);}
  const readyBy=performance.now()+30_000;
  while(!rows.every(({client,data,seen})=>client.state===mc.states.PLAY && data.login && data.position && data.chunks>0
    && data.configurationPongs.includes(0) && data.acknowledgedBatches.some(n => n>0) && data.teleportsAcknowledged>0
    && (!fullView || (seen.size===109 && data.acknowledgedBatches.reduce((n,s)=>n+s,0)===109))
    && client.socket && !client.socket.destroyed)) {
    check();
    if (performance.now()>readyBy) throw new Error('did not receive eight PLAY admissions, positions and chunk packets');
    await delay(50);
  }
  // Hold the same center chunk throughout the initial rectangle and movement phase.
  const target = i => ({x:(fullView?1.5:0.5)+(i%4-1.5)*0.9,y:220,z:0.5+(Math.floor(i/4)-0.5)*0.9});
  for (let step=0;step<8;step++) {
    for (let i=0;i<rows.length;i++) {
      const {client,data,started}=rows[i];
      if(echoProbe && step===0) {
        data.beforeMovesMs=performance.now()-started;
        data.bytesReadBeforeMoves=client.socket.bytesRead;
        data.bytesWrittenBeforeMoves=client.socket.bytesWritten;
      }
      const p=target(i); p.x+=(step%2===0?0.07:0);
      client.write('position',{...p,onGround:true}); data.movesSent++;
      if(echoProbe) {
        // PLAY ping_request is distinct from the CONFIGURATION ping/pong exchange.
        // The native echo is not an acknowledgement of game-thread movement handling.
        const id=probeId(i,step);
        data.echo.push({step,sentId:id.toString(),sentMs:performance.now()-started});
        client.write('ping_request',{id});
      }
    }
    check();
    await delay(200);
  }
  check();
  if(echoProbe) {
    const deadline=performance.now()+5000;
    while(!rows.every(({data})=>data.echo.length===8 && data.echo.every(t=>t.receivedMs!==undefined))) {
      check();
      if(performance.now()>deadline) throw new Error('missing PLAY echo response(s)');
      await delay(20);
    }
    check();
  }
  const records=rows.map(({client,data},i)=>({...data,target:target(i),stillInPlay:client.state===mc.states.PLAY,
      bytesRead:client.socket.bytesRead,bytesWritten:client.socket.bytesWritten}));
  const temp=path.join(run,'client-evidence.tmp');
  fs.writeFileSync(temp,JSON.stringify({protocol:'minecraft-protocol@1.68.0',sameHost:true,realTcp:true,records},null,2),{flag:'wx'});
  fs.renameSync(temp,path.join(run,'client-evidence.json'));
  const verifyBy=performance.now()+25_000;
  while(!fs.existsSync(path.join(run,'stop-clients'))) {
    check();
    if(performance.now()>verifyBy) throw new Error('server-side movement receipt not received');
    await delay(100);
  }
}
main().catch(e=>{
  console.error(String(e));
  console.error(JSON.stringify(rows.map(({client,data})=>({...data,state:client.state}))));
  process.exitCode=1;
}).finally(()=>{
  ending=true;
  for(const {client} of rows) client.end('End of owned local smoke fixture');
  setTimeout(()=>{for(const {client} of rows) client.socket?.destroy()},250).unref();
});
