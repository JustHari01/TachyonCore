"""Synthetic reducer rows, not gameplay data."""
import unittest
from summarize_profile_paths import group,WATCHED

def record(kind,frames,weight=0,count=1,thread="owner"):
    return dict(stage="villager",thread=thread,kind="jdk."+kind,events=count,allocated="test.Bar",
                trace=[frame+":100" for frame in frames],weight=weight)

class PathProofTest(unittest.TestCase):
    def test_group_overlaps_not_double_counted_in_total(self):
        rows=[record("ObjectAllocationSample",[WATCHED["shuffle"],WATCHED["gate"],WATCHED["gate"]],1220,3),
              record("ObjectAllocationSample",[WATCHED["stop"]],100,1,"other"),
              record("NativeMethodSample",[],0,40,"tachyon"),
              record("ExecutionSample",[WATCHED["stop"]],0,2)]
        result=group(rows)
        self.assertEqual(result["total"],dict(sampleEvents=4,sampleWeightBytes=1320))
        self.assertEqual(result["owner"],dict(sampleEvents=3,sampleWeightBytes=1220))
        self.assertEqual(result["nativeMethodSamples"]["tachyon"],40)
        self.assertEqual(result["executionSamples"]["owner"],2)
        self.assertEqual(result["paths"]["gate"]["inclusive"],result["owner"])
        self.assertEqual(result["paths"]["gate"]["innermostNamedApplication"]["sampleEvents"],0)
        self.assertEqual(result["paths"]["shuffle"]["innermostNamedApplication"],result["owner"])
    def test_no_false_matches_or_adjustment_when_absent(self):
        rows=[record("ObjectAllocationSample",[WATCHED["gate"]+"Custom"],100,1),
              record("ObjectAllocationSample",["addon."+WATCHED["slot"]],60,1),
              record("ObjectAllocationSample",[],10,1)]
        result=group(rows)
        self.assertEqual(result["total"]["sampleWeightBytes"],170)
        self.assertFalse(any(v["inclusive"]["sampleWeightBytes"] for v in result["paths"].values()))
        self.assertEqual(result["executionSamples"]["owner"],0)
if __name__=="__main__":unittest.main()
