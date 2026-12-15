#!/usr/bin/env python3
"""A stand-in for an ESP ROM serial bootloader on a TCP port, used to record what esptool
sends so the app's flasher (app/src/main/java/com/flockyou/scanner/esp/flash) can be tested
against the same bytes.

It answers every request with success, keeps a model of the flash so SPI_FLASH_MD5 is real,
and writes each request frame (SLIP-decoded) as one hex line to the trace file.

Usage: fake_rom.py <port> <chip_id | esp32> <trace file>

"esp32" models the ESP32, whose ROM has no GET_SECURITY_INFO and is recognised by a magic
word in its ROM.
"""
import hashlib
import socket
import struct
import sys

SYNC, WRITE_REG, READ_REG = 0x08, 0x09, 0x0A
FLASH_BEGIN, FLASH_DATA, FLASH_END = 0x02, 0x03, 0x04
SPI_SET_PARAMS, SPI_ATTACH, SPI_FLASH_MD5, GET_SECURITY_INFO = 0x0B, 0x0D, 0x13, 0x14


def slip_encode(payload: bytes) -> bytes:
    return b"\xc0" + payload.replace(b"\xdb", b"\xdb\xdd").replace(b"\xc0", b"\xdb\xdc") + b"\xc0"


def slip_decode(frame: bytes) -> bytes:
    return frame.replace(b"\xdb\xdc", b"\xc0").replace(b"\xdb\xdd", b"\xdb")


def main() -> None:
    port, trace_path = int(sys.argv[1]), sys.argv[3]
    chip_id = None if sys.argv[2] == "esp32" else int(sys.argv[2])
    flash = bytearray(b"\xff" * (4 * 1024 * 1024))
    write_at = 0
    server = socket.socket()
    server.setsockopt(socket.SOL_SOCKET, socket.SO_REUSEADDR, 1)
    server.bind(("127.0.0.1", port))
    server.listen(1)
    conn, _ = server.accept()
    trace = open(trace_path, "w")
    buffer = b""

    def reply(op: int, value: int = 0, data: bytes = b"", status: bytes = b"\x00\x00") -> None:
        body = data + status + b"\x00\x00"  # status, error, two reserved bytes (ROM)
        conn.sendall(slip_encode(struct.pack("<BBHI", 1, op, len(body), value) + body))

    while True:
        chunk = conn.recv(65536)
        if not chunk:
            break
        buffer += chunk
        while True:
            start = buffer.find(b"\xc0")
            end = buffer.find(b"\xc0", start + 1) if start >= 0 else -1
            if end < 0:
                break
            frame, buffer = buffer[start + 1:end], buffer[end + 1:]
            if not frame:
                buffer = b"\xc0" + buffer
                continue
            packet = slip_decode(frame)
            trace.write(packet.hex() + "\n")
            trace.flush()
            _, op, _size, _chk = struct.unpack("<BBHI", packet[:8])
            data = packet[8:]
            if op == SYNC:
                for _ in range(8):
                    reply(op, 0x20120707)
            elif op == GET_SECURITY_INFO and chip_id is None:
                reply(op, 0, status=b"\x01\x05")  # ROM_INVALID_RECV_MSG
            elif op == GET_SECURITY_INFO:
                reply(op, 0, struct.pack("<IB7BII", 0, 0, *([0] * 7), chip_id, 0))
            elif op == READ_REG:
                address = struct.unpack("<I", data[:4])[0]
                reply(op, 0x00F01D83 if chip_id is None and address == 0x40001000 else 0)
            elif op == FLASH_BEGIN:
                erase, _blocks, _block_size, offset = struct.unpack("<IIII", data[:16])
                flash[offset:offset + erase] = b"\xff" * erase
                write_at = offset
                reply(op)
            elif op == FLASH_DATA:
                size = struct.unpack("<I", data[:4])[0]
                flash[write_at:write_at + size] = data[16:16 + size]
                write_at += size
                reply(op)
            elif op == SPI_FLASH_MD5:
                addr, size = struct.unpack("<II", data[:8])
                reply(op, 0, hashlib.md5(bytes(flash[addr:addr + size])).hexdigest().encode())
            else:
                reply(op)


if __name__ == "__main__":
    main()
