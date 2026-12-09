"""Stand-ins that note everything reaching them, run by inside.sh inside the seal's own network.

    listen.py <log.jsonl> <uid>

- DNS on port 53, over UDP and TCP, on 127.0.0.1 and ::1: notes the name and the type of record
  asked for. A question for an IPv4 address (type A) gets 127.0.0.1 back, so a program that looked
  a name up goes on to connect, and the stand-ins on ports 80 and 443 see that too. Every other
  question gets an answer with no records.
- Ports 80 and 443 over TCP, on both loopback addresses: note the connection and how many bytes
  came first, the request line and Host for plain HTTP, and the server name a TLS client asked for.
- The local sockets of systemd-resolved and nscd, through which a program can look a name up
  without sending any DNS: note the connection.
- The desktop's two message buses (D-Bus), the session bus and the system bus: note the
  connection. A desktop toolkit tries the session bus on its own, so sealed.py lists these for
  information rather than failing the run on them.

Every stand-in closes a connection once it has noted it. The log is one JSON object a line; the
first is {"kind": "ready"}, written once every stand-in is listening.
"""
import json
import os
import socket
import sys
import threading
import time

LOG = open(sys.argv[1], "a")
UID = sys.argv[2]
LOCK = threading.Lock()

LOOKUP_SOCKETS = ("/run/systemd/resolve/io.systemd.Resolve", "/run/nscd/socket")
BUS_SOCKETS = (f"/run/user/{UID}/bus", "/run/dbus/system_bus_socket")


def note(**fields):
    with LOCK:
        LOG.write(json.dumps(dict(fields, t=round(time.time(), 2))) + "\n")
        LOG.flush()


def question(message):
    """The name and record type of a DNS message's first question, and where the question ends."""
    labels, i = [], 12
    while i < len(message) and message[i]:
        labels.append(message[i + 1:i + 1 + message[i]].decode(errors="replace"))
        i += 1 + message[i]
    qtype = int.from_bytes(message[i + 1:i + 3], "big") if i + 3 <= len(message) else 0
    return ".".join(labels), qtype, i + 5


def dns_udp(family, address):
    s = socket.socket(family, socket.SOCK_DGRAM)
    s.bind((address, 53))
    while True:
        message, sender = s.recvfrom(4096)
        name, qtype, end = question(message)
        note(kind="dns", name=name, qtype=qtype, via="udp")
        answer = b""
        if qtype == 1:
            answer = b"\xc0\x0c\x00\x01\x00\x01\x00\x00\x00\x01\x00\x04" + bytes([127, 0, 0, 1])
        header = (message[:2] + b"\x81\x80\x00\x01" + (b"\x00\x01" if answer else b"\x00\x00")
                  + b"\x00\x00\x00\x00")
        s.sendto(header + message[12:end] + answer, sender)


def server_name(hello):
    """The server name (SNI) in a TLS ClientHello, or None."""
    try:
        if hello[0] != 0x16 or hello[5] != 0x01:
            return None
        i = 5 + 4 + 2 + 32
        i += 1 + hello[i]
        i += 2 + int.from_bytes(hello[i:i + 2], "big")
        i += 1 + hello[i]
        end = i + 2 + int.from_bytes(hello[i:i + 2], "big")
        i += 2
        while i + 4 <= end:
            kind = int.from_bytes(hello[i:i + 2], "big")
            length = int.from_bytes(hello[i + 2:i + 4], "big")
            if kind == 0:
                name_length = int.from_bytes(hello[i + 7:i + 9], "big")
                return hello[i + 9:i + 9 + name_length].decode(errors="replace")
            i += 4 + length
    except IndexError:
        return None
    return None


def accept_forever(s, describe):
    s.listen(16)
    while True:
        connection, _ = s.accept()
        connection.settimeout(3)
        try:
            first = connection.recv(65536)
        except OSError:
            first = b""
        note(**describe(first))
        connection.close()


def tcp(family, address, port):
    s = socket.socket(family, socket.SOCK_STREAM)
    s.setsockopt(socket.SOL_SOCKET, socket.SO_REUSEADDR, 1)
    if family == socket.AF_INET6:
        s.setsockopt(socket.IPPROTO_IPV6, socket.IPV6_V6ONLY, 1)
    s.bind((address, port))

    def describe(first):
        fields = {"kind": "tcp", "port": port, "address": address, "bytes": len(first)}
        if port == 53 and len(first) > 2:
            fields.update(kind="dns", via="tcp")
            fields["name"], fields["qtype"], _ = question(first[2:])
        elif first[:1] == b"\x16":
            fields["tls_server_name"] = server_name(first)
        elif first:
            lines = first.split(b"\r\n")
            fields["request"] = lines[0][:200].decode(errors="replace")
            hosts = [l[5:].strip() for l in lines if l[:5].lower() == b"host:"]
            if hosts:
                fields["host"] = hosts[0].decode(errors="replace")
        return fields

    accept_forever(s, describe)


def unix(path, kind):
    os.makedirs(os.path.dirname(path), exist_ok=True)
    s = socket.socket(socket.AF_UNIX, socket.SOCK_STREAM)
    s.bind(path)
    accept_forever(s, lambda first: {"kind": kind, "path": path, "bytes": len(first)})


servers = []
for family, address in ((socket.AF_INET, "127.0.0.1"), (socket.AF_INET6, "::1")):
    servers.append((dns_udp, (family, address)))
    for port in (53, 80, 443):
        servers.append((tcp, (family, address, port)))
servers += [(unix, (path, "lookup-socket")) for path in LOOKUP_SOCKETS]
servers += [(unix, (path, "bus")) for path in BUS_SOCKETS]

for target, args in servers:
    threading.Thread(target=target, args=args, daemon=True).start()
# Every bind happens at the top of its thread. Wait until each socket file exists, and a moment more
# for the ports, before saying ready.
deadline = time.time() + 10
while time.time() < deadline and not all(os.path.exists(p) for p in LOOKUP_SOCKETS + BUS_SOCKETS):
    time.sleep(0.05)
time.sleep(0.3)
note(kind="ready")
while True:
    time.sleep(1)
