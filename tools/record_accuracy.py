"""Record a terminal stream from the isolated test server while running workloads,
then save the server's own text rendering for comparison.

Usage: python3 -I tools/record_accuracy.py SOCK OUTDIR

Run it against a throwaway server only: it creates, owns and destroys a session.
"""
import base64, json, os, socket, struct, sys, threading, time

SOCK, OUT = sys.argv[1], sys.argv[2]
os.makedirs(OUT, exist_ok=True)


class WS:
    def __init__(self, path, proto):
        self.s = socket.socket(socket.AF_UNIX, socket.SOCK_STREAM)
        self.s.connect(SOCK)
        key = base64.b64encode(os.urandom(16)).decode()
        self.s.sendall((f"GET {path} HTTP/1.1\r\nHost: localhost\r\nUpgrade: websocket\r\nConnection: Upgrade\r\n"
                        f"Sec-WebSocket-Key: {key}\r\nSec-WebSocket-Version: 13\r\nSec-WebSocket-Protocol: {proto}\r\n\r\n").encode())
        buf = b""
        while b"\r\n\r\n" not in buf:
            buf += self.s.recv(4096)
        _, self.buf = buf.split(b"\r\n\r\n", 1)
        self.lock = threading.Lock()

    def _read(self, n):
        while len(self.buf) < n:
            d = self.s.recv(65536)
            if not d:
                raise EOFError
            self.buf += d
        r, self.buf = self.buf[:n], self.buf[n:]
        return r

    def send(self, data, opcode):
        mask = os.urandom(4)
        n = len(data)
        hdr = bytes([0x80 | opcode])
        hdr += bytes([0x80 | n]) if n < 126 else (bytes([0x80 | 126]) + struct.pack(">H", n) if n < 65536 else bytes([0x80 | 127]) + struct.pack(">Q", n))
        with self.lock:
            self.s.sendall(hdr + mask + bytes(b ^ mask[i % 4] for i, b in enumerate(data)))

    def recv(self):
        msg, first = b"", None
        while True:
            b0, b1 = self._read(2)
            op, fin, n = b0 & 15, b0 & 128, b1 & 127
            if n == 126: n = struct.unpack(">H", self._read(2))[0]
            elif n == 127: n = struct.unpack(">Q", self._read(8))[0]
            p = self._read(n)
            if op == 9: self.send(p, 10); continue
            if op == 8: return 8, p
            if op: first = op
            msg += p
            if fin: return first, msg


ctl = WS("/api/control", "rex.control.v1")
ctl.send(json.dumps({"type": "hello", "api_revision": 24, "client": {"kind": "other", "name": "accuracy", "version": "0"}}).encode(), 1)
ctl.recv()
rid = 0
def call(m, p=None):
    global rid
    rid += 1
    ctl.send(json.dumps({"type": "request", "id": str(rid), "method": m, **({"payload": p} if p is not None else {})}).encode(), 1)
    while True:
        _, d = ctl.recv()
        j = json.loads(d)
        if j.get("type") == "response" and j["id"] == str(rid):
            if "error" in j: raise RuntimeError(f"{m}: {j['error']}")
            return j.get("payload")

created = call("session.create", {"label": "accuracy", "initial_windows": [{"layout": {"block": {"flavor": "com.superlogical.terminal.shell",
           "options": {"shell": "/bin/bash", "login": False, "size": {"columns": 100, "rows": 30}}}}}]})
sid = created["session_id"]
bid = created["initial_windows"][0]["block_ids"][0]
call("session.attach", {"session_id": sid})
call("session.own_block", {"session_id": sid, "block_ids": [bid], "mode": "take"})
call("com.superlogical.terminal.resize", {"session_id": sid, "block_id": bid, "args": {"columns": 100, "rows": 30}})
time.sleep(1.0)

t = call("data.connect", {"session_id": sid, "block_id": bid, "data_ref_id": "terminal", "subprotocol": "rex.data.terminal.v1"})
data = WS("/api/data", "rex.data.terminal.v1")
data.send(b"\x01" + base64.urlsafe_b64decode(t["ticket"] + "=="), 2)
data.recv()  # WELCOME
stream = bytearray()
stop = False
def reader():
    while not stop:
        try:
            op, m = data.recv()
        except Exception:
            return
        if op == 8: return
        stream.extend(m)
threading.Thread(target=reader, daemon=True).start()

def write(s):
    call("com.superlogical.terminal.write", {"session_id": sid, "block_id": bid, "args": {"data": s}})
    time.sleep(0.35)

cmds = [
    "export PS1='$ ' PROMPT_COMMAND=''; clear\n",
    "printf '\\e[1mbold\\e[0m \\e[3mitalic\\e[0m \\e[4munder\\e[0m \\e[31mred\\e[32mgreen\\e[0m \\e[38;5;208m256\\e[0m \\e[38;2;10;200;30mtrue\\e[0m\\n'\n",
    "printf '中文测试 混合 English 全角ＡＢＣ\\n'\n",
    "printf 'emoji: 😀 👍🏽 ❤️ 🇯🇵 👨‍👩‍👧 end\\n'\n",
    "printf 'combining: e\\xcc\\x81 a\\xcc\\x88 n\\xcc\\x83\\n'\n",
    "printf 'box: ┌──┬──┐ │a │b │ └──┴──┘ ▀▄█░▒▓\\n'\n",
    "printf 'tabs:\\ta\\tbb\\tccc\\tdddd|\\n'\n",
    "python3 -c \"print('W'*250)\"\n",
    "python3 -c \"print('中'*70)\"\n",
    "seq 1 120\n",
    "printf '\\e[2J\\e[5;10Hcursor-moved\\e[1;1Htop-left\\e[10;50Hx\\e[K\\e[3;3H\\e[1Kleft-erased\\n'\n",
    "printf '\\e[12;1HABCDEFGHIJ\\e[12;4H\\e[2P\\e[12;2H\\e[3@\\e[13;1Hline13\\e[14;1Hline14\\e[13;1H\\e[1L\\e[20;1H'\n",
    "printf '\\e[5;15r\\e[15;1H'; for i in 1 2 3 4 5 6; do echo scroll$i; done; printf '\\e[r\\e[25;1H'\n",
    "printf '\\e[?1049h\\e[Halt screen content\\e[5;5Hhere\\e[?1049l'; echo back-to-primary\n",
    "printf '\\e]0;my title\\a\\e]8;;https://example.com\\e\\\\link\\e]8;;\\e\\\\ after\\n'\n",
    "printf 'wrap-wide: '; python3 -c \"print('x'*93 + '中文字')\"\n",
    "printf '\\e[?7l'; python3 -c \"print('N'*120)\"; printf '\\e[?7h'\n",
    "printf 'rep: a\\e[5b|\\n'\n",
    "printf '\\e#8\\e[30;1H'; echo after-decaln\n",
    "for i in $(seq 1 5); do printf 'progress %d\\r' $i; done; echo\n",
    "echo done-marker\n",
]
for c in cmds:
    write(c)
time.sleep(1.5)

fmt = call("com.superlogical.terminal.format", {"session_id": sid, "block_id": bid, "args": {"format": "text", "trim": True}})
stop = True
time.sleep(0.2)
open(os.path.join(OUT, "stream.bin"), "wb").write(bytes(stream))
open(os.path.join(OUT, "expected.txt"), "w").write(fmt["content"])
modes = call("com.superlogical.terminal.size", {"session_id": sid, "block_id": bid})
json.dump(modes, open(os.path.join(OUT, "size.json"), "w"))
call("session.destroy", {"session_id": sid})
print("stream", len(stream), "bytes; expected", len(fmt["content"]), "chars")
