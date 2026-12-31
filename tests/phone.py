"""A minimal phone, for testing the Pi side without Android."""
import json
import hashlib
import hmac
import os
import secrets
import socket
import ssl
import subprocess
import sys

sys.path.insert(0, os.path.dirname(os.path.dirname(os.path.abspath(__file__))))
import gotchidock as g  # noqa: E402


def make_cert(folder, name="phone"):
    pem = os.path.join(str(folder), name + ".pem")
    subprocess.run(["openssl", "req", "-x509", "-newkey", "ec", "-pkeyopt",
                    "ec_paramgen_curve:P-256", "-nodes", "-keyout", pem, "-out", pem + ".crt",
                    "-subj", "/CN=gotchidock", "-days", "1"], check=True, capture_output=True)
    with open(pem, "a") as out, open(pem + ".crt") as crt:
        out.write(crt.read())
    return pem


class Phone:
    def __init__(self, pem, port=0):
        self.ctx = ssl.SSLContext(ssl.PROTOCOL_TLS_SERVER)
        self.ctx.load_cert_chain(pem)
        with open(pem) as fp:
            text = fp.read()
        crt = text[text.index("-----BEGIN CERTIFICATE"):]
        self.cert_hash = hashlib.sha256(ssl.PEM_cert_to_DER_cert(crt)).digest()
        self.srv = socket.create_server(("127.0.0.1", port))
        self.port = self.srv.getsockname()[1]
        self.srv.settimeout(15)

    def accept(self):
        raw, _ = self.srv.accept()
        raw.settimeout(15)
        self.sock = self.ctx.wrap_socket(raw, server_side=True)
        self.file = self.sock.makefile("rb")
        return self.recv()

    def recv(self):
        try:
            line = self.file.readline()
        except ConnectionResetError:
            return None
        return json.loads(line) if line else None

    def until(self, kind):
        while True:
            msg = self.recv()
            if msg is None or msg["t"] == kind:
                return msg

    def send(self, **msg):
        self.sock.sendall(json.dumps(msg).encode() + b"\n")

    def prove(self, challenge, code, cert_hash=None):
        srp = g.Srp()
        salt, B = bytes.fromhex(challenge["salt"]), int(challenge["B"], 16)
        a = secrets.randbits(256)
        A = pow(srp.g, a, srp.n)
        S = srp.client_secret(A, B, srp.x(b"gotchidock", code.encode(), salt), a)
        mine, theirs = g.confirmations(srp, S, cert_hash or self.cert_hash, A, B, salt)
        self.send(t="pair_proof", A="%x" % A, M=mine.hex())
        return theirs

    def pair(self, get_code):
        assert "token" not in self.accept()
        self.send(t="pair_request")
        theirs = self.prove(self.until("pair_challenge"), get_code())
        reply = self.recv()
        assert reply["t"] == "pair_accept", reply
        assert hmac.compare_digest(bytes.fromhex(reply["M"]), theirs)
        self.send(t="pair_done")
        return reply["token"]
