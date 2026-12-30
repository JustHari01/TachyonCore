"""Proof fixtures contain no game data and perform no launches."""
import json,unittest
from audit_frontier import parse_observations,SEED,TEMPLATE,TARGETS,PHASES,canonical

def fixture():
    conf=dict(order='A',seed=SEED,backgroundWorkers=1,templateSha256=TEMPLATE,
              requests=TARGETS,featureTraceUnion=[119,137,122,140],featureTraceCenter=[120,139],
              worldTime=1234,tick=1)
    stages=[dict(stage=phase,tick=1,worldTime=1234,encoding='v1-y-z-x-name-state-nul',
        chunks=[dict(x=x,z=z,minY=-64,blockCells=24*4096,quartBiomeCells=24*64,
          blocksSha256='a'*64,biomesSha256='f'*64,status="minecraft:"+phase.lower()) for x,z in TARGETS])
          for phase in PHASES]
    events=[dict(seq=2*i+j+1,phase='FEATURES',edge=edge,x=x,z=z,thread='fixture',witnessHalo=True)
            for i,(x,z) in enumerate(TARGETS) for j,edge in enumerate(('enter','return'))]
    result=dict(ok=True,order='A',seed=SEED,state="CAPTURED",forcedVanilla=True,completed=4,
                stageRecords=len(stages),traceEvents=len(events),shutdown="requested")
    return [('CONFIG',conf)]+[('STAGE',v) for v in stages]+[('TRACE',v) for v in events]+[('RESULT',result)]

def render(rows):
    return '\n'.join('[TachyonFrontierProbe] '+kind+' '+json.dumps(item) for kind,item in rows)

class IsolatedFrontierTest(unittest.TestCase):
    def test_missing_or_ambiguous_stage_cannot_certify(self):
        fixture_text=render(fixture())
        self.assertEqual(parse_observations(fixture_text,'A')['probe']['seed'],SEED)
        for i,k,value in [(0,'seed',0),(0,'templateSha256','fake'),(1,'tick',0),(1,'stage','FULL'),
                          (4,'edge','return'),(7,'thread','other'),(4,'seq',2),
                          (-1,'completed',0),(-1,'forcedVanilla',False),(-1,'ok',False)]:
            rows=fixture()
            rows[i][1][k]=value
            with self.subTest(k=k),self.assertRaises((ValueError,AssertionError,KeyError)):
                parse_observations(render(rows),'A')

    def test_palette_order_is_not_block_difference(self):
        air={'Name':'minecraft:air'}
        stone={'Name':'minecraft:stone'}
        before=dict(Y=0,biomes=dict(palette=['minecraft:river']),block_states=dict(palette=[air,stone],data=[0]*256))
        after={**before,'block_states':dict(palette=[stone,air],data=[0x1111111111111111]*256)}
        def chunk(s):
            return dict(xPos=120,zPos=139,DataVersion=3955,Status='minecraft:full',sections=[{**s,'Y':y} for y in range(-4,20)])
        self.assertEqual(canonical(chunk(before)),canonical(chunk(after)))
        after['block_states']['data'][0]=0x1111111111111110
        self.assertNotEqual(canonical(chunk(before))['blocksSha256'],canonical(chunk(after))['blocksSha256'])
        self.assertEqual(canonical(chunk(before))['biomesSha256'],canonical(chunk(after))['biomesSha256'])
