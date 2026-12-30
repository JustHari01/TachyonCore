import unittest
from audit_fullqueue import timing, lighting
from run import verify_worker_and_poi

def trace(width):
    origin=120
    rows=[]
    for i in range(16):
        t=100*(i//width)+3*(i%width)
        rows.append(dict(index=i,x=origin+i//4,z=origin+i%4,initialStage="minecraft:features",
             stageAtInvoke="minecraft:features",invokeNanos=t,returnNanos=t+1,callbackNanos=t+50,
             ownerObservedNanos=t+51,callbackThread="Server thread",doneOnReturn=False,pendingAfterAdmission=i%width+1))
    return dict(scope="one owner tick; fixed residence before native FULL promotion; no players",
        entryPoint="ServerChunkCache.getChunkFutureMainThread",width=width,worldTime=105,gameTick=1,
        targetCount=16,invocations=16,completed=16,targets=rows,peakActuallyPending=width,
        initialWavePending=width,ownerQueuePolls=100,ownerQueueProgressPolls=99,idleParks=1,idleParkWallNanos=1,
        elapsedNanos=400,lastCallbackNanos=rows[-1]['callbackNanos'],deadlineNanos=25_000_000_000)

class NativePromotionTests(unittest.TestCase):
    def test_anti_serialization_guard(self):
        for width in (4,16):
            q=trace(width)
            timing(q,width,120)
            q["peakActuallyPending"]=q["initialWavePending"]=1
            for t in q["targets"]:t["pendingAfterAdmission"]=1
            with self.assertRaises(AssertionError):timing(q,width,120)
    def test_reject_early_admission_wrong_coordinate_and_preloaded_full(self):
        for k,v in (("x",2),("stageAtInvoke","minecraft:full"),("callbackNanos",10099),("ownerObservedNanos",135)):
            q=trace(4)
            q["targets"][0][k]=v
            with self.assertRaises(AssertionError):timing(q,4,120)
    def test_saved_light_guard(self):
        data=dict(isLightOn=1,sections=[dict(Y=-2,SkyLight=bytes(2048),BlockLight=bytes(2048))])
        before=lighting(data)
        data["sections"][0]["BlockLight"]=bytes([1])*2048
        self.assertNotEqual(lighting(data),before)
        data["sections"][0]["BlockLight"]=bytes(1024)
        with self.assertRaises(AssertionError):lighting(data)
    def test_section_proof_fail_closed(self):
        for mode in ("active","observer"):
            with self.assertRaisesRegex(ValueError,"callback order"):
                verify_worker_and_poi(dict(sectionOrderChecked=True),"",[],True,mode)
            with self.assertRaisesRegex(ValueError,"callback order"):
                verify_worker_and_poi(dict(sectionOrderChecked=False),"[TachyonSectionOrderCanary] invalid",[],False,mode)
