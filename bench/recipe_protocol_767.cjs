'use strict';
// Local synthetic 1.21.1 client only. No edits to node_modules or to server data.
// Cross-checked against the installed official server's RecipeSerializer.<clinit>
// and the actual full packet saved by the observer on 2026-12-17.
const path = require('node:path');
const modules = path.join(__dirname,'cache','tcp-client-v1.68.0','node_modules');
function applyLocalRecipeRegistry() {
  const data=require(path.join(modules,'minecraft-data'))('1.21.1');
  if(data.version.version!==767) throw new Error('unverified game protocol');
  const recipe=data.protocol.play.toClient.types.packet_declare_recipes;
  const fields=recipe[1][0].type[1].type[1];
  const type=fields.find(x=>x.name==='type').type[1];
  const ids=type.mappings;
  if(Object.keys(ids).length!==24 || ids[11]!=='minecraft:crafting_special_banneraddpattern'
       || ids[12]!=='minecraft:crafting_special_shielddecoration'
       || ids[16]!=='minecraft:smelting' || ids[23]!=='minecraft:crafting_decorated_pot') {
    throw new Error('unrecognized client recipe mapping; review pin before adapting');
  }
  // Registry id 11 in Minecraft 1.21.1 is shielddecoration. The local dependency
  // lists an extra removed serializer, shifting 11..22 by one and dropping the packet.
  type.mappings=Object.fromEntries(Object.values(ids).filter((_,i)=>i!==11).map((id,i)=>[i,id]));
}
module.exports={applyLocalRecipeRegistry};

if(require.main===module) {
  const fs=require('node:fs');
  const sha='90ae4f12d2911be371467ca68cd72d5b973c8ef36d3cefe1f1da0b0fdcc97424';
  const payload=fs.readFileSync(path.join(__dirname,'runs','tcp-smoke-20261217T045946Z-1b81a00b','partial-'+sha+'.bin'));
  if(require('node:crypto').createHash('sha256').update(payload).digest('hex')!==sha) throw new Error('capture changed');
  applyLocalRecipeRegistry();
  const mc=require(path.join(modules,'minecraft-protocol'));
  const d=mc.createDeserializer({version:'1.21.1',state:mc.states.PLAY});
  const packet=d.parsePacketBuffer(payload);
  const recipes=packet.data.params.recipes;
  if(packet.data.name!=='declare_recipes' || packet.metadata.size!==payload.length || recipes.length!==1290 ||
     new Set(recipes.map(x=>x.name)).size!==1290) throw new Error('partial or non-unique recipe decode');
  const s=mc.createSerializer({version:'1.21.1',state:mc.states.PLAY,isServer:true});
  if (!s.createPacketBuffer(packet.data).equals(payload)) throw new Error('roundtrip differs');
  console.log(JSON.stringify({protocol:767,sha,bytes:payload.length,uniqueRecipes:recipes.length,roundTrip:'byte-identical'}));
}
