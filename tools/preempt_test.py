#!/usr/bin/env python3
"""Does a second sender get the speaker while a first one still holds it?

Two classic-AirPlay senders are imitated from this machine: A announces a session and stays
connected (like a paused iPhone), then B announces one. The receiver must end A, answer B, and go on
answering new connections. No audio is sent. Whoever is playing on the speaker is interrupted.

usage: preempt_test.py <host> [port=7000] [rounds=1]
exit 0 = passed, 1 = failed (B or a later connection got no answer)
"""
import socket, sys, time

host = sys.argv[1]
port = int(sys.argv[2]) if len(sys.argv) > 2 else 7000
rounds = int(sys.argv[3]) if len(sys.argv) > 3 else 1
me = socket.gethostbyname(socket.gethostname()) if False else "0.0.0.0"


def request(sock, method, uri, headers=None, body=b"", timeout=6):
    head = "%s %s RTSP/1.0\r\nCSeq: 1\r\nUser-Agent: preempt-test\r\n" % (method, uri)
    for k, v in (headers or {}).items():
        head += "%s: %s\r\n" % (k, v)
    if body:
        head += "Content-Length: %d\r\n" % len(body)
    sock.settimeout(timeout)
    try:
        sock.sendall(head.encode() + b"\r\n" + body)
        data = b""
        while b"\r\n\r\n" not in data:
            chunk = sock.recv(65536)
            if not chunk:
                return "CLOSED"
            data += chunk
        return data.split(b"\r\n", 1)[0].decode("latin1")
    except socket.timeout:
        return "NO ANSWER in %d s" % timeout
    except OSError as e:
        return "ERROR %s" % e


def announce(name):
    s = socket.create_connection((host, port), timeout=6)
    sdp = ("v=0\r\no=iTunes 1 0 IN IP4 %s\r\ns=%s\r\nc=IN IP4 %s\r\nt=0 0\r\nm=audio 0 RTP/AVP 96\r\n"
           "a=rtpmap:96 AppleLossless\r\na=fmtp:96 352 0 16 40 10 14 2 255 0 0 44100\r\n" % (me, name, host)).encode()
    return s, request(s, "ANNOUNCE", "rtsp://%s/1" % host, {"Content-Type": "application/sdp"}, sdp)


def alive():
    try:
        s = socket.create_connection((host, port), timeout=6)
    except OSError as e:
        return "CONNECT FAILED %s" % e
    r = request(s, "GET", "/info")
    s.close()
    return r


def closed(sock):
    sock.settimeout(1.5)
    try:
        return sock.recv(1) == b""
    except socket.timeout:
        return False
    except OSError:
        return True


ok = True
print("before: new connection ->", alive())
for i in range(rounds):
    a, ra = announce("A")
    print("round %d: A announces -> %s" % (i + 1, ra))
    time.sleep(1.0)
    b, rb = announce("B")
    print("round %d: B announces while A is connected -> %s" % (i + 1, rb))
    print("round %d: A was disconnected by the receiver: %s" % (i + 1, closed(a)))
    probe = alive()
    print("round %d: new connection afterwards -> %s" % (i + 1, probe))
    ok = ok and " 200 " in (rb + " ") and " 200 " in (probe + " ")
    for s in (a, b):
        try:
            s.close()
        except OSError:
            pass
    time.sleep(1.5)
print("PASSED" if ok else "FAILED")
sys.exit(0 if ok else 1)
