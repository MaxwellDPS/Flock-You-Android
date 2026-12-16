import ctypes
import os
from pathlib import Path
import struct
import subprocess

import pytest


@pytest.fixture(scope='module')
def protocol(tmp_path_factory):
    root = Path(__file__).parents[2]
    out = tmp_path_factory.mktemp('probe_protocol_c') / 'libprobe_protocol.dylib'
    sources = [
        root / 'protocol' / 'proto_parse.c',
        root / 'protocol' / 'proto_serialize.c',
        root / 'protocol' / 'proto_probe_envelope.c',
        root / 'protocol' / 'proto_parse_probes.c',
    ]
    subprocess.run([
        os.environ.get('CC', 'cc'), '-std=c11', '-shared', '-fPIC', '-Wall', '-Wextra', '-Werror',
        f'-I{root / "protocol"}', *(str(source) for source in sources), '-o', str(out)
    ], check=True)
    lib = ctypes.CDLL(str(out))

    class Header(ctypes.Structure):
        _pack_ = 1
        _fields_ = [('version', ctypes.c_uint8), ('type', ctypes.c_uint8),
                    ('payload_length', ctypes.c_uint16)]

    class Request(ctypes.Structure):
        _pack_ = 1
        _fields_ = [('op_id', ctypes.c_uint32), ('schema', ctypes.c_uint8),
                    ('inner_type', ctypes.c_uint8), ('total_param_len', ctypes.c_uint16),
                    ('chunk_count', ctypes.c_uint16)]

    class Chunk(ctypes.Structure):
        _pack_ = 1
        _fields_ = [('op_id', ctypes.c_uint32), ('chunk_index', ctypes.c_uint16)]

    class LfV2(ctypes.Structure):
        _pack_ = 1
        _fields_ = [('duration', ctypes.c_uint16), ('pre', ctypes.c_uint16),
                    ('post', ctypes.c_uint16), ('mask', ctypes.c_uint8),
                    ('profile', ctypes.c_uint8)]

    class Status(ctypes.Structure):
        _pack_ = 1
        _fields_ = [('ints', ctypes.c_uint8 * 7), ('uptime', ctypes.c_uint32),
                    ('counts', ctypes.c_uint16 * 6)]

    class Tail(ctypes.Structure):
        _pack_ = 1
        _fields_ = [('schema', ctypes.c_uint8), ('implemented', ctypes.c_uint64),
                    ('protocol', ctypes.c_uint8), ('caps', ctypes.c_uint32),
                    ('armed', ctypes.c_uint8), ('remaining', ctypes.c_uint32)]

    lib.Header = Header
    lib.Request = Request
    lib.Chunk = Chunk
    lib.Status = Status
    lib.Tail = Tail
    lib.LfV2 = LfV2
    lib.flock_protocol_parse_probe_request.argtypes = [ctypes.c_void_p, ctypes.c_size_t, ctypes.POINTER(Request)]
    lib.flock_protocol_parse_probe_request.restype = ctypes.c_bool
    lib.flock_protocol_parse_probe_chunk.argtypes = [ctypes.c_void_p, ctypes.c_size_t, ctypes.POINTER(Chunk)]
    lib.flock_protocol_parse_probe_chunk.restype = ctypes.c_bool
    lib.flock_protocol_parse_probe_cancel.argtypes = [ctypes.c_void_p, ctypes.c_size_t, ctypes.POINTER(ctypes.c_uint32)]
    lib.flock_protocol_parse_probe_cancel.restype = ctypes.c_bool
    lib.flock_protocol_create_probe_result.argtypes = [
        ctypes.c_uint32, ctypes.c_uint8, ctypes.c_uint8, ctypes.c_int, ctypes.c_uint8,
        ctypes.c_uint32, ctypes.c_char_p, ctypes.c_void_p, ctypes.c_size_t]
    lib.flock_protocol_create_probe_result.restype = ctypes.c_size_t
    lib.flock_protocol_create_probe_observation.argtypes = [
        ctypes.c_uint32, ctypes.c_uint8, ctypes.c_uint8, ctypes.c_int, ctypes.c_uint8,
        ctypes.c_uint32, ctypes.c_void_p, ctypes.c_uint16, ctypes.c_void_p, ctypes.c_size_t]
    lib.flock_protocol_create_probe_observation.restype = ctypes.c_size_t
    lib.flock_protocol_serialize_status_with_probe_tail.argtypes = [
        ctypes.POINTER(Status), ctypes.POINTER(Tail), ctypes.c_void_p, ctypes.c_size_t]
    lib.flock_protocol_serialize_status_with_probe_tail.restype = ctypes.c_size_t
    lib.flock_protocol_parse_lf_probe_v2.argtypes = [
        ctypes.c_void_p, ctypes.c_size_t, ctypes.POINTER(LfV2)]
    lib.flock_protocol_parse_lf_probe_v2.restype = ctypes.c_bool
    lib.flock_protocol_create_rf_output_event_data.argtypes = [
        ctypes.c_uint8, ctypes.c_uint32, ctypes.c_uint16, ctypes.c_uint8,
        ctypes.c_void_p, ctypes.c_size_t]
    lib.flock_protocol_create_rf_output_event_data.restype = ctypes.c_size_t
    lib.flock_protocol_create_tpms_listen_window_data.argtypes = [
        ctypes.c_uint8, ctypes.c_uint8, ctypes.c_uint32, ctypes.c_uint16,
        ctypes.c_uint8, ctypes.c_uint16, ctypes.c_void_p, ctypes.c_size_t]
    lib.flock_protocol_create_tpms_listen_window_data.restype = ctypes.c_size_t
    lib.flock_protocol_probe_observation_fits.argtypes = [
        ctypes.c_uint16, ctypes.c_uint32, ctypes.c_uint16]
    lib.flock_protocol_probe_observation_fits.restype = ctypes.c_bool
    return lib


def buffer(frame):
    return ctypes.create_string_buffer(frame, len(frame))


def test_golden_request_and_exact_parse(protocol):
    golden = bytes.fromhex('01 23 0c 00 12 34 56 78 01 0e 02 00 01 00 c4 09')
    request = protocol.Request()
    assert protocol.flock_protocol_parse_probe_request(buffer(golden), len(golden), ctypes.byref(request))
    assert (request.op_id, request.schema, request.inner_type) == (0x78563412, 1, 0x0E)
    assert (request.total_param_len, request.chunk_count) == (2, 1)
    for malformed in (golden[:-1], golden + b'x', golden[:8] + b'\x03' + golden[9:]):
        assert not protocol.flock_protocol_parse_probe_request(buffer(malformed), len(malformed), ctypes.byref(request))


def test_request_rejects_zero_schema_inner_oversize_and_chunk_shape(protocol):
    base = bytearray(bytes.fromhex('01 23 0c 00 12 34 56 78 01 0e 02 00 01 00 c4 09'))
    mutations = []
    zero_op = bytearray(base)
    zero_op[4:8] = bytes(4)
    mutations.append(bytes(zero_op))
    for offset, value in ((8, 0), (8, 3), (9, 0x0D), (9, 0x19)):
        changed = bytearray(base)
        changed[offset] = value
        mutations.append(bytes(changed))
    changed = bytearray(base)
    changed[10:12] = struct.pack('<H', 2049)
    mutations.append(bytes(changed))
    changed = bytearray(base)
    changed[12:14] = struct.pack('<H', 2)
    changed[10:12] = struct.pack('<H', 3)
    changed[12:14] = struct.pack('<H', 17)
    mutations.append(bytes(changed))
    changed[12:14] = struct.pack('<H', 2)
    changed[10:12] = struct.pack('<H', 2)
    mutations.append(bytes(changed))
    for frame in mutations:
        request = protocol.Request()
        assert not protocol.flock_protocol_parse_probe_request(buffer(frame), len(frame), ctypes.byref(request))


def test_chunk_cancel_and_results(protocol):
    chunk_frame = bytes.fromhex('01 24 08 00 12 34 56 78 01 00 aa bb')
    chunk = protocol.Chunk()
    assert protocol.flock_protocol_parse_probe_chunk(buffer(chunk_frame), len(chunk_frame), ctypes.byref(chunk))
    assert (chunk.op_id, chunk.chunk_index) == (0x78563412, 1)
    for malformed in (chunk_frame + b'x', chunk_frame[:4] + b'\x00\x00\x00\x00' + chunk_frame[8:], chunk_frame[:8] + b'\x00' + chunk_frame[9:]):
        assert not protocol.flock_protocol_parse_probe_chunk(buffer(malformed), len(malformed), ctypes.byref(chunk))
    cancel = bytes.fromhex('01 25 04 00 12 34 56 78')
    op_id = ctypes.c_uint32()
    assert protocol.flock_protocol_parse_probe_cancel(buffer(cancel), len(cancel), ctypes.byref(op_id))
    assert op_id.value == 0x78563412
    assert not protocol.flock_protocol_parse_probe_cancel(buffer(cancel + b'x'), 9, ctypes.byref(op_id))
    out = ctypes.create_string_buffer(512)
    for result in range(6):
        size = protocol.flock_protocol_create_probe_result(
            0x78563412, 1, 0x0E, result, 5, 0x01020304, b'x', out, len(out))
        assert size == 18
        assert bytes(out.raw[:size]) == bytes.fromhex('01 43 0e 00 12 34 56 78 01 0e') + \
            bytes([result, 5]) + bytes.fromhex('04 03 02 01 01 78')
    assert protocol.flock_protocol_create_probe_result(
        1, 1, 0x0E, 99, 0, 1, None, out, len(out)) == 0
    assert protocol.flock_protocol_create_probe_result(
        1, 1, 0x0E, 1, 0, 1, b'x' * 64, out, 16) == 0
    assert protocol.flock_protocol_create_probe_result(
        1, 1, 0x0E, 1, 0, 1, b'x' * 64, out, len(out)) == 81


def test_observation_size_and_data_bounds(protocol):
    out = ctypes.create_string_buffer(512)
    data = ctypes.create_string_buffer(b'ok', 2)
    size = protocol.flock_protocol_create_probe_observation(
        1, 1, 0x10, 1, 3, 123, data, 2, out, len(out))
    assert size == 20
    assert out.raw[:size] == bytes.fromhex('01 44 10 00 01 00 00 00 01 10 01 03 7b 00 00 00 02 00 6f 6b')
    assert protocol.flock_protocol_create_probe_observation(
        1, 1, 0x10, 1, 0, 123, data, 2, out, 19) == 0
    oversized = ctypes.create_string_buffer(257)
    assert protocol.flock_protocol_create_probe_observation(
        1, 1, 0x10, 1, 0, 123, oversized, 257, out, len(out)) == 0
    assert protocol.flock_protocol_create_probe_observation(
        0, 1, 0x10, 1, 0, 123, data, 2, out, len(out)) == 0


def test_schema2_request_echo_and_lf_bounds(protocol):
    golden = bytes.fromhex(
        '01 23 12 00 12 34 56 78 02 0e 08 00 01 00 c4 09 f4 01 e8 03 03 00')
    request = protocol.Request()
    assert protocol.flock_protocol_parse_probe_request(buffer(golden), len(golden), ctypes.byref(request))
    assert (request.op_id, request.schema, request.total_param_len) == (0x78563412, 2, 8)
    out = ctypes.create_string_buffer(512)
    size = protocol.flock_protocol_create_probe_result(
        0x78563412, 2, 0x0E, 1, 0, 0x01020304, b'done', out, len(out))
    assert bytes(out.raw[:size]) == bytes.fromhex(
        '01 43 11 00 12 34 56 78 02 0e 01 00 04 03 02 01 04 64 6f 6e 65')
    data = ctypes.create_string_buffer(bytes.fromhex('01 48 e8 01 00 c4 09 00'), 8)
    obs_size = protocol.flock_protocol_create_probe_observation(
        0x78563412, 2, 0x0E, 4, 1, 123, data, 8, out, len(out))
    assert obs_size == 26
    assert bytes(out.raw[4:26]) == struct.pack('<IBBBBIH', 0x78563412, 2, 0x0E, 4, 1, 123, 8) + data.raw
    assert protocol.flock_protocol_create_probe_result(
        1, 0, 0x0E, 1, 0, 1, None, out, len(out)) == 0
    assert protocol.flock_protocol_create_probe_result(
        1, 3, 0x0E, 1, 0, 1, None, out, len(out)) == 0

    direct_lf = bytes.fromhex('01 0e 08 00 c4 09 f4 01 e8 03 03 00')
    parsed = protocol.LfV2()
    assert protocol.flock_protocol_parse_lf_probe_v2(buffer(direct_lf), len(direct_lf), ctypes.byref(parsed))
    assert (parsed.duration, parsed.pre, parsed.post, parsed.mask, parsed.profile) == (2500, 500, 1000, 3, 0)
    for frame in (direct_lf[:2] + b'\x07\x00' + direct_lf[4:-1],
                  direct_lf + b'x', direct_lf[:8] + b'\xd1\x07' + direct_lf[10:],
                  direct_lf[:10] + b'\x04' + direct_lf[11:]):
        assert not protocol.flock_protocol_parse_lf_probe_v2(buffer(frame), len(frame), ctypes.byref(parsed))
    for payload in (
            struct.pack('<HHHBB', 99, 0, 0, 0, 0),
            struct.pack('<HHHBB', 5001, 0, 0, 0, 0),
            struct.pack('<HHHBB', 1000, 1001, 0, 3, 0),
            struct.pack('<HHHBB', 1000, 0, 2001, 3, 0),
            struct.pack('<HHHBB', 1000, 0, 0, 0, 1),
            struct.pack('<HHHBB', 2001, 1000, 2000, 3, 0)):
        frame = bytes.fromhex('01 0e 08 00') + payload
        assert not protocol.flock_protocol_parse_lf_probe_v2(buffer(frame), len(frame), ctypes.byref(parsed))
    for payload in (struct.pack('<HHHBB', 2000, 1000, 2000, 3, 0),
                    struct.pack('<HHHBB', 100, 0, 0, 0, 0)):
        frame = bytes.fromhex('01 0e 08 00') + payload
        assert protocol.flock_protocol_parse_lf_probe_v2(buffer(frame), len(frame), ctypes.byref(parsed))


def test_exact_new_observation_serializers_and_budget(protocol):
    out = ctypes.create_string_buffer(16)
    size = protocol.flock_protocol_create_rf_output_event_data(
        1, 125000, 2500, 0, out, len(out))
    assert size == 8
    assert out.raw[:size] == bytes.fromhex('01 48 e8 01 00 c4 09 00')
    size = protocol.flock_protocol_create_tpms_listen_window_data(
        1, 1, 315000000, 500, 255, 0x000F, out, len(out))
    assert size == 11
    assert out.raw[:size] == bytes.fromhex('01 01 c0 84 c6 12 f4 01 ff 0f 00')
    assert protocol.flock_protocol_create_rf_output_event_data(
        0, 125000, 1, 0, out, len(out)) == 0
    assert protocol.flock_protocol_create_rf_output_event_data(
        2, 125000, 1, 4, out, 7) == 0
    assert protocol.flock_protocol_create_tpms_listen_window_data(
        2, 5, 433920000, 1, 0, 0, out, 10) == 0
    assert protocol.flock_protocol_create_tpms_listen_window_data(
        2, 6, 433920000, 1, 0, 0, out, len(out)) == 0
    for count, size, data_len, expected in (
            (0, 0, 0, True), (31, 4095, 1, True), (32, 0, 1, False),
            (0, 4096, 1, False), (0, 4095, 2, False),
            (0, 4095, 0, True), (0, 0, 256, True), (0, 0, 257, False)):
        assert protocol.flock_protocol_probe_observation_fits(count, size, data_len) == expected


def test_status_tail_layout_and_legacy_prefix(protocol):
    status = protocol.Status()
    status.ints[:] = [1, 2, 3, 4, 5, 6, 7]
    status.uptime = 0x01020304
    status.counts[:] = [10, 11, 12, 13, 14, 15]
    tail = protocol.Tail(schema=2, implemented=0x5FF, protocol=2, caps=0x12345678, armed=1, remaining=0xAABBCCDD)
    out = ctypes.create_string_buffer(512)
    written = protocol.flock_protocol_serialize_status_with_probe_tail(
        ctypes.byref(status), ctypes.byref(tail), out, len(out))
    assert ctypes.sizeof(status) == 23
    assert ctypes.sizeof(tail) == 19
    assert written == 46
    assert out.raw[:4] == bytes([1, 6, 42, 0])
    assert out.raw[27:46] == struct.pack('<BQBIBI', 2, 0x5FF, 2, 0x12345678, 1, 0xAABBCCDD)
    assert out.raw[11] == 4  # unchanged legacy uptime prefix begins at frame offset 4 + 7
