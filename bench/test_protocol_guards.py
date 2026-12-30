"""Negative fixtures, never used as evidence of game execution."""
import json,unittest
from compare_tcp_views import compare
from run_loopback_smoke import check_frozen_view
from run import verify_worker_and_poi,verify_hybrid
from test_frontier import render,fixture
from audit_frontier import parse_observations

class ProbeGuardrails(unittest.TestCase):
    def test_never_mistake_deferred_gpu_for_gpu_dispatch(self):
        report=dict(lazyHybridRequested=True,hybridCalibrated=False,hybridDispatches=0,hybridGpuSamples=0,hybridCpuSamples=0)
        raw="Hybrid=deferred until requested"
        command=["-Dtachyon.lazyHybrid=true"]
        self.assertTrue(verify_hybrid(report,raw,command,"active")["lazy"])
        for mutation in (dict(hybridDispatches=1),dict(hybridCalibrated=True),dict(hybridCpuSamples=5),dict(hybridGpuSamples=1)):
            with self.assertRaises(ValueError):
                verify_hybrid({**report,**mutation},raw,command,"active")
        with self.assertRaises(ValueError):verify_hybrid(report,raw,command,"observer")
        with self.assertRaises(ValueError):verify_hybrid(report,raw,[],"active")

    def test_routed_halo_all_cells_before_full(self):
        f=fixture()
        f[0][1].update(observer=False,fixedHalo=True)
        traces=[]
        for x in range(119,123):
            for z in range(137,141):
                for side in ('enter','return'):
                    traces.append(('TRACE',dict(seq=len(traces)+1,x=x,z=z,phase='FEATURES',edge=side,
                        thread='Worker-Main-'+str(x-117),threadId=x+93,witnessHalo=abs(x-120)<=1 and abs(z-139)<=1)))
        f[-1][1]['traceEvents']=len(traces)
        f=f[:4]+traces+f[-1:]
        parse_observations(render(f),'Aactive','active',True)
        with self.assertRaises(ValueError):parse_observations(render(f),'Aactive','active',False)
        with self.assertRaises(AssertionError):parse_observations(render(f),'A','observer',True)
        traces[1][1]['threadId']+=1
        with self.assertRaises(AssertionError):parse_observations(render(f),'Aactive','active',True)
        traces[1][1]['threadId']-=1
        traces[0][1]['phase']='FULL'
        with self.assertRaises(AssertionError):parse_observations(render(f),'Aactive','active',True)

    def test_no_world_advance_during_frozen_protocol_probe(self):
        frozen='[TachyonFrozenView] start serverTick=0 worldTime=104 frozen=true initialTime=104\n[TachyonFrozenView] stop serverTick=45 worldTime=104 frozen=true initialTime=104'
        self.assertEqual(check_frozen_view(frozen),dict(worldTime=104,serverTicks=45))
        for change in (frozen.replace('45 worldTime=104','45 worldTime=105'),frozen.replace('=45','=0'),
                       frozen.replace('true','false'),frozen+frozen):
            with self.assertRaises(ValueError):check_frozen_view(change)

    def test_full_packet_not_just_section(self):
        f=dict(packetSha256='1'*64,sectionSha256='2'*64,sectionLength=838,packetLength=1132)
        left={name:{(0,-4):f} for name in ('a','b')}
        right={**left,'b':{(0,-4):{**f,'packetSha256':'3'*64}}}
        d=compare(left,right)
        self.assertEqual(d['section']['mismatchedFrames'],0)
        self.assertEqual(d['packet']['mismatchedFrames'],1)
        self.assertEqual(d['packet']['differentWithinCandidate'],[[0,-4]])

    def test_sensor_due_count_worker_fallback_and_no_leak(self):
        report=dict(workerBranchRequested=True,secondaryPoiRequested=True)
        command=['-Dtachyon.chunkThreadGate=true','-Dtachyon.secondaryPoi=true']
        row=dict(noneDue=34,farmerAcquireDue=40,farmerGoneDue=40,farmerReacquireDue=40,professionChangeDue=40,
            sensorTicks=194,memoryChecks=199,observedDueCallbacks=5,farmerSites=6,reacquiredSites=2,
            noneCleared=True,farmerDisappeared=True,professionCleared=True,ordering=True,outOfBoxIgnored=True,restored=True)
        receipt=('[TachyonSecondaryPoiCanary] reached=1 memoryWasPresent=true memoryNowAbsent=true\n'
                 '[TachyonWorkerRead] resident=true wrongDimension=rejected wrongPosition=rejected nonTicking=present absent=absent tasks=2 workerClosed=true\n'
                 '[TachyonSecondaryPoi] '+json.dumps(row))
        self.assertTrue(verify_worker_and_poi(report,receipt,command,True,'active')['resident'])
        for k,val in (('memoryWasPresent=true','memoryWasPresent=false'),('tasks=2','tasks=1'),
                      ('199','198'),('present absent','absent absent'),('40','41')):
            with self.assertRaises(ValueError):verify_worker_and_poi(report,receipt.replace(k,val),command,True,'active')
        with self.assertRaises(ValueError):verify_worker_and_poi(report,receipt,command,False,'active')
        with self.assertRaises(ValueError):verify_worker_and_poi(report,receipt,command,True,'observer')
