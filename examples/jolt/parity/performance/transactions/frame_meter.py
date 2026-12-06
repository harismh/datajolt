#!/usr/bin/env python3
"""One-connection transparent TCP frame/byte meter for local Datalevin probes."""
import argparse
import json
import socket
import threading
from pathlib import Path


class Frames:
    def __init__(self):
        self.data = bytearray()
        self.protocol = None
        self.sizes = []

    def feed(self, chunk):
        self.data.extend(chunk)
        while True:
            if self.protocol is None:
                if len(self.data) < 4:
                    return
                if self.data[:4] == b"JLT1":
                    self.protocol = "JLT1"
                else:
                    self.protocol = "datalevin-5-byte"
            header = 8 if self.protocol == "JLT1" else 5
            if len(self.data) < header:
                return
            if self.protocol == "JLT1":
                size = int.from_bytes(self.data[4:8], "big", signed=True)
                total = 8 + size
            else:
                total = int.from_bytes(self.data[1:5], "big", signed=True)
                size = total - 5
            if size < 0 or total < header:
                raise ValueError(f"invalid {self.protocol} frame header")
            if len(self.data) < total:
                return
            self.sizes.append(total)
            del self.data[:total]


def pump(source, destination, label, result, stopped):
    frames = Frames()
    count = 0
    try:
        while True:
            chunk = source.recv(65536)
            if not chunk:
                break
            count += len(chunk)
            frames.feed(chunk)
            destination.sendall(chunk)
    finally:
        result[label] = {"bytes": count, "frames": len(frames.sizes),
                         "frame_bytes": sum(frames.sizes),
                         "frame_sizes": frames.sizes,
                         "protocol": frames.protocol,
                         "partial_bytes": len(frames.data)}
        try:
            destination.shutdown(socket.SHUT_WR)
        except OSError:
            pass
        stopped.set()


def main():
    p = argparse.ArgumentParser(description=__doc__)
    p.add_argument("--listen", type=int, required=True)
    p.add_argument("--target", type=int, required=True)
    p.add_argument("--output", type=Path, required=True)
    p.add_argument("--connections", type=int, default=1,
                   help="number of client TCP sessions to capture (JVM auth uses a separate session)")
    a = p.parse_args()
    report = {"connections": []}
    listener = socket.socket()
    listener.setsockopt(socket.SOL_SOCKET, socket.SO_REUSEADDR, 1)
    listener.bind(("127.0.0.1", a.listen))
    listener.listen(1)
    threads = []
    sockets = []
    for _ in range(a.connections):
        client, _ = listener.accept()
        server = socket.create_connection(("127.0.0.1", a.target))
        sockets.extend([client, server])
        connection = {}
        report["connections"].append(connection)
        stopped = threading.Event()
        pair = [
            threading.Thread(target=pump, args=(client, server, "client_to_server", connection, stopped)),
            threading.Thread(target=pump, args=(server, client, "server_to_client", connection, stopped)),
        ]
        threads.extend(pair)
        for thread in pair:
            thread.start()
    for thread in threads:
        thread.join()
    for sock in sockets:
        sock.close()
    listener.close()
    a.output.write_text(json.dumps(report, indent=2, sort_keys=True) + "\n")
    if any(row["partial_bytes"] for conn in report["connections"] for row in conn.values()):
        raise SystemExit("connection ended with a partial frame")
    print("FRAME-METER-OK", a.output)


if __name__ == "__main__":
    main()
