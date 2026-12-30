"""Negative calibration for opt-in flags, hidden gameplay reductions and incomplete diagnostics."""
import json, unittest
from run import verify_experiments


class ExperimentProof(unittest.TestCase):
    def test_require_explicit_flags_and_unchanged_ordinary_timing(self):
        flags={"orderedSlots":True,"gateIteration":True,"moveCoords":False}
        report=dict(localExperiments=flags)
        command=["-Dtachyon.orderedSlots=true","-Dtachyon.gateIteration=true"]
        banner="Companions=[No recognized companion mods]"
        proof=verify_experiments(report,banner,command,False,"active")
        self.assertEqual(proof,{"requested":flags,"markers":{}})
        for arg in ([],command*2,command+["-Dtachyon.moveCoords=false"]):
            with self.assertRaises(ValueError):verify_experiments(report,banner,arg,False,"active")
        for mode,log in (("observer",banner),("active",""),("active",banner+"\n[TachyonGateIterationC3] gates=0")):
            with self.assertRaises(ValueError):verify_experiments(report,log,command,False,mode)
        with self.assertRaises(ValueError):verify_experiments({},banner,command,False,"active")

    def test_match_xray_and_real_registered_behavior_activations(self):
        flags={"orderedSlots":True,"gateIteration":True,"moveCoords":True}
        report=dict(localExperiments=flags)
        command=[f"-Dtachyon.{k}=true" for k in flags]
        coords=dict(flag=True,observer=False,sharingObserved=True,eligiblePairs=44,supportedSharedPairs=44,
            supportedFreshPairs=0,unsupportedFreshPairs=16,arrayDelegatePairs=12,chainAxes=72,publicFreshAxes=15,
            rawCoordinateChecks=1224,emptyMoves=4,collisionChecks=8,parts=[1,2,4,8])
        log="\n".join(["Companions=[No recognized companion mods]",
            "[TachyonMoveCoords] "+json.dumps(coords,separators=(",",":")),
            "[TachyonOrderedSlots] distinct=41 reverse=41 references=164 high=2 negative=throw subclass=native fast=164",
            "[TachyonGateIterationCanary] cases=5 statusReads=22 childTicks=4 childStops=1 memoryErased=3 memoryRetained=2 "
            "optimized=4 treatment=true lateActivation=true earlyExit=true reentrantFallback=true customFallback=true detached=true",
            "[TachyonGateIterationC3] gates=3 runOne=1 total=4 registeredVillagers=1"])
        proof=verify_experiments(report,log,command,True,"active")
        self.assertEqual(proof["stockC3"]["total"],4)
        self.assertEqual(len(proof["markers"]),3)
        for a,b in (("1224","1223"),("registeredVillagers=1","registeredVillagers=0"),("total=4","total=3"),
                    ("earlyExit=true","earlyExit=false"),("fast=164","fast=0"),("negative=throw","negative=empty")):
            with self.assertRaises(ValueError):
                verify_experiments(report,log.replace(a,b),command,True,"active")
        with self.assertRaises(ValueError):verify_experiments(report,log+"\n"+log,command,True,"active")
