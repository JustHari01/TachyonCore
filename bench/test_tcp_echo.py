"""No sockets or user data. Reject false positive receipts at the PLAY boundary."""
import unittest
from run_loopback_smoke import check_echo

def sample():
    peers=[]
    for i in range(8):
        records=[]
        for step in range(8):
            key=str(0x5a43000000000000+(i*256)+step)
            sent=1550+step*200
            rtt=i*8+step+1
            records.append(dict(step=step,sentId=key,receivedId=key,sentMs=sent,
                                receivedMs=sent+rtt,roundTripMs=rtt))
        peers.append(dict(name=f"TCNet{i:02d}",playLoginMs=60,viewCompleteMs=1500,
                          beforeMovesMs=1549,movesSent=8,bytesWrittenBeforeMoves=45,
                          bytesWritten=95,bytesReadBeforeMoves=512,bytesRead=1024,echo=records))
    return peers

class EchoProofTest(unittest.TestCase):
    def test_exact_pairs_and_upper_quantile(self):
        report=check_echo(sample())
        self.assertEqual(report['roundTrips'],dict(n=64,minMs=1,p50Ms=33,p95Ms=61,maxMs=64))
        self.assertEqual(report['inboundSocketBytesAtBarrier'],4096)
        self.assertEqual(report['outgoingSocketBytesAtBarrier'],360)
    def test_wrong_client_count_or_missing_frame(self):
        peers=sample()
        with self.assertRaises(ValueError):check_echo(peers[:-1])
        peers[0]['echo'].pop()
        with self.assertRaises(ValueError):check_echo(peers)
    def test_wrong_or_duplicate_even_when_rtt_consistent(self):
        for field,value in [('receivedId','0'),('sentId',str(0x5a43000000000000)),
                            ('receivedId',str(0x5a43000000000101)),('step',True)]:
            with self.subTest(field=field,value=value):
                p=sample()
                p[0]['echo'][1][field]=value
                with self.assertRaises(ValueError):check_echo(p)
    def test_early_response_wrong_total_and_nonfinite(self):
        for fields in [dict(receivedMs=1540),dict(sentMs=1547,receivedMs=1548),
                       dict(roundTripMs=100),dict(receivedMs=float('inf')),
                       dict(roundTripMs=float('nan')),dict(sentMs=True),
                       dict(receivedMs=2060,roundTripMs=510)]:
            with self.subTest(fields=fields):
                p=sample()
                p[0]['echo'][0].update(fields)
                with self.assertRaises(ValueError):check_echo(p)
    def test_need_progress_and_full_view_after_login(self):
        for field,value in [('bytesWritten',45),('bytesReadBeforeMoves',1024),
                            ('bytesWrittenBeforeMoves',False),('playLoginMs',float('nan')),
                            ('playLoginMs',1500),('viewCompleteMs',1551),('beforeMovesMs',1300),
                            ('movesSent',7),('name','TCNet01')]:
            with self.subTest(field=field):
                p=sample()
                p[0][field]=value
                with self.assertRaises(ValueError):check_echo(p)

if __name__=='__main__':unittest.main()
