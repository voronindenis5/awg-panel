"""Local demo of awg_panel with invented clients: no files, no wg, no tunnel.

    python panel_demo.py   ->   http://127.0.0.1:51899/   (login admin, password demo)
"""
import ipaddress
import os
import sys
import time
import types

sys.path.insert(0, os.path.dirname(os.path.abspath(__file__)))
import awg_panel as m  # noqa: E402

T0 = time.time()
PORT = 51899
GB, MB = 1024 ** 3, 1024 ** 2
# name, ip, state, received, sent, current rate (bytes/s)
CLIENTS = [
    ('alice', '10.8.0.2', 'active', 1480 * GB + 212 * MB, 52 * GB + 90 * MB, 2400000),
    ('bob', '10.8.0.3', 'active', 310 * GB + 18 * MB, 8 * GB, 900000),
    ('carol', '10.8.0.4', 'active', 96 * GB + 700 * MB, 3 * GB + 12 * MB, 450000),
    ('henry', '10.8.0.9', 'idle', 5 * GB + 300 * MB, 1 * GB + 20 * MB, 0),
    ('iris', '10.8.0.10', 'away', 150 * MB, 30 * MB, 0),
    ('dave', '10.8.0.5', 'off', 12 * GB + 44 * MB, 400 * MB, 0),
    ('eve', '10.8.0.6', 'away', 720 * GB + 15 * MB, 41 * GB, 0),
    ('frank', '10.8.0.7', 'away', 1 * GB + 250 * MB, 900 * MB, 0),
    ('grace', '10.8.0.8', 'away', 84 * MB, 12 * MB, 0),
]
HANDSHAKE = {'active': -3, 'idle': -47, 'off': 0, 'away': -3 * 86400}

blocks = ['[Interface]', 'PrivateKey = demo-server-private-key', 'ListenPort = 51820',
          'Jc = 4', 'Jmin = 40', 'Jmax = 70', 'S1 = 15', 'S2 = 15', 'H1 = 1234567891',
          'H2 = 1471930578', 'H3 = 1937485262', 'H4 = 1000000007', '']
rows = []
for name, ip, state, rx, tx, rate in CLIENTS:
    lines = ['# %s (added 2026-05-02T09:12:00Z)' % name, '[Peer]', 'PublicKey = PUB-%s' % name,
             'PresharedKey = PSK-%s' % name, 'AllowedIPs = %s/32' % ip, '']
    if state == 'off':
        lines = ['# ' + l if l else l for l in lines]
    blocks += lines
    rows.append('%s\t%s\t\tPUB-%s\tPRIV-%s\tPSK-%s' % (name, ip, name, name, name))
FILES = {'wg0.conf': '\n'.join(blocks), 'clients.tsv': '\n'.join(rows) + '\n'}


def fake_wg(args, stdin=None):
    out = ''
    if args[0] == 'show' and args[-1] == 'dump':
        now, elapsed = time.time(), time.time() - T0
        lines = ['demo-server-private\tdemo-server-public\t51820\toff']
        for name, ip, state, rx, tx, rate in CLIENTS:
            hs = int(now + HANDSHAKE[state]) if HANDSHAKE[state] else 0
            lines.append('PUB-%s\tPSK-%s\t203.0.113.10:51820\t%s/32\t%d\t%d\t%d\toff'
                         % (name, name, ip, hs, rx + rate * elapsed, tx + rate * elapsed / 3))
        out = '\n'.join(lines) + '\n'
    elif args[0] == 'show' and args[-1] == 'public-key':
        out = 'demo-server-public=\n'
    return types.SimpleNamespace(returncode=0, stdout=out, stderr='')


m.read = lambda path: FILES[path]
m.read_optional = lambda path: FILES.get(path, '')
m.tee = lambda path, content: FILES.__setitem__(path, content)
m.wg = fake_wg
m.S.listen = ('127.0.0.1', PORT)
m.S.allowed_hosts = {'127.0.0.1:%d' % PORT}
m.S.endpoint = 'vpn.example.com:51820'
m.S.net4 = ipaddress.ip_network('10.8.0.0/24')
m.S.wg0, m.S.inv = 'wg0.conf', 'clients.tsv'
m.S.uplink = 'eth0'
m.STATE['months'][time.strftime('%Y-%m')] = {
    'since': T0 - 20 * 86400 - 3 * 3600,
    'nic': [412 * GB + 310 * MB, 38 * GB + 120 * MB],
    'vpn': [388 * GB + 15 * MB, 21 * GB + 640 * MB],
    'peers': {}}
m.CRED = types.SimpleNamespace(check=lambda login, password: login == 'admin' and password == 'demo')
print('demo panel: http://127.0.0.1:%d/  (admin / demo)' % PORT, flush=True)
m.ThreadingHTTPServer(m.S.listen, m.Handler).serve_forever()
