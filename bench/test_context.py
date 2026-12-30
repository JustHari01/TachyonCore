"""Synthetic fixtures for the reporting boundary only. They are never a performance result."""
import hashlib, unittest
from pathlib import PurePosixPath
from unittest.mock import patch
import summarize_context as report

class VirtualPath(PurePosixPath):
    def resolve(self):return self

def encode(v):
    return hashlib.sha256(report.json.dumps(v,sort_keys=True).encode("utf-8")).hexdigest()

class ResultEvidence(unittest.TestCase):
    def test_budget_and_external_screen(self):
        t=[50000000,49999999,50000001,50025000,18000000]*44
        x=report.tail(t)
        self.assertEqual(x["aboveMs"]["50"],88)
        self.assertEqual(x["longestAdjacentOver50"],2)
        self.assertEqual(x["excessNsOver50"],44*25001)
        self.assertEqual(x["upperQuantileNs"]["99"],50025000)
        self.assertEqual(x["firstMaxIndex"],3)
        a=dict(estimatedOutsideCpuShare=.04,intervalSamples=47,sampleIntervalSeconds=11.75,uptimeMs=12000)
        self.assertFalse(report.environment(a,a)["flags"])
        for b in ({"estimatedOutsideCpuShare":.130},{"intervalSamples":1},{"sampleIntervalSeconds":1},{"estimatedOutsideCpuShare":-.1}):
            self.assertTrue(report.environment(a,{**a,**b})["flags"])
        with self.assertRaises(AssertionError):report.tail([1000,0,1000])
        with self.assertRaises(AssertionError):report.tail([1000,True,1000])

    def test_reversed_order_and_raw_retention(self):
        root=VirtualPath("/owned")
        b=root/"20000101T000000Z-aaaaaaaa"
        mem={}
        labels=["before","candidate"]
        positions=("before","candidate","candidate","before")
        def h(p):return encode(mem[p])
        summary=dict(kind="timing",completed=True,rawRequested=True,samplesRequested=20,invariantChecks={"x":True})
        mem[b/"summary.json"]=summary
        obs=dict(loader="neoforge",scenario="hotspot",before="before",after="candidate",summarySha256=h(b/"summary.json"),
                 pairedRounds=2,nativeGameplayPolicy="native-order-v1",timingCaveat="Synthetic proof only.",invariants={"x":True},
                 variants={k:[[dict(file="f",sha256="h")]] for k in labels},
                 hostLoadSamples=[{},{}],matchedHotspotStallsOver50ms=[dict(variants={}),dict(variants={})],
                 metrics=[dict(metric="Avg MSPT",unit="ms",pairs=[[2.,1.],[1.,2.]],directionObserved="mixed/tied"),
                          dict(metric="Chunk burst",unit="chunk/s",status="NOT MEASURED")])
        mem[b/"paired-before-to-candidate.json"]=obs
        for i,k in enumerate(positions):
            ix=i//2
            p=b/f"r{ix+1:02d}-{k}"
            r=dict(hotspotTickNanos=[1_000_000]*20,hotspot100pP50Mspt=1.,hotspot100pP95Mspt=1.,hotspot100pP99Mspt=1.,
                   codecInputPayloadSha256="a"*64,codecTotalInputBytes=100)
            m=dict(label=k,state="passed",mods=[dict(file="f",sha256="h")],exitCode=0,instrumentedProfile=False,
                   diagnosticDispatchCanary=False,diagnosticInteractions=False,startedAt=f"2000-01-01T0{i}:00:00+00:00",
                   elapsedSecondsWholeRun=40,hotspotResources=dict(estimatedOutsideCpuShare=.14 if i==1 else .04,
                   intervalSamples=47,sampleIntervalSeconds=11.75,uptimeMs=12000))
            mem[p/"report.json"]=r
            mem[p/"manifest.json"]=m
            mem[p/"independent-replay.json"]=dict(run=p.name,hotspotResources=m["hotspotResources"],
                hashes={"report.json":h(p/"report.json"),"manifest.json":h(p/"manifest.json")})
            obs["hostLoadSamples"][ix][k]=m["hotspotResources"]
            obs["matchedHotspotStallsOver50ms"][ix]["variants"][k]=dict(nTicks=20,countOver50ms=0,maxMs=1.)
        with patch.multiple(report,RUNS=root,sha=h,replay_pair=lambda p,*args:h(p),read=mem.__getitem__,once=mem.__setitem__,write_text_once=mem.__setitem__):
            with patch("builtins.print"):report.analyze(b,*labels)
            q=mem[b/"context-before-to-candidate.json"]
            self.assertTrue(q["contextCautions"])
            self.assertEqual(q["metrics"][0]["pairs"],[[2.,1.],[1.,2.]])
            self.assertEqual(q["metrics"][1]["reading"],"not measured")
            self.assertTrue(q["nonRanking"])
            mem[b/"r01-before"/"report.json"]["hotspotTickNanos"][0]+=1
            with self.assertRaises(AssertionError):report.analyze(b,*labels)
