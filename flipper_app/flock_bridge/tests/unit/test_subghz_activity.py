"""
Sub-GHz activity statistics (scanners/subghz/subghz_activity_stats.c),
compiled for the host and fed synthetic RSSI traces. No Flipper needed.

A trace is a list of (time_ms, rssi_dbm) readings, 10 ms apart like the
scanner worker's.
"""

import sys
from pathlib import Path
sys.path.insert(0, str(Path(__file__).parent))

from subghz_host import run  # noqa: E402

NOISE = -100
SIGNAL = -60
THRESHOLD = -85
FREQ = 433_920_000
STEP = 10


def window(readings, start=0, end=None, threshold=THRESHOLD, freq=FREQ, reset=True):
    """Run one window; returns the result as a dict, or None for 'nothing measured'."""
    if end is None:
        end = (readings[-1][0] + STEP) if readings else start + 1000
    commands = (["N"] if reset else []) + [f"B {threshold} {freq} {start}"]
    commands += [f"S {rssi} {t}" for t, rssi in readings]
    commands.append(f"E {end}")
    return parse(run(commands)[-1])


def parse(fields):
    assert fields[0] == "R"
    if fields[1] == "none":
        return None
    keys = ["avg", "peak", "duty", "count", "mean", "period", "window", "low", "high", "threshold"]
    return dict(zip(keys, (int(f) for f in fields[1:])))


def trace(duration_ms, bursts=(), start=0, noise=NOISE, signal=SIGNAL):
    """Readings every 10 ms from start+10; `bursts` = (offset_ms, length_ms) pairs."""
    out = []
    for t in range(start + STEP, start + duration_ms, STEP):
        offset = t - start
        on = any(b <= offset < b + length for b, length in bursts)
        out.append((t, signal if on else noise))
    return out


class TestWindow:
    def test_idle_channel(self):
        r = window(trace(1000))
        assert r["count"] == 0 and r["duty"] == 0 and r["mean"] == 0 and r["period"] == 0
        assert r["avg"] == NOISE and r["peak"] == NOISE
        assert r["window"] == 1000

    def test_continuous_carrier_is_one_burst_at_full_duty(self):
        r = window(trace(1000, bursts=[(0, 1000)]))
        assert r["count"] == 1
        assert r["duty"] == 100
        assert r["mean"] >= 980
        assert r["avg"] == SIGNAL and r["peak"] == SIGNAL
        assert r["period"] == 0

    def test_single_burst_length_and_duty(self):
        r = window(trace(1000, bursts=[(300, 200)]))
        assert r["count"] == 1
        assert 190 <= r["mean"] <= 210
        assert 19 <= r["duty"] <= 21
        assert r["peak"] == SIGNAL
        assert NOISE < r["avg"] < SIGNAL

    def test_regular_bursts_report_their_period(self):
        bursts = [(100 + 250 * i, 50) for i in range(7)]
        r = window(trace(2000, bursts=bursts))
        assert r["count"] == 7
        assert 40 <= r["mean"] <= 60
        assert 240 <= r["period"] <= 260

    def test_irregular_bursts_report_no_period(self):
        bursts = [(100, 50), (220, 50), (700, 50), (800, 50), (1500, 50)]
        r = window(trace(2000, bursts=bursts))
        assert r["count"] == 5
        assert r["period"] == 0

    def test_three_bursts_are_too_few_for_a_period(self):
        bursts = [(100 + 300 * i, 50) for i in range(3)]
        r = window(trace(1500, bursts=bursts))
        assert r["count"] == 3
        assert r["period"] == 0

    def test_short_dips_do_not_split_a_burst(self):
        # An OOK frame: 300 ms on the air with one low reading every 40 ms
        readings = []
        for t, rssi in trace(1000, bursts=[(200, 300)]):
            if 200 <= t < 500 and (t // STEP) % 4 == 0:
                rssi = NOISE
            readings.append((t, rssi))
        r = window(readings)
        assert r["count"] == 1
        assert 280 <= r["mean"] <= 310

    def test_a_gap_of_30_ms_ends_a_burst(self):
        r = window(trace(1000, bursts=[(200, 100), (350, 100)]))
        assert r["count"] == 2

    def test_hysteresis_keeps_a_burst_open_just_below_the_threshold(self):
        readings = [(t, THRESHOLD if t < 300 else THRESHOLD - 2) for t in range(10, 600, STEP)]
        r = window(readings)
        assert r["count"] == 1 and r["duty"] == 100

    def test_level_just_below_the_threshold_is_not_signal(self):
        r = window([(t, THRESHOLD - 1) for t in range(10, 600, STEP)])
        assert r["count"] == 0 and r["duty"] == 0

    def test_burst_open_at_the_end_is_counted(self):
        r = window(trace(1000, bursts=[(800, 500)]))
        assert r["count"] == 1
        assert 180 <= r["mean"] <= 200

    def test_no_readings_means_nothing_to_report(self):
        assert window([]) is None

    def test_invalid_readings_are_ignored(self):
        # -128 is what the scanner returns while the radio is not running
        assert window([(t, -128) for t in range(10, 500, STEP)]) is None

    def test_readings_before_the_window_and_during_settling_are_dropped(self):
        readings = [(990, SIGNAL), (1002, SIGNAL)] + trace(500, start=1000)
        r = window(readings, start=1000, end=1500)
        assert r["peak"] == NOISE and r["count"] == 0

    def test_readings_after_end_are_dropped(self):
        out = run([
            "N", f"B {THRESHOLD} {FREQ} 0", f"S {NOISE} 10", "E 20",
            f"S {SIGNAL} 30", "E 40",
        ])
        assert parse(out[0])["peak"] == NOISE
        assert parse(out[1]) is None

    def test_stalled_sampling_keeps_the_burst_together(self):
        # The worker was busy for 200 ms in the middle of a transmission
        readings = [(t, SIGNAL) for t in range(100, 200, STEP)]
        readings += [(t, SIGNAL) for t in range(400, 500, STEP)]
        readings += [(t, NOISE) for t in range(500, 800, STEP)]
        r = window([(t, NOISE) for t in range(10, 100, STEP)] + readings)
        assert r["count"] == 1
        assert 390 <= r["mean"] <= 410

    def test_clock_wrap(self):
        start = 2**32 - 500
        readings = [((start + off) % 2**32, SIGNAL if 300 <= off < 500 else NOISE)
                    for off in range(10, 1000, STEP)]
        r = window(readings, start=start, end=(start + 1000) % 2**32)
        assert r["window"] == 1000
        assert r["count"] == 1
        assert 190 <= r["mean"] <= 210

    def test_window_length_saturates(self):
        r = window(trace(200), end=100_000)
        assert r["window"] == 65535

    def test_percentiles_bracket_noise_and_signal(self):
        r = window(trace(1000, bursts=[(300, 300)]))
        assert abs(r["low"] - NOISE) <= 2
        assert abs(r["high"] - SIGNAL) <= 2


class TestThreshold:
    def t(self, threshold, valid, floor):
        return int(run([f"T {threshold} {valid} {floor}"])[0][1])

    def test_without_a_noise_estimate_the_profile_value_applies(self):
        assert self.t(-85, 0, -70) == -85

    def test_quiet_noise_floor_never_lowers_the_threshold(self):
        assert self.t(-85, 1, -110) == -85

    def test_raised_to_noise_floor_plus_margin(self):
        assert self.t(-85, 1, -88) == -78

    def test_raise_is_capped(self):
        assert self.t(-85, 1, -60) == -70

    def test_first_window_uses_the_profile_threshold(self):
        r = window(trace(500, noise=-80))
        assert r["threshold"] == THRESHOLD
        # ...so a level above it reads as a carrier: nothing to compare with yet
        assert r["duty"] == 100

    def test_high_noise_on_two_frequencies_raises_the_threshold(self):
        # Noise at -80 dBm (above the -85 dBm profile value) on both frequencies
        out = run(
            ["N", f"B {THRESHOLD} 433920000 0"]
            + [f"S -80 {t}" for t in range(10, 500, STEP)] + ["E 500"]
            + [f"B {THRESHOLD} 868350000 500"]
            + [f"S -80 {t}" for t in range(510, 1000, STEP)] + ["E 1000"]
            + [f"B {THRESHOLD} 433920000 1000"]
            + [f"S -80 {t}" for t in range(1010, 1500, STEP)] + ["E 1500"]
        )
        third = parse(out[2])
        # Bin centre of -80 is -79; + 10 dB margin, capped at -85 + 15
        assert third["threshold"] == -70
        assert third["count"] == 0 and third["duty"] == 0

    def test_carrier_on_one_of_two_frequencies_is_still_seen(self):
        commands = ["N"]
        t0 = 0
        results = []
        for i in range(6):
            freq = 851_300_000 if i % 2 == 0 else 851_900_000
            level = SIGNAL if i % 2 == 0 else NOISE
            commands.append(f"B {THRESHOLD} {freq} {t0}")
            commands += [f"S {level} {t}" for t in range(t0 + 10, t0 + 300, STEP)]
            commands.append(f"E {t0 + 300}")
            t0 += 300
        results = [parse(f) for f in run(commands)]
        for i, r in enumerate(results):
            assert r["duty"] == (100 if i % 2 == 0 else 0), f"window {i}"

    def test_continuous_carrier_on_a_single_frequency_is_not_masked(self):
        # Same frequency every window (frequency override): the carrier must
        # not become its own noise floor
        commands = ["N"]
        for i in range(10):
            t0 = i * 500
            commands.append(f"B {THRESHOLD} {FREQ} {t0}")
            commands += [f"S {SIGNAL} {t}" for t in range(t0 + 10, t0 + 500, STEP)]
            commands.append(f"E {t0 + 500}")
        for r in (parse(f) for f in run(commands)):
            assert r["threshold"] == THRESHOLD
            assert r["duty"] == 100

    def test_bursty_single_frequency_learns_its_noise_floor(self):
        # Noise at -82 dBm with bursts: the first window counts the noise as
        # signal, the following ones do not
        commands = ["N"]
        for i in range(3):
            t0 = i * 1000
            commands.append(f"B {THRESHOLD} {FREQ} {t0}")
            for t, rssi in trace(1000, bursts=[(300, 200)], start=t0, noise=-82, signal=-50):
                commands.append(f"S {rssi} {t}")
            commands.append(f"E {t0 + 1000}")
        results = [parse(f) for f in run(commands)]
        assert results[0]["duty"] == 100
        for r in results[1:]:
            # -82 dBm lies in the 2 dB bin centred on -81; + 10 dB margin
            assert r["threshold"] == -71
            assert r["count"] == 1
            assert 19 <= r["duty"] <= 21


class TestPeriod:
    def p(self, offsets):
        return int(run([f"P {len(offsets)} " + " ".join(str(o) for o in offsets)])[0][1])

    def test_regular(self):
        assert self.p([0, 500, 1000, 1500]) == 500

    def test_jitter_within_tolerance(self):
        assert 490 <= self.p([0, 510, 990, 1500, 2010]) <= 510

    def test_one_missing_burst_is_not_regular(self):
        assert self.p([0, 500, 1500, 2000]) == 0

    def test_too_few(self):
        assert self.p([0, 500, 1000]) == 0
        assert self.p([]) == 0

    def test_period_too_short_to_resolve(self):
        # 40 ms: the tolerance (two sample periods) is half the period
        assert self.p([0, 40, 80, 120, 160]) == 0

    def test_fast_heartbeat(self):
        assert self.p([0, 100, 200, 300, 400]) == 100
