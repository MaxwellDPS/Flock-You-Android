#!/usr/bin/env python3
"""Lends a serial port on this computer to the app's flasher code running in a JVM test
(EspHardwareFlashTest), so the Kotlin ROM loader can be tried on a real board without a phone.

Two TCP ports on localhost: <port> carries the serial bytes both ways, <port>+1 takes
one-line commands for the control lines: "D0"/"D1" (DTR), "R0"/"R1" (RTS), answered "ok".
A chip on its own USB port leaves the bus when it restarts; the serial port is then reopened
until it is back.

Needs pyserial. Usage: serial_bridge.py /dev/cu.usbmodemXXXX <port>
"""
import socket
import sys
import threading
import time

import serial


class Port:
    def __init__(self, path: str):
        self.path = path
        self.lock = threading.Lock()
        self.serial = None
        self.dtr = False
        self.rts = False
        self.open()

    def open(self) -> None:
        deadline = time.time() + 15
        while True:
            try:
                s = serial.Serial()
                s.port = self.path
                s.baudrate = 115200
                s.timeout = 0.02
                s.dtr = self.dtr
                s.rts = self.rts
                s.open()
                self.serial = s
                return
            except (OSError, serial.SerialException):
                if time.time() > deadline:
                    raise
                time.sleep(0.2)

    def reopen(self) -> None:
        with self.lock:
            try:
                self.serial.close()
            except Exception:
                pass
            time.sleep(0.3)
            self.open()

    def call(self, action):
        for _ in range(2):
            try:
                with self.lock:
                    return action(self.serial)
            except (OSError, serial.SerialException):
                self.reopen()
        return None


def control(port: Port, listen: socket.socket) -> None:
    conn, _ = listen.accept()
    for line in conn.makefile("r"):
        line = line.strip()
        value = line[1:] == "1"
        if line[:1] == "D":
            port.dtr = value
            port.call(lambda s: setattr(s, "dtr", value))
        elif line[:1] == "R":
            port.rts = value
            port.call(lambda s: setattr(s, "rts", value))
        conn.sendall(b"ok\n")


def main() -> None:
    path, tcp = sys.argv[1], int(sys.argv[2])
    port = Port(path)
    data_listen, control_listen = socket.socket(), socket.socket()
    for sock, number in ((data_listen, tcp), (control_listen, tcp + 1)):
        sock.setsockopt(socket.SOL_SOCKET, socket.SO_REUSEADDR, 1)
        sock.bind(("127.0.0.1", number))
        sock.listen(1)
    threading.Thread(target=control, args=(port, control_listen), daemon=True).start()
    print("ready", flush=True)
    conn, _ = data_listen.accept()
    conn.setblocking(False)
    while True:
        try:
            outgoing = conn.recv(65536)
            if outgoing == b"":
                return
            port.call(lambda s: s.write(outgoing))
        except BlockingIOError:
            pass
        incoming = port.call(lambda s: s.read(4096))
        if incoming:
            conn.setblocking(True)
            conn.sendall(incoming)
            conn.setblocking(False)


if __name__ == "__main__":
    main()
