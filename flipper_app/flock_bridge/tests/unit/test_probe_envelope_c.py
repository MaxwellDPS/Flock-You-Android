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
    for offset, value in ((8, 2), (9, 0x0D), (9, 0x19)):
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


def test_status_tail_layout_and_legacy_prefix(protocol):
    status = protocol.Status()
    status.ints[:] = [1, 2, 3, 4, 5, 6, 7]
    status.uptime = 0x01020304
    status.counts[:] = [10, 11, 12, 13, 14, 15]
    tail = protocol.Tail(schema=1, implemented=0x5FF, protocol=2, caps=0x12345678, armed=1, remaining=0xAABBCCDD)
    out = ctypes.create_string_buffer(512)
    written = protocol.flock_protocol_serialize_status_with_probe_tail(
        ctypes.byref(status), ctypes.byref(tail), out, len(out))
    assert ctypes.sizeof(status) == 23
    assert ctypes.sizeof(tail) == 19
    assert written == 46
    assert out.raw[:4] == bytes([1, 6, 42, 0])
    assert out.raw[27:46] == struct.pack('<BQBIBI', 1, 0x5FF, 2, 0x12345678, 1, 0xAABBCCDD)
    assert out.raw[11] == 4  # unchanged legacy uptime prefix begins at frame offset 4 + 7
