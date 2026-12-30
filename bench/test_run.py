from types import SimpleNamespace
import unittest

from run import reject_broken_workload, validate_report, validate_protected_hotspot, gameplay_proof,resource_receipt


class FailClosedBenchmark(unittest.TestCase):
    def test_window_intersection_is_not_lifetime_peak_or_first_sample(self):
        a=dict(uptimeMs=11000,processCpuNs=2_000_000_000,gameThreadCpuNs=10,
               allocatedMainBytes=2000,usedHeapBytes=50,usedNioDirectBytes=80,gcs=2,gcMillis=18)
        b={**a,"uptimeMs":12000,"processCpuNs":2_700_000_000,"allocatedMainBytes":9000,
           "gcs":3,"gcMillis":21,"usedHeapBytes":42}
        record=dict(hotspotResourcesStart=a,hotspotResourcesEnd=b,hotspotWindowElapsedNanos=1_000_000_000,
                    hotspotWindowStartUtc="2026-12-17T04:00:10Z",hotspotWindowEndUtc="2026-12-17T04:00:11Z")
        samples=[dict(utc=f"2026-12-17T04:00:{n:02d}+00:00",elapsedSeconds=n,
                    cpuUserSeconds=n*0.25,cpuKernelSeconds=n*0.25,
                    systemTotalSeconds=n*2,systemIdleSeconds=n,
                    peakWorkingSetBytes=2000,workingSetBytes=50 if n==10 else 20 if n==11 else 1000,privateBytes=125)
                 for n in range(9,13)]
        proof=resource_receipt(record,samples)
        self.assertEqual(proof['peakObservedWorkingSetBytes'],50)
        self.assertEqual(proof['intervalSamples'],2)
        self.assertEqual(proof['allocatedMainBytes'],7000)
        self.assertEqual(proof['processCpuNs'],700000000)
        self.assertEqual(proof['estimatedOutsideCpuShare'],0.25)
        self.assertEqual(proof['endHeapBytes'],42)
        for k in ('gcs','uptimeMs','allocatedMainBytes','usedHeapBytes'):
            with self.subTest(k=k),self.assertRaises(ValueError):
                resource_receipt({**record,"hotspotResourcesEnd":{**b,k:0}},samples)
        with self.assertRaises(ValueError):
            resource_receipt({**record,"hotspotWindowEndUtc":"2026-12-17T04:00:20Z"},samples)

    def test_interaction_markers_do_not_excuse_changed_work(self):
        report=dict(gameplayPolicy="native-order-v1",interactionProbe=True,
                    villagerSensorSkips=0,itemXpMergeSkips=0,recipeCacheHits=0,explosionCacheHits=0)
        lines=["[TachyonSpatial] tie=true boundary=true negative=true nan=true predicate=true liveMode=true frozen=true refreshed=true replaced=true restored=true",
               "[TachyonRecipes] overlap=true explicitHint=true empty=true replace=true",
               "[TachyonInteractions] ticks=64 gold=4 copper=10 xp=123 orbs=40 pickup=1 transferred=33 itemMerge=20 xpMerge=1 trace=0x0123456789ABCDEF",
               "[TachyonHopperCapabilityCanary] noBlockEntity=true inactiveTransfer=0 sourceBefore=2 sourceAfter=1 hopperReceived=1 cleanup=true",
               "[TachyonBlastCanary] seed=20261217230 tntTicks=1 start=1 detonate=1 knockback=1 proposed=77 fixture=2 destroyed=1 retained=1 push=0.125,0.25,-0.375 restored=true"]
        log="\n".join(lines)
        self.assertEqual(gameplay_proof(report,log,True)["transferred"],33)
        for bad in [log.replace("itemMerge=20","itemMerge=8"),log.replace("pickup=1","pickup=40"),
                    log.replace("proposed=77","proposed=1"), log.replace("sourceBefore=2","sourceBefore=1"),
                    log.replace("knockback=1","knockback=0"),log.replace("xp=123","xp=122"),
                    "\n".join(reversed(lines)), log+"\n"+lines[-1],*map(lambda line:log.replace(line,""),lines)]:
            with self.assertRaises(ValueError):
                gameplay_proof(report,bad,True)
        for key in report:
            with self.assertRaises(ValueError):
                gameplay_proof({k:v for k,v in report.items() if k!=key},log,True)
        for k in ("itemXpMergeSkips","villagerSensorSkips","recipeCacheHits","explosionCacheHits"):
            with self.assertRaises(ValueError):
                gameplay_proof({**report,k:1},log,True)
        with self.assertRaises(ValueError):
            gameplay_proof({**report,"interactionProbe":False},log,False)

    def test_spawn_attempt_or_merge_skips_are_not_sufficient(self):
        good=dict(protectedHotspotFixture=2, checkedInventorySlots=3600,hotspotMobsBefore=320,
                  hotspotMobsAfter=320,liveHoppers=256,liveVillagers=128,stormStone=12800,stormLogs=200,
                  stormXp=600,recipeMatchedCount=10000,stormTicksExecuted=24000,
                  hotspotMeasureTicks=240,trackedMobTicks=76800,admissionIncludingPrefetchMs=150,login100PlayersTotalMs=120,
                  neoForgeMatchingAuxLightPackets=8100,neoForgeChunkWatchSentEvents=8100,neoForgeOrderedSentEvents=8100)
        validate_protected_hotspot(good,revision=2)
        with self.assertRaises(ValueError):
            validate_protected_hotspot(good)
        v3=dict(good,protectedHotspotFixture=3,encodedHubChunks=8100,encodedHubBytes=270000000,
                fullPlayerDoTicks=24000,playerPushPasses=24000,
                approximateCollisions=False,tickIncludesGovernor=True,playerContacts=30000,minPlayerContacts=200,
                teleportAcks=100,flowControlAcks=400,flowControlChunks=8100,
                playerContactSequence64="0x1234567890ABCDEF",playerVelocityQuantized64="0x09ABCDEF12345678")
        validate_protected_hotspot(v3)
        for key in set(v3)-set(good):
            with self.subTest(key=key),self.assertRaises(ValueError):
                validate_protected_hotspot({k:v for k,v in v3.items() if k!=key})
        for field in good:
            with self.subTest(field=field):
                expired=dict(good)
                expired[field]=0
                with self.assertRaises(ValueError):
                    validate_protected_hotspot(expired,revision=2)

    def test_pass_marker_cannot_hide_connection_encoder_failure(self):
        with self.assertRaisesRegex(ValueError, "despite report marker"):
            reject_broken_workload(
                "Exception caught in connection\n"
                "EncoderException: Pipeline has no outbound protocol configured\n"
                "[TachyonCore-MMOBench] BENCH_PASSED\n"
            )

    def test_player_count_is_not_successful_admission_or_packet_acceptance(self):
        args = SimpleNamespace(scenario="hotspot", require_raw=True, samples=1)
        record = dict(
            mcVersion="1.21.1", label="baseline", observerOnly=False,
            corruptedSections=0, simulatedPlayers=100, zlibIntegrityVerified=True,
            hotspotCircuitBreakerTrips=0, embeddedSuccessfullyAdmittedPlayers=99,
            embeddedSuccessfulHubChunkWrites=8100, zlibPayloadsComparedByteForByte=20,
        )
        with self.assertRaisesRegex(ValueError, "PLAY admissions"):
            validate_report(args, record, "baseline", "active")
        record["embeddedSuccessfullyAdmittedPlayers"]=100
        record["embeddedSuccessfulHubChunkWrites"]=8099
        with self.assertRaisesRegex(ValueError, "accepted writes"):
            validate_report(args, record, "baseline", "active")

    def test_completed_burst_does_not_hide_incomplete_stream(self):
        args=SimpleNamespace(scenario="chunks",require_raw=True,samples=1,warmup=90)
        record=dict(mcVersion="1.21.1",label="baseline",observerOnly=False,corruptedSections=0,
                    entitiesAlive=1000,entitiesAliveAfterStream=1000,ticksWarmup=90,ticksMeasured=1,
                    burst64ChunksCompleted=64,stream32ChunksCompleted=31,burstInitiallyLoaded=0,
                    streamInitiallyLoaded=0,circuitBreakerTrips=0,worldSaveOk=True)
        with self.assertRaisesRegex(ValueError,"stream32ChunksCompleted"):
            validate_report(args,record,"baseline","active")

    def test_legitimate_completion_without_a_connection_error_is_not_rejected_by_log_filter(self):
        reject_broken_workload("[TachyonCore-MMOBench] BENCH_PASSED")
