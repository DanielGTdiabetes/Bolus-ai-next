"""python -m unittest test_cob_models   (from this folder; numpy only)"""
import re
import struct
import unittest
from pathlib import Path

import numpy as np

import cob_models as m

VECTORS = Path(__file__).resolve().parents[3] / "shared/bolus-engine/src/commonTest/kotlin/org/bolusai/engine/cob/CandidateCobCurveLegacyVectors.kt"
ENTRY = re.compile(r'LegacyCobCurveEntry\("[^"]*", (\d+)L, "([^"]*)", "([^"]*)", "([^"]*)", "([^"]*)",((?:\s*Double\.fromBits\(0x[0-9a-f]+uL\.toLong\(\)\) /\* [^*]* \*/,?){4})\)')


class CobModelsTest(unittest.TestCase):
    def test_the_port_of_the_current_curve_is_the_app_bit_for_bit(self):
        text = VECTORS.read_text(encoding="utf-8")
        entries = ENTRY.findall(text)
        self.assertEqual(len(entries), text.count("        LegacyCobCurveEntry("))
        for seconds, carbs, fibre, fat, protein, bits in entries:
            f, fast, slow, left = (struct.unpack(">d", bytes.fromhex(b))[0] for b in re.findall(r"0x([0-9a-f]{16})", bits))
            p = m.legacy_parameters(*map(float, (carbs, fibre, fat, protein)))
            self.assertEqual(p[:3], (f, fast, slow))
            self.assertEqual(float(carbs) * m.legacy_remaining_at(p, int(seconds) / 60), left)

    def test_every_model_keeps_mass_and_never_goes_up_or_below_zero(self):
        t = np.arange(0, 2881.0)
        curves = [m.linear_remaining(t), m.legacy_remaining(t, m.legacy_parameters(60, 8, 40, 30)), m.gamma_remaining(t, 102, 150), m.dalla_man(60, 2880)[1]]
        for r in curves:
            self.assertEqual(r[0], 1.0)
            self.assertGreaterEqual(r.min(), 0.0)
            self.assertLessEqual(np.diff(r).max(), 1e-12)
            self.assertLess(r[-1], 1e-6)
        _, left, absorbed, states = m.dalla_man(60, 2880)
        self.assertLess(np.abs(left + absorbed - 1).max(), 1e-9)
        self.assertGreaterEqual(states.min(), 0.0)

    def test_gamma_is_the_two_compartment_chain_and_its_lag_is_independent(self):
        t = np.arange(0, 600.0, 0.01)
        area = np.cumsum(m.gamma_rate(t, 71, 30)) * 0.01
        self.assertLess(np.abs(1 - area - m.gamma_remaining(t, 71, 30)).max(), 1e-3)
        self.assertAlmostEqual(t[np.argmax(m.gamma_rate(t, 71, 30))], 101, places=1)

    def test_the_fraction_of_dalla_man_does_not_depend_on_the_size_of_one_meal(self):
        self.assertLess(np.abs(m.dalla_man(20, 600)[1] - m.dalla_man(120, 600)[1]).max(), 1e-9)

    def test_adaptive_follows_the_observed_grams_and_its_floor(self):
        # The worked case: 72 g entered for 4 h has a minimum rate of 12 g/h, counted after the 10-minute delay.
        nothing = m.adaptive_cob(np.zeros(84), 5.0, 72.0, 4.0, 10.0, 50.0)
        self.assertAlmostEqual(nothing[14], 60.0)
        self.assertEqual(nothing[74], 0.0)
        self.assertEqual(m.adaptive_cob(np.zeros(84), 5.0, 72.0, 4.0, 10.0, 50.0, floor=False)[-1], 72.0)
        self.assertAlmostEqual(m.adaptive_cob(np.full(4, 15.0), 5.0, 72.0, 4.0, 10.0, 50.0)[-1], 60.0)


if __name__ == "__main__":
    unittest.main()
