import ctypes
import os
from pathlib import Path
import struct
import subprocess
import sys

import pytest


class LfV2(ctypes.Structure):
    _pack_ = 1
    _fields_ = [
        ('duration', ctypes.c_uint16), ('pre', ctypes.c_uint16),
        ('post', ctypes.c_uint16), ('mask', ctypes.c_uint8),
        ('profile', ctypes.c_uint8),
    ]


class Detection(ctypes.Structure):
    _pack_ = 1
    _fields_ = [
        ('frequency', ctypes.c_uint32), ('rssi', ctypes.c_int8),
        ('modulation', ctypes.c_uint8), ('duration_ms', ctypes.c_uint16),
        ('bandwidth', ctypes.c_uint32), ('protocol_id', ctypes.c_uint8),
        ('protocol_name', ctypes.c_char * 16),
    ]


# Shared signature declarations must stay in this fixed field order.
Decorate = ctypes.CFUNCTYPE(None, ctypes.POINTER(Detection), ctypes.c_char_p, ctypes.c_void_p)
Acquire = ctypes.CFUNCTYPE(ctypes.c_bool, ctypes.c_void_p)
Release = ctypes.CFUNCTYPE(None, ctypes.c_void_p, ctypes.c_bool)
ReceiverAlloc = ctypes.CFUNCTYPE(ctypes.c_void_p, ctypes.c_void_p)
ReceiverFree = ctypes.CFUNCTYPE(None, ctypes.c_void_p, ctypes.c_void_p)
ReceiverStart = ctypes.CFUNCTYPE(
    ctypes.c_bool, ctypes.c_void_p, ctypes.c_void_p, ctypes.c_uint32,
    ctypes.c_int, ctypes.c_void_p, ctypes.c_void_p)
ReceiverStop = ctypes.CFUNCTYPE(None, ctypes.c_void_p, ctypes.c_void_p)
Coverage = ctypes.CFUNCTYPE(
    ctypes.c_uint8, ctypes.c_void_p, ctypes.c_void_p, ctypes.c_uint32,
    ctypes.POINTER(ctypes.c_uint16))
LfStart = ctypes.CFUNCTYPE(ctypes.c_bool, ctypes.c_void_p)
LfStop = ctypes.CFUNCTYPE(None, ctypes.c_void_p)
StopReason = ctypes.CFUNCTYPE(ctypes.c_int, ctypes.c_void_p)
Delay = ctypes.CFUNCTYPE(None, ctypes.c_void_p, ctypes.c_uint32)
Now = ctypes.CFUNCTYPE(ctypes.c_uint32, ctypes.c_void_p)
Emit = ctypes.CFUNCTYPE(
    ctypes.c_bool, ctypes.c_void_p, ctypes.c_int, ctypes.c_void_p, ctypes.c_uint16)


class Hooks(ctypes.Structure):
    _fields_ = [
        ('radio_acquire', Acquire), ('radio_release', Release),
        ('receiver_alloc', ReceiverAlloc), ('receiver_free', ReceiverFree),
        ('receiver_start', ReceiverStart), ('receiver_stop', ReceiverStop),
        ('decoder_coverage', Coverage), ('lf_start', LfStart), ('lf_stop', LfStop),
        ('stop_reason', StopReason), ('delay_ms', Delay), ('now_ms', Now),
        ('emit_observation', Emit),
    ]


@pytest.fixture(scope='module')
def schedule(tmp_path_factory):
    root = Path(__file__).parents[2]
    work = tmp_path_factory.mktemp('tire_schedule_c')
    include = work / 'include'
    include.mkdir()
    # These unit tests exercise the real schedule against hooks, without ufbt.
    (include / 'furi.h').write_text('#pragma once\n')
    (include / 'furi_hal.h').write_text('#pragma once\n')
    suffix = 'dylib' if sys.platform == 'darwin' else 'so'
    output = work / f'libtire_schedule.{suffix}'
    subprocess.run([
        os.environ.get('CC', 'cc'), '-std=c11', '-shared', '-fPIC',
        '-Wall', '-Wextra', '-Werror', '-DTIRE_SCHEDULE_HOST_TEST',
        f'-I{include}', str(root / 'handlers' / 'probes' / 'lf' / 'tire_schedule.c'),
        '-o', str(output),
    ], check=True)
    lib = ctypes.CDLL(str(output))
    lib.tire_schedule_run_with_hooks.argtypes = [
        ctypes.POINTER(LfV2), ctypes.c_void_p, ctypes.POINTER(Hooks)]
    lib.tire_schedule_run_with_hooks.restype = ctypes.c_bool
    return lib


class FakeRadio:
    def __init__(self):
        self.now = 0
        self.acquire_count = 0
        self.acquire_result = True
        self.release_calls = []
        self.alloc_count = 0
        self.alloc_ok = True
        self.free_count = 0
        self.starts = []
        self.successful_starts = 0
        self.start_failures = set()
        self.stops = 0
        self.coverage = {}
        self.decoder_callbacks = []
        self.current_callback = None
        self.lf_starts = 0
        self.lf_stops = 0
        self.lf_start_ok = True
        self.stop = 0
        self.stop_at_delay = None
        self.delays = 0
        self.events = []
        self.successful_emissions = 0
        self.emission_limit = None
        self.inject_text = None
        self.inject_on_delay = None
        self.stale_callback_on_delay = None
        self.hooks = self._make_hooks()

    def _make_hooks(self):
        return Hooks(
            Acquire(lambda _ctx: self._acquire()),
            Release(lambda _ctx, parked: self.release_calls.append(parked)),
            ReceiverAlloc(lambda _ctx: self._alloc()),
            ReceiverFree(lambda _ctx, _receiver: self._free()),
            ReceiverStart(lambda _ctx, receiver, freq, preset, callback, context:
                          self._start(receiver, freq, preset, callback, context)),
            ReceiverStop(lambda _ctx, _receiver: self._stop_receiver()),
            Coverage(lambda _ctx, receiver, freq, mask: self._coverage(receiver, freq, mask)),
            LfStart(lambda _ctx: self._lf_start()),
            LfStop(lambda _ctx: self._lf_stop()),
            StopReason(lambda _ctx: self.stop),
            Delay(lambda _ctx, duration: self._delay(duration)),
            Now(lambda _ctx: self.now),
            Emit(lambda _ctx, kind, data, size: self._emit(kind, data, size)),
        )

    def _acquire(self):
        self.acquire_count += 1
        return self.acquire_result

    def _alloc(self):
        self.alloc_count += 1
        return 0x1234 if self.alloc_ok else None

    def _free(self):
        self.free_count += 1

    def _start(self, _receiver, frequency, preset, callback, context):
        self.starts.append((frequency, preset, bool(callback)))
        success = len(self.starts) not in self.start_failures
        if success:
            self.successful_starts += 1
            self.current_callback = None
            if callback:
                decoded = ctypes.cast(callback, Decorate)
                pair = (decoded, context)
                self.decoder_callbacks.append(pair)
                self.current_callback = pair
        return success

    def _stop_receiver(self):
        self.stops += 1
        self.current_callback = None

    def _coverage(self, _receiver, frequency, mask):
        status, presets = self.coverage.get(frequency, (4, 1))  # NO_TPMS_DECODER, OOK650
        mask[0] = presets
        return status

    def _lf_start(self):
        self.lf_starts += 1
        return self.lf_start_ok

    def _lf_stop(self):
        self.lf_stops += 1

    def _emit(self, kind, data, size):
        accepted = self.emission_limit is None or self.successful_emissions < self.emission_limit
        self.events.append((kind, ctypes.string_at(data, size), accepted))
        if accepted:
            self.successful_emissions += 1
        return accepted

    def decoded_detection(self, frequency=433920000, text=None):
        name = b'Schrader GG4'
        detection = Detection(
            frequency=frequency, rssi=-71, modulation=255, duration_ms=0,
            bandwidth=0, protocol_id=15, protocol_name=name)
        return detection, text or b'Schrader GG4\r\nId:0x1A2B3C4D\r\nBar:2.3'

    def _delay(self, duration):
        self.delays += 1
        self.now += duration
        if self.inject_text is not None and self.delays == self.inject_on_delay:
            detection, text = self.decoded_detection(text=self.inject_text)
            callback, context = self.current_callback
            callback(ctypes.byref(detection), text, context)
        if self.stale_callback_on_delay is not None and self.delays == self.stale_callback_on_delay:
            callback, context = self.decoder_callbacks[0]
            detection, text = self.decoded_detection(text=b'Id:0xDEADBEEF')
            callback(ctypes.byref(detection), text, context)
        if self.stop_at_delay is not None and self.delays >= self.stop_at_delay[0]:
            self.stop = self.stop_at_delay[1]

    def run(self, lib, payload):
        keepalive = LfV2(*payload)
        return bool(lib.tire_schedule_run_with_hooks(ctypes.byref(keepalive), None, ctypes.byref(self.hooks)))


def windows(fake):
    return [event for event in fake.events if event[0] == 5]


def decode_window(body):
    assert len(body) == 11
    return struct.unpack('<BBIHBH', body)


def test_normal_both_frequencies_order_coverage_and_restoration(schedule):
    fake = FakeRadio()
    assert fake.run(schedule, (100, 500, 1000, 3, 0))
    assert fake.acquire_count == 1
    assert fake.release_calls == [True]
    assert fake.free_count == 1
    assert fake.stops == fake.successful_starts
    assert fake.lf_starts == fake.lf_stops == 1
    assert [(kind, body[0:2]) for kind, body, _ in fake.events] == [
        (5, b'\x01\x04'), (5, b'\x01\x04'),
        (4, b'\x01H'), (4, b'\x02H'),
        (5, b'\x02\x04'), (5, b'\x02\x04'),
    ]
    assert [decode_window(body)[2] for kind, body, _ in windows(fake)] == [
        315000000, 433920000, 315000000, 433920000]
    assert [decode_window(body)[3] for kind, body, _ in windows(fake)] == [500, 500, 1000, 1000]
    assert all(decode_window(body)[4] == 0 for _, body, _ in windows(fake))
    # No installed TPMS decoder means no fabricated TPMS readings or sensor IDs.
    assert all(kind != 3 for kind, _, _ in fake.events)


def test_coverage_unknown_splits_bounded_window_across_real_presets(schedule):
    fake = FakeRadio()
    fake.coverage[433920000] = (5, 0)  # COVERAGE_UNKNOWN; no proof of preset coverage
    assert fake.run(schedule, (100, 501, 1003, 2, 0))
    record = [decode_window(body) for _, body, _ in windows(fake)]
    assert [(row[1], row[3], row[5]) for row in record] == [(5, 501, 15), (5, 1003, 15)]
    decode_starts = [start for start in fake.starts if start[2]]
    assert len(decode_starts) == 8
    assert [preset for _, preset, _ in decode_starts] == [0, 1, 2, 3] * 2
    assert fake.stops == fake.successful_starts
    assert fake.release_calls == [True]


def test_empty_frequency_mask_is_lf_only_without_unknown_decoder_claim(schedule):
    fake = FakeRadio()
    assert fake.run(schedule, (100, 1000, 2000, 0, 0))
    assert fake.acquire_count == 0  # schedule deliberately does not park an unused receiver
    assert fake.release_calls == [False]
    assert fake.alloc_count == 0
    assert windows(fake) == []
    assert [kind for kind, _, _ in fake.events] == [4, 4]


def test_decoder_payload_unchanged_and_not_invented_from_window_count(schedule):
    fake = FakeRadio()
    fake.coverage[433920000] = (1, 0x4)
    text = b'Schrader GG4\r\nId:0x1A2B3C4D\r\nTemp:21 C Bar:2.3'
    fake.inject_text = text
    fake.inject_on_delay = 1
    assert fake.run(schedule, (100, 100, 100, 2, 0))
    decoded = [body for kind, body, _ in fake.events if kind == 3]
    assert len(decoded) == 1
    body = decoded[0]
    assert len(body) == 23 + len(text)
    assert struct.unpack('<IbBB', body[:7]) == (433920000, -71, 15, len(text))
    assert body[7:23] == b'Schrader GG4'.ljust(16, b'\x00')
    assert body[23:] == text  # phone-side TpmsFrameParser remains authoritative
    counts = [decode_window(body)[4] for _, body, _ in windows(fake)]
    assert counts[0] == 1
    assert fake.stops == fake.successful_starts


def test_stale_callback_cannot_alias_post_window(schedule):
    fake = FakeRadio()
    fake.coverage[433920000] = (1, 0x4)
    fake.inject_text = b'Id:0x11111111'
    fake.inject_on_delay = 1
    # PRE=100 ms (two slices), LF=100 (two), first POST callback is stale PRE.
    fake.stale_callback_on_delay = 5
    assert fake.run(schedule, (100, 100, 100, 2, 0))
    decoded = [body for kind, body, _ in fake.events if kind == 3]
    assert len(decoded) == 1
    assert decoded[0].endswith(b'Id:0x11111111')
    assert fake.stops == fake.successful_starts


@pytest.mark.parametrize(('stop_at', 'expected_phase', 'expected_output', 'stop_reason'), [
    (5, 1, [], 0),       # PRE: no LF start
    (25, 2, [1, 2], 0), # POST: LF already stopped normally
])
def test_cancel_pre_and_post(schedule, stop_at, expected_phase, expected_output, stop_reason):
    fake = FakeRadio()
    fake.stop_at_delay = (stop_at, 1)
    assert fake.run(schedule, (100, 1000, 1000, 1, 0))
    records = windows(fake)
    assert len(records) == (1 if expected_phase == 1 else 2)
    phase, status, _, actual, _, _ = decode_window(records[-1][1])
    assert (phase, status, actual) == (expected_phase, 2, 250 if expected_phase == 1 else 150)
    assert [body[0] for kind, body, _ in fake.events if kind == 4] == expected_output
    outputs = [body for kind, body, _ in fake.events if kind == 4]
    if outputs:
        assert outputs[-1][7] == stop_reason
    assert fake.lf_starts <= 1  # no teardown retransmission
    assert fake.release_calls == [True]
    assert fake.stops == fake.successful_starts


@pytest.mark.parametrize(('stop_code', 'wire_reason'), [(1, 1), (2, 2), (3, 3), (4, 4)])
def test_stop_reasons_during_lf(schedule, stop_code, wire_reason):
    fake = FakeRadio()
    # PRE 100ms = two delay slices, stop on first LF delay slice.
    fake.stop_at_delay = (3, stop_code)
    assert fake.run(schedule, (100, 100, 1000, 1, 0))
    outputs = [body for kind, body, _ in fake.events if kind == 4]
    assert [body[0] for body in outputs] == [1, 2]
    assert outputs[1][7] == wire_reason
    assert windows(fake)[-1][1][0] == 1  # cancellation skips POST
    assert fake.lf_starts == 1


def test_allocation_and_tune_failures_are_unknown_and_lf_still_runs(schedule):
    fake = FakeRadio()
    fake.alloc_ok = False
    assert fake.run(schedule, (100, 0, 0, 3, 0))
    assert [decode_window(body)[1] for _, body, _ in windows(fake)] == [3, 3, 3, 3]
    assert [kind for kind, _, _ in fake.events][-4:] == [4, 4, 5, 5]
    assert fake.free_count == 0
    assert fake.release_calls == [True]

    fake = FakeRadio()
    fake.start_failures = {1}  # first prepare/tune at 315 MHz
    assert fake.run(schedule, (100, 0, 0, 3, 0))
    by_frequency = [decode_window(body) for _, body, _ in windows(fake)]
    assert [(row[2], row[1]) for row in by_frequency] == [
        (315000000, 3), (433920000, 4), (315000000, 3), (433920000, 4)]
    assert fake.stops == fake.successful_starts
    assert fake.release_calls == [True]


def test_park_failure_lf_start_failure_and_all_cleanup_exits(schedule):
    fake = FakeRadio()
    fake.acquire_result = False
    assert fake.run(schedule, (100, 0, 0, 1, 0))
    assert fake.alloc_count == 0
    assert windows(fake)[0][1][1] == 3


def test_output_start_only_after_success_and_failure_returns_refusal(schedule):
    fake = FakeRadio()
    fake.lf_start_ok = False
    assert not fake.run(schedule, (100, 0, 0, 1, 0))
    assert [kind for kind, _, _ in fake.events] == [5]
    assert fake.lf_stops == 0
    assert fake.free_count == 1
    assert fake.release_calls == [True]


def test_emission_drop_does_not_inflate_emitted_decoder_count(schedule):
    fake = FakeRadio()
    fake.coverage[433920000] = (1, 0x4)
    fake.inject_text = b'Id:0x12345678'
    fake.inject_on_delay = 1
    fake.emission_limit = 0
    assert fake.run(schedule, (100, 100, 0, 2, 0))
    assert all(not accepted for _, _, accepted in fake.events)
    assert decode_window(windows(fake)[0][1])[4] == 0


def test_exact_8000_ms_schedule_boundary_without_universal_five_second_window(schedule):
    fake = FakeRadio()
    assert fake.run(schedule, (2000, 1000, 2000, 3, 0))
    assert fake.now == 8000
    assert len(windows(fake)) == 4
    assert fake.lf_starts == 1
    assert fake.release_calls == [True]


def test_hooks_are_validated_before_any_radio_action(schedule):
    fake = FakeRadio()
    hooks = fake.hooks
    hooks.now_ms = Now()
    assert not fake.run(schedule, (100, 0, 0, 3, 0))
    assert fake.acquire_count == 0
