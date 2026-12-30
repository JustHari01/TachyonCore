"""Negative controls for the private TCP smoke. No game or socket access."""
import unittest
from run_loopback_smoke import check_clients,check_decode_log


class ClientReceipt(unittest.TestCase):
    @staticmethod
    def records():
        return [dict(name=f"TCNet{i:02d}",configurationPongs=[0],
                     states=["login","configuration","play"],login=True,
                     position=True,stillInPlay=True,playLoginMs=18.0,connectedMs=2.5,
                     teleportsAcknowledged=1,chunks=5,acknowledgedBatches=[3,2],uniqueRecipes=1290,
                     bytesRead=4000,bytesWritten=350,movesSent=8,
                     target={"x":0.5+(i%4-1.5)*0.9,"y":220,"z":0.5+(i//4-0.5)*0.9})
                for i in range(8)]

    def test_complete(self):
        self.assertEqual([f"TCNet{i:02d}" for i in range(8)],check_clients(self.records()))
        check_decode_log("")

    def test_duplicate_coordinate_or_incomplete_ack_fails_even_if_total_is_109(self):
        rows=self.records()
        for row in rows:
            row["target"]["x"]+=1
            row.update(chunks=109,viewCompleteMs=80,acknowledgedBatches=[10]*10+[9],viewFrames=[])
            for i,count in enumerate((3,4,5,5,5,5,5,5,5,4,3)):
                for z in range(-count,count+1):
                    row["viewFrames"].append(dict(x=i-5,z=z,sectionLength=140,packetLength=170,
                        sectionSha256='1'*64,packetSha256='2'*64))
        self.assertEqual(len(check_clients(rows,True)),8)
        rows[0]["acknowledgedBatches"][-1]=8
        with self.assertRaisesRegex(ValueError,"ACK drain"):
            check_clients(rows,True)
        rows[0]["acknowledgedBatches"][-1]=9
        rows[-1]["viewFrames"][0]=rows[-1]["viewFrames"][3]
        with self.assertRaisesRegex(ValueError,"distinct initial view"):
            check_clients(rows,True)

    def test_swallowed_decoder_failure_rejected(self):
        for text in ("PartialReadError: Missing characters in string","Chunk size is 7 but only 3 was read ; partial packet : { }"):
            with self.assertRaises(ValueError):
                check_decode_log(text)

    def test_seven_valid_cannot_conceal_one_defect(self):
        for mutation in (dict(name="TCNet00"), dict(configurationPongs=[]),
                         dict(configurationPongs=[1]),dict(states=["configuration"]),
                         dict(login=False),dict(stillInPlay=False),dict(position=False),
                         dict(teleportsAcknowledged=0), dict(chunks=0),dict(movesSent=7),dict(uniqueRecipes=1289),
                         dict(acknowledgedBatches=[]),dict(acknowledgedBatches=[6]),
                         dict(target={"x":0,"y":220,"z":0})):
            with self.subTest(mutation=mutation):
                rows=self.records()
                rows[7].update(mutation)
                with self.assertRaises(ValueError):
                    check_clients(rows)
