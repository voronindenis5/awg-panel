#!/usr/bin/env python3
"""awg-panel: a single-file web panel for WireGuard / AmneziaWG clients.

The panel does not run the tunnel. It edits the tunnel config and the client
inventory, then asks the running WireGuard tool to re-read its config
(`wg syncconf`), which applies the change without dropping other sessions.
WireGuard may run in a Docker container (commands go through `docker exec`)
or natively on the host.

The panel itself is one file: run it from systemd (awg-panel.service) or in
Docker (Dockerfile, docker-compose.yml). See README.md.

Standard library only. Python 3.8+.
"""
import base64
import getpass
import hashlib
import hmac
import html
import ipaddress
import json
import math
import os
import re
import secrets
import sys
import subprocess
import threading
import time
from http.server import BaseHTTPRequestHandler, ThreadingHTTPServer
from urllib.parse import parse_qs, urlsplit

VERSION = '1.0.0'
CONFIG_ENV = 'AWG_PANEL_CONFIG'
DEFAULT_CONFIG = '/etc/awg-panel/config.json'
USAGE = """usage: awg_panel.py [--config PATH] [hash]

  (no arguments)   start the panel; the config is taken from --config,
                   $AWG_PANEL_CONFIG, /etc/awg-panel/config.json or
                   config.json next to this script
  hash             ask for a login and password and print a line
                   to add to the auth file"""

NAME_RE = re.compile(r'^[A-Za-z0-9_-]{1,32}$')
AWG_PARAM_RE = re.compile(r'^(Jc|Jmin|Jmax|S1|S2|H1|H2|H3|H4) = ')
PEER_DIRECTIVE_RE = re.compile(
    r'^(PublicKey|PresharedKey|AllowedIPs|PersistentKeepalive|Endpoint)\s*=')
INVENTORY_HEADER = ('name', 'ipv4')
ACTIVE_BPS = 512          # bytes/s: below this an online client counts as idle
SNAPSHOT_TTL = 120        # s: max age of the previous counter snapshot
ONLINE_SEC = 180          # s: a handshake younger than this means "online"
SAMPLE_SEC = 60           # traffic sampling interval
SAVE_EVERY_SEC = 600      # persist traffic counters at least this often
AUTH_DELAY = 0.5          # s: pause after a failed login attempt
MAX_BODY = 65536
GB = 1024 ** 3
MONTH_NAMES = ['январь', 'февраль', 'март', 'апрель', 'май', 'июнь', 'июль',
               'август', 'сентябрь', 'октябрь', 'ноябрь', 'декабрь']
# Highlight colours of the clients that transfer data right now, so that they are told
# apart at a glance; each such client gets its own colour. RGB triplets for CSS rgb().
PALETTE = ['74 222 128', '56 189 248', '244 114 182', '251 146 60', '167 139 250',
           '232 121 249', '45 212 191', '248 113 113', '190 242 100', '96 165 250',
           '253 186 116', '110 231 183']


class Settings:
    """Effective configuration (see config.example.json). Filled in by apply_config()."""

    def __init__(self):
        self.listen = None         # (address, port): taken from the tunnel config unless set
        self.auth_file = 'htpasswd'
        self.allowed_hosts = set()
        self.wg0 = 'wg0.conf'
        self.conf_in_container = None
        self.container = None
        self.iface = 'wg0'
        self.inv = 'clients.tsv'
        self.endpoint = 'vpn.example.com:51820'
        self.dns = ['1.1.1.1', '8.8.8.8']
        self.allowed_ips = ['0.0.0.0/0']
        self.net4 = None           # clients' IPv4 network: taken from the tunnel config unless set
        self.net6 = None
        self.uplink = None         # server's uplink interface: None = detect, '' = do not track
        self.traffic_files = ('traffic-a.json', 'traffic-b.json')


S = Settings()
STATE = {'updated': 0, 'slot': 0, 'saved': 0, 'prev': {}, 'prev_nic': [0, 0], 'months': {}}
LAST = {}                        # pubkey -> counters of the previous status poll
STATE_LOCK = threading.Lock()   # guards LAST and STATE (sampler thread vs. request handlers)
MUTEX = threading.Lock()        # serialises config-changing operations
CRED = None                     # Credentials, created in main()


def tunnel_ipv4(txt):
    """The tunnel's own IPv4 address with its prefix length, as written in the
    [Interface] section of the tunnel config, or None."""
    for line in txt.split('[Peer]')[0].split('\n'):
        m = re.match(r'\s*Address\s*=\s*(.*)', line, re.I)
        if not m:
            continue
        for item in m.group(1).split(','):
            try:
                addr = ipaddress.ip_interface(item.strip())
            except ValueError:
                continue
            if addr.version == 4:
                return addr
    return None


def iface_ipv4(iface):
    """First IPv4 address of the running interface, with its prefix length, or None."""
    try:
        out = subprocess.run(['ip', '-j', '-4', 'addr', 'show', 'dev', iface],
                             capture_output=True, text=True, timeout=10).stdout
        for info in json.loads(out):
            for addr in info.get('addr_info') or []:
                if addr.get('family') == 'inet':
                    return ipaddress.ip_interface('%s/%d' % (addr['local'], addr['prefixlen']))
    except Exception:
        return None
    return None


def tunnel_address(wg0, iface):
    """The tunnel's own IPv4 address with its prefix length, or None.

    Taken from the [Interface] section of the config when it has an Address
    (wg-quick style). Otherwise from the running interface: a userspace tunnel
    usually gets its address outside the config file.
    """
    return tunnel_ipv4(read_optional(wg0)) or iface_ipv4(iface)


_UNSET = object()


def build_config(raw, base, server=_UNSET):
    """Validate the parsed config file; relative paths are resolved against `base`.

    What differs from server to server is not guessed. The address to listen on
    and the clients' IPv4 network come from the tunnel's own address whenever
    the config file does not set them. `server` is that address (an
    ip_interface); by default it is looked up the way tunnel_address() does.
    """
    tunnel = raw.get('tunnel') or {}
    clients = raw.get('clients') or {}
    listen = list(raw.get('listen') or [])
    listen += [None, 51821][len(listen):]     # [host, port]; host null/"" = the tunnel's address
    wg0 = os.path.join(base, str(tunnel.get('config_path') or 'wg0.conf'))
    iface = str(tunnel.get('interface') or 'wg0')
    if server is _UNSET:
        server = tunnel_address(wg0, iface)
    host = str(listen[0] or '') or (str(server.ip) if server else '')
    problems = []
    if not host:
        problems.append('listen: set it in the config, the tunnel\'s IPv4 address was not found '
                        'in %s nor on the interface %s' % (wg0, iface))
    bad_network = False
    try:
        net4 = clients.get('ipv4_network') or (str(server.network) if server else None)
        net4 = ipaddress.ip_network(str(net4), strict=False) if net4 else None
        net6 = ipaddress.ip_network(clients['ipv6_prefix']) if clients.get('ipv6_prefix') else None
    except ValueError as e:
        problems.append('bad network: %s' % e)
        net4 = net6 = None
        bad_network = True
    uplink = raw.get('uplink')
    cfg = {
        'listen': (host, int(listen[1])),
        'auth_file': os.path.join(base, str(raw.get('auth_file') or 'htpasswd')),
        'allowed_hosts': [str(h).lower() for h in raw.get('allowed_hosts') or []],
        'wg0': wg0,
        'conf_in_container': tunnel.get('config_in_container'),
        'container': tunnel.get('container'),
        'iface': iface,
        'inv': os.path.join(base, str(clients.get('inventory') or 'clients.tsv')),
        'endpoint': clients.get('endpoint'),
        'dns': [str(d) for d in clients.get('dns') or ['1.1.1.1', '8.8.8.8']],
        'allowed_ips': [str(a) for a in clients.get('allowed_ips') or ['0.0.0.0/0']],
        'net4': net4,
        'net6': net6,
        'state_dir': os.path.join(base, str(raw.get('state_dir') or '.')),
        'uplink': None if uplink is None else str(uplink or ''),
    }
    if not cfg['endpoint']:
        problems.append('clients.endpoint is required (host:port the clients connect to)')
    if cfg['net4'] and cfg['net4'].prefixlen != 24:
        problems.append('clients.ipv4_network must be a /24 network')
    elif not cfg['net4'] and not bad_network:
        problems.append('clients.ipv4_network: set it in the config, the tunnel\'s IPv4 address '
                        'was not found')
    if cfg['net6'] and cfg['net6'].prefixlen != 64:
        problems.append('clients.ipv6_prefix must be a /64 network')
    if cfg['container'] and not cfg['conf_in_container']:
        problems.append('tunnel.config_in_container is required when tunnel.container is set')
    if problems:
        raise ValueError('config: ' + '; '.join(problems))
    return cfg


def load_config(path):
    """Parse the config file. Lines starting with // are comments."""
    text = '\n'.join(l for l in read(path).splitlines() if not l.lstrip().startswith('//'))
    return json.loads(text)


def apply_config(cfg):
    S.listen = cfg['listen']
    S.auth_file = cfg['auth_file']
    S.allowed_hosts = {('%s:%d' % cfg['listen']).lower()} | set(cfg['allowed_hosts'])
    S.wg0 = cfg['wg0']
    S.conf_in_container = cfg['conf_in_container']
    S.container = cfg['container']
    S.iface = cfg['iface']
    S.inv = cfg['inv']
    S.endpoint = cfg['endpoint']
    S.dns = cfg['dns']
    S.allowed_ips = cfg['allowed_ips']
    S.net4 = cfg['net4']
    S.net6 = cfg['net6']
    S.uplink = cfg['uplink']
    state = cfg['state_dir']
    S.traffic_files = (os.path.join(state, 'traffic-a.json'), os.path.join(state, 'traffic-b.json'))


# ---------------------------------------------------------------- passwords

def hash_password(password, iterations=200000):
    """Return the auth-file entry for a password (PBKDF2-HMAC-SHA256, salted)."""
    salt = secrets.token_bytes(16)
    digest = hashlib.pbkdf2_hmac('sha256', password.encode(), salt, iterations)
    return 'pbkdf2_sha256$%d$%s$%s' % (
        iterations, base64.b64encode(salt).decode(), base64.b64encode(digest).decode())


def verify_password(stored, password):
    if stored.startswith('pbkdf2_sha256$'):
        _, iterations, salt, digest = stored.split('$', 3)
        calc = hashlib.pbkdf2_hmac('sha256', password.encode(), base64.b64decode(salt),
                                   int(iterations))
        return hmac.compare_digest(base64.b64encode(calc).decode(), digest)
    return hmac.compare_digest(stored, password)   # legacy plain-text entry


class Credentials:
    """Accounts from the auth file, one per line: `login:entry`.

    `entry` is either a hashed password (see `awg_panel.py hash`) or a legacy
    plain-text password. The file is re-read when it changes on disk.
    """

    def __init__(self, path):
        self.path = path
        self.mtime = None
        self.users = {}
        self.reload()

    def reload(self):
        mtime = os.path.getmtime(self.path)
        if mtime == self.mtime:
            return
        users = {}
        for line in read(self.path).splitlines():
            line = line.strip()
            if line and not line.startswith('#') and ':' in line:
                login, entry = line.split(':', 1)
                users[login] = entry
        self.users, self.mtime = users, mtime

    def check(self, login, password):
        self.reload()
        entry = self.users.get(login)
        return bool(entry) and verify_password(entry, password)


# ------------------------------------------------------------------ helpers

def read(path):
    with open(path) as fh:
        return fh.read()


def read_optional(path):
    """File content, or an empty string when the file does not exist."""
    try:
        return read(path)
    except FileNotFoundError:
        return ''


def tee(path, content):
    """Write a file with the permissions of the user the panel runs as."""
    r = subprocess.run(['tee', path], input=content.encode(), capture_output=True, timeout=15)
    if r.returncode != 0:
        raise ValueError('не удалось записать ' + path)


def wg(args, stdin=None):
    """Run a wg subcommand, in the container or on the host.

    stdin is forwarded only when there is something to send (docker needs `-i` for that).
    """
    cmd = ['wg'] + list(args)
    if S.container:
        cmd = ['docker', 'exec'] + (['-i'] if stdin is not None else []) + [S.container] + cmd
    return subprocess.run(cmd, input=stdin, capture_output=True, text=True, timeout=30)


def syncconf():
    """Apply the config file to the running tunnel; raises if the tunnel rejects it."""
    conf = S.conf_in_container or S.wg0
    r = wg(['syncconf', S.iface, conf])
    if r.returncode != 0 or r.stderr.strip():
        raise ValueError('туннель отклонил конфиг, изменения отменены: '
                         + (r.stderr.strip() or 'код %d' % r.returncode)[:160])
    shown = wg(['show', S.iface]).stdout
    # A bare `wg set` can drop AmneziaWG's obfuscation parameters; put them back.
    if 'Jc = ' in read(S.wg0) and sum(shown.count(k) for k in ('jc: ', 's1: ', 'h1: ')) < 3:
        wg(['setconf', S.iface, conf])


def gen_keys():
    priv = wg(['genkey']).stdout.strip()
    pub = wg(['pubkey'], stdin=priv + '\n').stdout.strip()
    psk = wg(['genpsk']).stdout.strip()
    if not (priv and pub and psk):
        raise ValueError('не удалось сгенерировать ключи (wg genkey / wg pubkey / wg genpsk)')
    return priv, pub, psk


def server_pub():
    return wg(['show', S.iface, 'public-key']).stdout.strip()


def awg_params():
    """Obfuscation parameters of the server's [Interface] block, to copy into client configs."""
    iface = read(S.wg0).split('[Peer]')[0]
    return '\n'.join(l for l in iface.split('\n') if AWG_PARAM_RE.match(l))


def free_host(txt):
    """First free host number of the tunnel /24 that the config does not use yet."""
    prefix = str(S.net4.network_address).rsplit('.', 1)[0]
    used = set(re.findall(re.escape(prefix) + r'\.(\d+)/32', txt))
    for host in range(2, 255):
        if str(host) not in used:
            return host
    raise ValueError('нет свободных адресов в ' + str(S.net4))


def inventory():
    """name -> {ip4, ip6, pub, priv, psk} from the inventory TSV."""
    inv = {}
    for line in read_optional(S.inv).splitlines():
        p = line.split('\t')
        if len(p) >= 4 and p[0] and tuple(p[:2]) != INVENTORY_HEADER:
            inv[p[0]] = {'ip4': p[1], 'ip6': p[2], 'pub': p[3],
                         'priv': p[4] if len(p) > 4 else '',
                         'psk': p[5] if len(p) > 5 else ''}
    return inv


def write_inventory(inv):
    lines = []
    for name, v in inv.items():
        row = [name, v['ip4'], v['ip6'], v['pub']]
        if v.get('priv'):
            row += [v['priv'], v['psk']]
        lines.append('\t'.join(row))
    tee(S.inv, '\n'.join(lines) + ('\n' if lines else ''))


def _norm(l):
    return l.strip().lstrip('#').strip()


def _is_peer_line(l):
    """True for the [Peer] header and its key/address directives (commented or not)."""
    n = _norm(l)
    return n == '[Peer]' or bool(PEER_DIRECTIVE_RE.match(n))


def find_peer_lines(txt, pub):
    """Return (start, end) line indices of the peer block with this pubkey.

    A disabled peer is the same block with its directives commented out.
    """
    lines = txt.split('\n')
    key_idx = None
    for i, l in enumerate(lines):
        if _norm(l) == 'PublicKey = ' + pub:
            if '[Peer]' in [_norm(x) for x in lines[max(0, i - 4):i + 1]]:
                key_idx = i
                break
    if key_idx is None:
        return None
    start = key_idx
    j = key_idx - 1
    while j >= 0 and _norm(lines[j]) != '[Peer]':
        j -= 1
    if j >= 0 and _norm(lines[j]) == '[Peer]':
        start = j
        if j - 1 >= 0 and lines[j - 1].startswith('# ') and not _is_peer_line(lines[j - 1]):
            start = j - 1
    end = key_idx + 1
    while end < len(lines):
        l = lines[end]
        if _norm(l) == '[Peer]':
            break
        # the next peer starts with its "# name (added ...)" label
        if l.startswith('# ') and not _is_peer_line(l):
            break
        end += 1
    return start, end


def client_conf_text(name):
    inv = inventory()
    e = inv.get(name)
    if not e or not e.get('priv'):
        return None
    return ('[Interface]\nPrivateKey = %s\nAddress = %s/%d\nDNS = %s\n%s\n\n'
            '[Peer]\nPublicKey = %s\nPresharedKey = %s\nAllowedIPs = %s\n'
            'PersistentKeepalive = 25\nEndpoint = %s\n') % (
        e['priv'], e['ip4'], S.net4.prefixlen, ', '.join(S.dns), awg_params(),
        server_pub(), e['psk'], ', '.join(S.allowed_ips), S.endpoint)


# --------------------------------------------------------------- operations

def run_op(func, *args):
    """Run a config-changing operation; if it fails, restore both files and re-apply."""
    before = (read(S.wg0), read_optional(S.inv))
    try:
        func(*args)
    except Exception:
        changed = False
        if read(S.wg0) != before[0]:
            tee(S.wg0, before[0])
            changed = True
        if read_optional(S.inv) != before[1]:
            tee(S.inv, before[1])
            changed = True
        if changed:
            wg(['syncconf', S.iface, S.conf_in_container or S.wg0])
        raise


def op_add(name):
    inv = inventory()
    if not NAME_RE.match(name):
        raise ValueError('недопустимое имя: латиница, цифры, _ и -')
    if name in inv:
        raise ValueError('клиент уже существует')
    txt = read(S.wg0)
    host = free_host(txt)
    ip4 = str(S.net4[host])
    ip6 = str(S.net6[host]) if S.net6 else ''
    priv, pub, psk = gen_keys()
    stamp = time.strftime('%Y-%m-%dT%H:%M:%SZ', time.gmtime())
    allowed = ip4 + '/32' + (', ' + ip6 + '/128' if ip6 else '')
    tee(S.wg0, txt.rstrip('\n') + (
        '\n\n# %s (added %s)\n[Peer]\nPublicKey = %s\nPresharedKey = %s\nAllowedIPs = %s\n'
        % (name, stamp, pub, psk, allowed)))
    inv[name] = {'ip4': ip4, 'ip6': ip6, 'pub': pub, 'priv': priv, 'psk': psk}
    write_inventory(inv)
    syncconf()


def op_delete(name):
    pub = inventory().get(name, {}).get('pub')
    if not pub:
        raise ValueError('клиент не найден')
    txt = read(S.wg0)
    rng = find_peer_lines(txt, pub)
    if not rng:
        raise ValueError('пир не найден на сервере')
    lines = txt.split('\n')
    del lines[rng[0]:rng[1]]
    tee(S.wg0, '\n'.join(lines))
    syncconf()
    inv = inventory()
    inv.pop(name, None)
    write_inventory(inv)


def op_rename(old, new):
    inv = inventory()
    if old not in inv:
        raise ValueError('клиент не найден')
    if not NAME_RE.match(new):
        raise ValueError('недопустимое имя: латиница, цифры, _ и -')
    if new in inv:
        raise ValueError('имя занято')
    txt = read(S.wg0)
    rng = find_peer_lines(txt, inv[old]['pub'])
    if rng:
        lines = txt.split('\n')
        for i in range(rng[0], rng[1]):
            # only the "# name (added ...)" label is renamed, never a key that contains the name
            rest = lines[i][2:] if lines[i].startswith('# ') and not _is_peer_line(lines[i]) else ''
            if rest == old or rest.startswith(old + ' '):
                lines[i] = '# ' + new + rest[len(old):]
        tee(S.wg0, '\n'.join(lines))
    inv[new] = inv.pop(old)
    write_inventory(inv)


def op_toggle(name, enabled):
    pub = inventory().get(name, {}).get('pub')
    if not pub:
        raise ValueError('клиент не найден')
    txt = read(S.wg0)
    rng = find_peer_lines(txt, pub)
    if not rng:
        raise ValueError('пир не найден на сервере')
    lines = txt.split('\n')
    for i in range(rng[0], rng[1]):
        if not _is_peer_line(lines[i]):
            continue
        if enabled and lines[i].startswith('# '):
            lines[i] = lines[i][2:]
        if not enabled and not lines[i].startswith('# '):
            lines[i] = '# ' + lines[i]
    tee(S.wg0, '\n'.join(lines))
    syncconf()


def is_enabled(name, inv):
    pub = inv.get(name, {}).get('pub')
    if not pub:
        return True
    txt = read(S.wg0)
    rng = find_peer_lines(txt, pub)
    if not rng:
        return True
    content = [l for l in txt.split('\n')[rng[0]:rng[1]] if l.strip()]
    return not all(l.startswith('# ') for l in content)


# ------------------------------------------------------------- live status

def snapshot_rates(peers):
    """Store the current counters and return the previous snapshot (thread-safe)."""
    now = time.time()
    with STATE_LOCK:
        prev = {k: dict(v) for k, v in LAST.items()}
        for k, v in peers.items():
            if k in LAST and now - LAST[k]['t'] < 1.0:
                continue
            LAST[k] = {'t': now, 'rx': v['rx'], 'tx': v['tx']}
    return prev, now


def client_rows():
    out = wg(['show', S.iface, 'dump']).stdout
    peers = {}
    for line in out.strip().split('\n')[1:]:
        p = line.split('\t')
        if len(p) >= 7:
            peers[p[0]] = {'hs': int(p[4]), 'rx': int(p[5]), 'tx': int(p[6])}
    inv = inventory()
    prev, now = snapshot_rates(peers)
    rows = []
    for name in sorted(inv.keys()):
        e = inv[name]
        st = peers.get(e.get('pub', ''), {})
        ts = st.get('hs', 0)
        d = int(now) - ts if ts else None
        if d is None:
            hs = 'никогда'
        elif d < 120:
            hs = '%d сек' % d
        elif d < 7200:
            hs = '%d мин' % (d // 60)
        elif d < 172800:
            hs = '%d ч' % (d // 3600)
        else:
            hs = '%d дн' % (d // 86400)
        rin = rout = 0.0
        p = prev.get(e.get('pub', ''))
        if p and ts and 0 < now - p['t'] <= SNAPSHOT_TTL:
            dt = now - p['t']
            rin = max(0.0, st.get('rx', 0) - p['rx']) / dt
            rout = max(0.0, st.get('tx', 0) - p['tx']) / dt
        total = rin + rout
        active = bool(ts and now - ts < ONLINE_SEC and total >= ACTIVE_BPS)
        level = 0
        if active:
            level = 1 + min(3, int(math.log10(total) - math.log10(ACTIVE_BPS)))
        rows.append({
            'name': name,
            'ip': e.get('ip4', '?'),
            'cfg': bool(e.get('priv')),      # a config can only be built for a known private key
            'online': bool(ts and d < 180),
            'enabled': is_enabled(name, inv),
            'hs': hs,
            'rx': st.get('rx', 0),
            'tx': st.get('tx', 0),
            'rin': round(rin),
            'rout': round(rout),
            'active': active,
            'level': level,
        })
    rows.sort(key=lambda r: (not r['active'], not r['online'], r['name']))
    return rows


def human(n):
    n = float(n)
    for unit in ('B', 'KB', 'MB', 'GB', 'TB'):
        if n < 1024:
            return ('%.0f' % n if unit == 'B' else '%.1f' % n) + ' ' + unit
        n /= 1024
    return '%.1f PB' % n


def rate_txt(v):
    return '+' + human(v) + '/с' if v >= 50 else '—'


# ------------------------------------------------------ monthly traffic

def load_traffic_state():
    """Load the newest readable snapshot (two alternating files keep one always intact)."""
    best = None
    for path in S.traffic_files:
        try:
            data = json.loads(read(path))
        except (OSError, ValueError):
            continue
        if isinstance(data.get('months'), dict) and (best is None or data['updated'] > best['updated']):
            best = data
    state = best or {'updated': 0, 'slot': 0, 'saved': 0, 'prev': {}, 'prev_nic': [0, 0], 'months': {}}
    for key, val in (('prev', {}), ('prev_nic', [0, 0]), ('months', {}), ('slot', 0), ('saved', 0)):
        state.setdefault(key, val)
    return state


def save_traffic_state():
    with STATE_LOCK:
        STATE['saved'] = time.time()
        STATE['slot'] = 1 - STATE['slot']
        data = json.dumps(STATE)
        slot = STATE['slot']
    tee(S.traffic_files[slot], data)


def detect_uplink():
    """Interface of the default route, for the server's own traffic counter."""
    try:
        out = subprocess.run(['ip', '-4', 'route', 'show', 'default'],
                             capture_output=True, text=True, timeout=10).stdout.split()
        return out[out.index('dev') + 1] if 'dev' in out else None
    except Exception:
        return None


def nic_bytes():
    base = '/sys/class/net/' + S.uplink + '/statistics/'
    return [int(read(base + 'rx_bytes')), int(read(base + 'tx_bytes'))]


def counters_delta(cur, prev):
    """Traffic since the previous sample; counters start over from zero after a restart."""
    return cur if cur < prev else cur - prev


def sample_traffic():
    """Add the traffic since the previous sample to the current month."""
    peers = {}
    out = wg(['show', S.iface, 'dump']).stdout
    for line in out.strip().split('\n')[1:]:
        p = line.split('\t')
        if len(p) >= 7:
            peers[p[0]] = [int(p[5]), int(p[6])]
    now = time.time()
    nic = None
    if S.uplink:
        try:
            nic = nic_bytes()
        except (OSError, ValueError):
            nic = None
    with STATE_LOCK:
        month = time.strftime('%Y-%m')
        bucket = STATE['months'].setdefault(
            month, {'since': now, 'nic': [0, 0], 'vpn': [0, 0], 'peers': {}})
        if STATE['prev']:                # the first sample only records the starting point
            if nic is not None:
                for i in (0, 1):
                    bucket['nic'][i] += counters_delta(nic[i], STATE['prev_nic'][i])
            for pub, cur in peers.items():
                prev = STATE['prev'].get(pub, [0, 0])
                acc = bucket['peers'].setdefault(pub, [0, 0])
                for i in (0, 1):
                    d = counters_delta(cur[i], prev[i])
                    acc[i] += d
                    bucket['vpn'][i] += d
        if nic is not None:
            STATE['prev_nic'] = nic
        STATE['prev'] = peers
        STATE['updated'] = now
        stale = now - STATE['saved'] >= SAVE_EVERY_SEC
    if stale:
        save_traffic_state()


def traffic_loop():
    if S.uplink is None:
        S.uplink = detect_uplink()
    while True:
        try:
            sample_traffic()
        except Exception as e:  # the sampler must survive any single failure
            print('traffic sampler:', e, file=sys.stderr, flush=True)
        time.sleep(SAMPLE_SEC)


def traffic_summary():
    with STATE_LOCK:
        month = time.strftime('%Y-%m')
        bucket = STATE['months'].get(month)
        since = bucket['since'] if bucket else 0
        active = sum(1 for rx, tx in bucket['peers'].values() if rx or tx) if bucket else 0
        return {
            'month': MONTH_NAMES[int(month[5:]) - 1] + ' ' + month[:4],
            'nic': list(bucket['nic']) if bucket else [0, 0],
            'vpn': list(bucket['vpn']) if bucket else [0, 0],
            'since': time.strftime('%d.%m.%Y %H:%M', time.localtime(since)) if since else '',
            'clients': active,
            'nic_tracked': bool(S.uplink),
        }


def traffic_tiles():
    """Values for the three tiles above the table, ready for the page template."""
    t = traffic_summary()
    return {
        '__T_MONTH__': html.escape(t['month']),
        '__T_SINCE__': 'учёт с ' + t['since'] if t['since'] else 'учёт начнётся через минуту',
        '__T_NIC__': human(sum(t['nic'])) if t['nic_tracked'] else '—',
        '__T_NIC_D__': ('принято %s · отправлено %s' % (human(t['nic'][0]), human(t['nic'][1])))
                       if t['nic_tracked'] else 'счётчик сервера недоступен',
        '__T_VPN__': human(sum(t['vpn'])),
        '__T_VPN_D__': 'принято %s · отправлено %s' % (human(t['vpn'][0]), human(t['vpn'][1])),
    }


PAGE = """<!doctype html><html lang=ru><head><meta charset=utf-8>
<meta name=viewport content="width=device-width,initial-scale=1">
<title>AWG панель</title><style>
*{box-sizing:border-box}
body{font-family:system-ui,-apple-system,'Segoe UI',Roboto,sans-serif;background:linear-gradient(160deg,#0b1220,#111c33);min-height:100vh;margin:0;padding:18px;color:#dbe4f3}
.wrap{max-width:1160px;margin:0 auto;display:grid;grid-template-columns:minmax(0,auto);justify-content:center}
h1{font-size:22px;margin:4px 0 14px;display:flex;align-items:center;gap:10px;flex-wrap:wrap}
.dot{width:9px;height:9px;border-radius:50%;background:#4ade80;box-shadow:0 0 8px #4ade8088;animation:pulse 2s ease-in-out infinite}
.sum{font-size:12.5px;font-weight:600;color:#86efac;background:#10331f99;border:1px solid #22c55e66;border-radius:999px;padding:3px 12px}
.upd{font-size:12px;color:#64748b}
.sub{color:#7d8db1;font-size:13px;margin-bottom:14px}
.card{background:#141f38cc;border:1px solid #223252;border-radius:14px;padding:14px 16px;box-shadow:0 4px 18px #0005;overflow-x:auto}
.stats{display:grid;grid-template-columns:2fr 2fr 1.4fr;gap:14px;margin-bottom:14px}
.stat{background:#141f38cc;border:1px solid #223252;border-radius:14px;padding:12px 16px;box-shadow:0 4px 18px #0005}
.stat .k{font-size:11.5px;color:#8fa2c8;text-transform:uppercase;letter-spacing:.4px}
.stat .v{font-size:24px;font-weight:700;margin-top:4px;font-variant-numeric:tabular-nums}
.stat .v.small{font-size:18px}
.stat .s{font-size:12.5px;color:#7d8db1;margin-top:3px;font-variant-numeric:tabular-nums}
.toolbar{display:flex;gap:14px;flex-wrap:wrap;align-items:center;margin-bottom:14px}
input.s{padding:9px 12px;border-radius:9px;border:1px solid #2a3b60;background:#0e1830;color:#dbe4f3;outline:none;width:220px}
input.s:focus{border-color:#3b82f6}
button,.btn{padding:8px 14px;border-radius:9px;border:1px solid #2a3b60;background:#182848;color:#cfe0ff;cursor:pointer;font-size:13px;text-decoration:none;display:inline-block}
button:hover,.btn:hover{background:#22365f}
.add{background:#2563eb;border-color:#2563eb;font-weight:600}
.add:hover{background:#1d4ed8}
table{width:100%;width:max-content;max-width:100%;border-collapse:collapse}
td,th{padding:9px 8px;border-bottom:1px solid #1c2b4d;text-align:left;font-size:13.5px;white-space:nowrap}
th{color:#8fa2c8;font-weight:600;font-size:12px;text-transform:uppercase;letter-spacing:.4px}
.badge{display:inline-flex;align-items:center;padding:4px 11px;border-radius:999px;font-size:12px;font-weight:600;border:1px solid transparent;transition:color .3s,background .3s}
.badge.on{color:#4ade80;background:#10331f88;border-color:#22c55e80;animation:glow 1.6s ease-in-out infinite}
.badge.idle{color:#86efac;background:#12291bcc;border-color:#16653480}
.badge.off{color:#7c8aa5;background:#1a244080;border-color:#2a3b6080}
.badge.dis{color:#fbbf24;background:#3a2a0b99;border-color:#a1620799}
.stbox{display:flex;align-items:center;gap:12px}
.eq{display:inline-flex;align-items:flex-end;gap:2px;height:13px;width:20px}
.eq i{display:block;width:3px;height:25%;border-radius:2px;background:#33456b;transition:background .3s}
tr.act .eq i{background:rgb(var(--c,74 222 128));box-shadow:0 0 6px rgb(var(--c,74 222 128) / .6);animation:eq var(--sp,1s) ease-in-out infinite}
.eq i:nth-child(2){animation-delay:-.3s}
.eq i:nth-child(3){animation-delay:-.6s}
.eq i:nth-child(4){animation-delay:-.15s}
.num{font-variant-numeric:tabular-nums}
.num.big{color:#7dd3fc;font-weight:600}
.rate{display:block;font-size:11.5px;color:#4ade80;font-variant-numeric:tabular-nums;margin-top:2px}
.rate.zero{color:#556686}
.hs{color:#8fa2c8}
.acts{display:flex;gap:11px;align-items:center;flex-wrap:wrap}
.pill{padding:6px 13px;border-radius:8px;font-size:12.5px;border:1px solid #2a3b60;background:#182848;color:#cfe0ff;cursor:pointer;text-decoration:none;display:inline-block}
.pill:hover{background:#22365f;border-color:#3b82f6}
.pill.d{background:#3a1420;border-color:#5f1f2e;color:#f87171}
.pill.d:hover{background:#571c2b}
.hint{font-size:12px;color:#64748b;margin-top:10px;line-height:1.5;contain:inline-size}
.toast{position:fixed;right:18px;bottom:18px;max-width:340px;padding:11px 16px;border-radius:10px;font-size:13.5px;background:#182848;border:1px solid #2a3b60;color:#e2e8f0;box-shadow:0 8px 24px #0008;opacity:0;transform:translateY(8px);transition:opacity .25s,transform .25s;pointer-events:none}
.toast.show{opacity:1;transform:none}
.toast.err{background:#3a1420;border-color:#7f1d1d;color:#fca5a5}
tr:hover td{background:#1a2a4d66}
tr.act td:first-child{box-shadow:inset 3px 0 0 rgb(var(--c,74 222 128))}
tr.act td b{color:rgb(var(--c,74 222 128))}
tr.act .hs{color:rgb(var(--c,74 222 128))}
tr.act .rate:not(.zero){color:rgb(var(--c,74 222 128))}
tr.dis td{opacity:.5}
@keyframes eq{0%,100%{height:25%}50%{height:100%}}
@keyframes pulse{0%,100%{opacity:1}50%{opacity:.3}}
@keyframes glow{0%,100%{box-shadow:0 0 6px #22c55e30}50%{box-shadow:0 0 18px #22c55e70}}
@media(prefers-reduced-motion:reduce){.eq i,.dot,.badge{animation:none!important}}
@media(max-width:700px){.hide-m{display:none}td,th{font-size:12px;padding:7px 4px}.stats{grid-template-columns:1fr}}
</style></head><body><div id=toast class=toast></div><div class=wrap>
<h1><span class=dot></span>AWG панель <span class=sum id=sum></span><span class=upd id=upd>обновлено __NOW__</span></h1>
<div class=sub>Доступ только через VPN · http://__HOST__:__PORT__/ · Endpoint клиентов: __ENDPOINT__</div>
<div class=stats>
<div class=stat><div class=k>Сервер · за месяц</div><div class=v id=t_nic>__T_NIC__</div><div class=s id=t_nic_d>__T_NIC_D__</div></div>
<div class=stat><div class=k>VPN-клиенты · за месяц</div><div class=v id=t_vpn>__T_VPN__</div><div class=s id=t_vpn_d>__T_VPN_D__</div></div>
<div class=stat><div class=k>Период</div><div class="v small" id=t_month>__T_MONTH__</div><div class=s id=t_since>__T_SINCE__</div></div>
</div>
<div class=card>
<div class=toolbar>
<form method=post action=/add onsubmit="return addForm(this)" style="display:flex;gap:8px"><input class=s name=name placeholder="имя клиента (латиница)" required pattern="[A-Za-z0-9_-]+"><button class=add>+ Добавить</button></form>
<input class=s id=q placeholder="поиск…" oninput="flt()">
<button onclick="refreshTable();poll()">⟳ Обновить</button>
</div>
<table id=t><thead><tr><th>Клиент</th><th>IP</th><th>Статус / трафик</th><th>Рукопожатие</th><th class=hide-m>Принято</th><th class=hide-m>Отправлено</th><th>Действия</th></tr></thead>
<tbody>
__ROWS__
</tbody></table>
<div class=hint>конфиг = скачать .conf · QR — сканировать из AmneziaVPN · копир — в буфер обмена · ✎ переименовать · ⏻ вкл/выкл пир · 🗑 удалить (с подтверждением).<br>
Полоски рядом со статусом бегут и строка подсвечена своим цветом (у каждого активного клиента свой), когда клиент прямо сейчас передаёт данные; под счётчиками — текущая скорость (+X/с).<br>
Учёт трафика за месяц ведётся с даты, указанной в правой плашке: счётчики WireGuard и сетевой карты хранят только накопленный итог, истории за прошлые месяцы нет.</div>
</div>
<script>
var BASE=location.protocol+'//'+location.host;
var PALETTE=__PALETTE__,OWN={},PREV=[];
function colors(list){list.sort();var used={},n=PALETTE.length,k=0;list.forEach(function(x){if(PREV.indexOf(x)<0){delete OWN[x]}});list.forEach(function(x){var i=OWN[x];if(i!=null&&!used[i]){used[i]=1}});list.forEach(function(x){if(OWN[x]==null){while(used[k%n]&&k<2*n){k++}OWN[x]=k%n;used[k%n]=1;k++}});PREV=list}
function paint(){document.querySelectorAll('#t tbody tr.act').forEach(function(tr){var i=OWN[tr.getAttribute('data-n')];if(i!=null){tr.style.setProperty('--c',PALETTE[i])}})}
function flt(){var q=document.getElementById('q').value.toLowerCase();var rows=document.querySelectorAll('#t tbody tr');rows.forEach(function(r){r.style.display=r.getAttribute('data-n').indexOf(q)>-1?'':'none'})}
function cp(n){fetch(BASE+'/conf/'+n).then(r=>r.text()).then(t=>{navigator.clipboard.writeText(t).then(()=>{alert('Конфиг '+n+' скопирован в буфер обмена')})})}
function rn(n){var v=prompt('Новое имя для '+n+':',n);if(!v){return}v=v.trim();if(v===n){return}api('/rename',{old:n,new:v},'Клиент «'+n+'» переименован в «'+v+'»')}
function tg(n,s){api('/toggle',{name:n,state:s},s==='on'?'Пир «'+n+'» включён':'Пир «'+n+'» выключен')}
var BUSY=false,tt;
function toast(msg,err){var t=document.getElementById('toast');t.textContent=msg;t.className='toast show'+(err?' err':'');clearTimeout(tt);tt=setTimeout(function(){t.className='toast'},3400)}
function refreshTable(){return fetch(BASE+'/',{cache:'no-store'}).then(function(r){return r.text()}).then(function(h){var nb=new DOMParser().parseFromString(h,'text/html').querySelector('#t tbody'),ob=document.querySelector('#t tbody');if(nb&&ob){ob.innerHTML=nb.innerHTML;flt();paint()}})}
function api(path,params,okMsg){if(BUSY){return}BUSY=true;return fetch(BASE+path+'?json=1',{method:'POST',body:new URLSearchParams(params),headers:{'X-Awg-Panel':'1'}}).then(function(r){return r.json()}).then(function(d){BUSY=false;toast(d.ok?okMsg:d.msg,!d.ok);if(d.ok){refreshTable();setTimeout(poll,800)}}).catch(function(){BUSY=false;toast('Нет связи с панелью',true)})}
function addForm(f){var n=f.elements['name'].value.trim();if(!n){return false}f.elements['name'].value='';api('/add',{name:n},'Клиент «'+n+'» добавлен');return false}
function delForm(f){var n=f.elements['name'].value;if(!confirm('Удалить '+n+'? Его конфиг перестанет работать.')){return false}api('/del',{name:n},'Клиент «'+n+'» удалён');return false}
function fmt(b){b=Number(b)||0;var u=['B','KB','MB','GB','TB'],i=0;while(b>=1024&&i<u.length-1){b/=1024;i++}return (i?b.toFixed(1):Math.round(b))+' '+u[i]}
function nowTxt(){var d=new Date(),p=function(x){return (x<10?'0':'')+x};return 'обновлено '+p(d.getDate())+'.'+p(d.getMonth()+1)+' '+p(d.getHours())+':'+p(d.getMinutes())+':'+p(d.getSeconds())}
function cell(tr,q,v){var e=tr.querySelector(q);if(e){e.textContent=v}}
function setRate(tr,q,v){var e=tr.querySelector(q);if(!e){return}e.textContent=v>=50?'+'+fmt(v)+'/с':'—';e.classList.toggle('zero',v<50)}
function traffic(){fetch(BASE+'/api/traffic',{cache:'no-store'}).then(function(r){return r.json()}).then(function(t){
var g=function(i){return document.getElementById(i)};
g('t_month').textContent=t.month;
g('t_since').textContent=t.since?'учёт с '+t.since:'учёт начнётся через минуту';
g('t_nic').textContent=t.nic_tracked?fmt(t.nic[0]+t.nic[1]):'—';
g('t_nic_d').textContent=t.nic_tracked?'принято '+fmt(t.nic[0])+' · отправлено '+fmt(t.nic[1]):'счётчик сервера недоступен';
g('t_vpn').textContent=fmt(t.vpn[0]+t.vpn[1]);
g('t_vpn_d').textContent='принято '+fmt(t.vpn[0])+' · отправлено '+fmt(t.vpn[1]);
}).catch(function(){})}
var NAMES='';
function poll(){fetch(BASE+'/api/status',{cache:'no-store'}).then(function(r){return r.json()}).then(function(d){
var names=[],on=0,act=0,live=[];
d.forEach(function(c){names.push(c.name.toLowerCase());if(c.online){on++}if(c.active){act++;live.push(c.name.toLowerCase())}});
colors(live);
d.forEach(function(c){
var tr=document.querySelector('#t tbody tr[data-n="'+c.name.toLowerCase()+'"]');
if(!tr){refreshTable();return}
tr.classList.toggle('act',c.active);tr.classList.toggle('dis',!c.enabled);
if(c.active){tr.style.setProperty('--c',PALETTE[OWN[c.name.toLowerCase()]])}
var b=tr.querySelector('.badge');
if(b){if(!c.enabled){b.className='badge dis';b.textContent='⏸ выкл'}else if(c.online){b.className=c.active?'badge on':'badge idle';b.textContent='● онлайн'}else{b.className='badge off';b.textContent='○ офлайн'}}
var eq=tr.querySelector('.eq');
if(eq){eq.style.setProperty('--sp',(c.active?Math.max(0.45,1.3-0.22*c.level):1.2)+'s')}
cell(tr,'.hs',c.hs);
['rx','tx'].forEach(function(k){var e=tr.querySelector('.'+k);if(e){e.textContent=fmt(c[k]);e.classList.toggle('big',c[k]>=1073741824)}});
setRate(tr,'.rin',c.rin);setRate(tr,'.rout',c.rout);
});
var key=names.slice().sort().join('|');if(NAMES&&NAMES!==key){NAMES=key;refreshTable();return}
NAMES=key;
var s=document.getElementById('sum');if(s){s.textContent=on+' онлайн · '+act+' с трафиком'}
var u=document.getElementById('upd');if(u){u.textContent=nowTxt()}
}).catch(function(){})}
setInterval(poll,3000);poll();
setInterval(traffic,15000);traffic();
</script></div></body></html>"""


def render_page():
    rows_html, slot = [], 0
    for c in client_rows():
        n = html.escape(c['name'])
        if not c['enabled']:
            st = '<span class="badge dis">⏸ выкл</span>'
        elif c['active']:
            st = '<span class="badge on">● онлайн</span>'
        elif c['online']:
            st = '<span class="badge idle">● онлайн</span>'
        else:
            st = '<span class="badge off">○ офлайн</span>'
        cls = ' '.join(x for x in (('act' if c['active'] else ''), ('' if c['enabled'] else 'dis')) if x)
        sp = max(0.45, 1.3 - 0.22 * c['level']) if c['active'] else 1.2
        style = '--sp:%.2fs' % sp
        if c['active']:                      # the same first colours the page script hands out
            style += ';--c:' + PALETTE[slot % len(PALETTE)]
            slot += 1
        rx_cls = 'num rx big' if c['rx'] >= GB else 'num rx'
        tx_cls = 'num tx big' if c['tx'] >= GB else 'num tx'
        rin_cls = 'rate rin' + ('' if c['rin'] >= 50 else ' zero')
        r_cls = 'rate rout' + ('' if c['rout'] >= 50 else ' zero')
        tg_label = '⏻ выкл' if c['enabled'] else '⏻ вкл'
        tg_state = 'off' if c['enabled'] else 'on'
        links = ''
        if c['cfg']:
            links = (f"<a class=pill href='/conf/{n}'>конфиг</a>"
                     f"<a class=pill href='/qr/{n}.png'>QR</a>"
                     f"<button class=pill onclick=\"cp('{n}')\">копир</button>")
        rows_html.append(
            f"<tr data-n='{n.lower()}' class='{cls}' style='{style}'>"
            f"<td><b>{n}</b></td><td>{c['ip']}</td>"
            f"<td><div class=stbox>{st}<span class=eq>"
            f"<i></i><i></i><i></i><i></i></span></div></td>"
            f"<td class=hs>{c['hs']}</td>"
            f"<td class=hide-m><span class='{rx_cls}'>{human(c['rx'])}</span>"
            f"<span class='{rin_cls}'>{rate_txt(c['rin'])}</span></td>"
            f"<td class=hide-m><span class='{tx_cls}'>{human(c['tx'])}</span>"
            f"<span class='{r_cls}'>{rate_txt(c['rout'])}</span></td>"
            f"<td><div class=acts>{links}"
            f"<button class=pill onclick=\"rn('{n}')\">✎</button>"
            f"<button class=pill onclick=\"tg('{n}','{tg_state}')\">{tg_label}</button>"
            f"<span class=d><form method=post action=/del onsubmit=\"return delForm(this)\">"
            f"<input type=hidden name=name value='{n}'><button class='pill d'>🗑</button></form></div>"
            f"</div></td></tr>")
    page = PAGE.replace('__PALETTE__', json.dumps(PALETTE))
    for key, val in traffic_tiles().items():
        page = page.replace(key, val)
    return (page.replace('__ROWS__', '\n'.join(rows_html)).replace('__NOW__', time.strftime('%d.%m %H:%M'))
            .replace('__HOST__', html.escape(S.listen[0])).replace('__PORT__', str(S.listen[1]))
            .replace('__ENDPOINT__', html.escape(S.endpoint)))


class Handler(BaseHTTPRequestHandler):
    server_version = 'awg-panel/' + VERSION
    sys_version = ''

    def log_message(self, fmt, *args):
        pass

    def _send(self, code, body, ctype='text/html; charset=utf-8', extra=None):
        self.send_response(code)
        self.send_header('Content-Type', ctype)
        self.send_header('Content-Length', str(len(body)))
        self.send_header('Cache-Control', 'no-store')
        self.send_header('X-Content-Type-Options', 'nosniff')
        for k, v in (extra or {}).items():
            self.send_header(k, v)
        self.end_headers()
        self.wfile.write(body)

    def _host_ok(self):
        hosts = self.headers.get_all('Host') or []
        return len(hosts) == 1 and hosts[0].lower() in S.allowed_hosts

    def _auth(self):
        try:
            scheme, encoded = (self.headers.get('Authorization') or '').split(None, 1)
            login, password = base64.b64decode(encoded.encode('ascii')).decode('utf-8').split(':', 1)
            ok = scheme.lower() == 'basic' and CRED.check(login, password)
        except Exception:
            ok = False
        if ok:
            return True
        time.sleep(AUTH_DELAY)
        self._send(401, b'', extra={'WWW-Authenticate': 'Basic realm="awg-panel"'})
        return False

    def _post_ok(self, as_json):
        """Keep other web pages from driving the panel with the user's browser."""
        origin = self.headers.get('Origin')
        if origin and urlsplit(origin).netloc.lower() != (self.headers.get('Host') or '').lower():
            return False
        return not as_json or self.headers.get('X-Awg-Panel') == '1'

    def _result(self, ok, msg, as_json):
        if as_json:
            self._send(200, json.dumps({'ok': ok, 'msg': msg}).encode(),
                       'application/json; charset=utf-8')
            return
        body = ('<!doctype html><meta charset=utf-8><meta http-equiv=refresh content="2;url=/">'
                '<body style="font-family:system-ui;background:#0b1220;color:#dbe4f3;padding:30px">'
                '<p>' + ('✅ ' if ok else '❌ ') + html.escape(msg) + '</p>'
                '<p><a style="color:#38bdf8" href="/">← назад</a> (авто-возврат через 2с)</p></body>').encode()
        self._send(200 if ok else 500, body)

    def do_GET(self):
        if not self._host_ok():
            self._send(403, 'запрещённый Host'.encode())
            return
        if not self._auth():
            return
        path = self.path.partition('?')[0]
        if path == '/':
            self._send(200, render_page().encode())
            return
        if path == '/api/status':
            self._send(200, json.dumps(client_rows()).encode(), 'application/json; charset=utf-8')
            return
        if path == '/api/traffic':
            self._send(200, json.dumps(traffic_summary()).encode(), 'application/json; charset=utf-8')
            return
        m = re.match(r'^/conf/([A-Za-z0-9_-]+)$', path)
        if m:
            text = client_conf_text(m.group(1))
            if text:
                self._send(200, text.encode(), 'text/plain; charset=utf-8',
                           {'Content-Disposition': 'attachment; filename="%s.conf"' % m.group(1)})
                return
            self._send(404, 'not found'.encode())
            return
        m = re.match(r'^/qr/([A-Za-z0-9_-]+)\.png$', path)
        if m:
            text = client_conf_text(m.group(1))
            if not text:
                self._send(404, 'not found'.encode())
                return
            try:
                png = subprocess.run(['qrencode', '-t', 'PNG', '-o', '-', '-s', '6', '-m', '2'],
                                     input=text.encode(), capture_output=True, timeout=15)
            except OSError:
                self._send(503, 'qrencode is not installed'.encode())
                return
            if png.returncode == 0 and png.stdout:
                self._send(200, png.stdout, 'image/png')
                return
            self._send(500, b'qrencode failed')
            return
        self._send(404, b'not found')

    def do_POST(self):
        if not self._host_ok():
            self._send(403, 'запрещённый Host'.encode())
            return
        if not self._auth():
            return
        route, _, query = self.path.partition('?')
        as_json = query == 'json=1'
        if not self._post_ok(as_json):
            self._send(403, b'cross-site request refused')
            return
        try:
            length = min(int(self.headers.get('Content-Length', 0)), MAX_BODY)
            form = parse_qs(self.rfile.read(length).decode())
        except (TypeError, ValueError, UnicodeDecodeError):
            self._send(400, b'bad request')
            return

        def value(key):
            return (form.get(key) or [''])[0]
        MUTEX.acquire()
        try:
            if route == '/add':
                run_op(op_add, value('name'))
                self._result(True, 'Клиент добавлен', as_json)
            elif route == '/del':
                run_op(op_delete, value('name'))
                self._result(True, 'Клиент удалён', as_json)
            elif route == '/rename':
                run_op(op_rename, value('old'), value('new'))
                self._result(True, 'Переименовано', as_json)
            elif route == '/toggle':
                run_op(op_toggle, value('name'), value('state') == 'on')
                self._result(True, 'Состояние изменено', as_json)
            else:
                self._send(404, b'not found')
        except ValueError as e:
            self._result(False, str(e), as_json)
        except Exception as e:
            self._result(False, 'ошибка: ' + str(e), as_json)
        finally:
            MUTEX.release()


def print_hash():
    """Ask for a login and password and print the line to put into the auth file.

    Only the line itself goes to stdout, so `awg_panel.py hash >> htpasswd` works.
    """
    print('login: ', end='', file=sys.stderr, flush=True)
    login = input().strip()
    if not login or ':' in login:
        print('login must be non-empty and contain no ":"', file=sys.stderr)
        return 2
    password = getpass.getpass('password: ')
    if not password or password != getpass.getpass('password (again): '):
        print('passwords are empty or do not match', file=sys.stderr)
        return 2
    print('add this line to the auth file:', file=sys.stderr)
    print(login + ':' + hash_password(password))
    return 0


def parse_args(argv):
    """Command line (without the program name) -> (mode, config path).

    mode is 'serve', 'hash' or 'help'; the path is None when it should be looked
    up in the usual places. Raises ValueError for anything else.
    """
    mode, config_path = 'serve', os.environ.get(CONFIG_ENV)
    while argv:
        arg = argv.pop(0)
        if arg == 'hash':
            mode = 'hash'
        elif arg in ('-c', '--config') and argv:
            config_path = argv.pop(0)
        elif arg in ('-h', '--help'):
            mode = 'help'
        else:
            raise ValueError('unknown argument: ' + arg)
    return mode, config_path


def main(argv):
    global CRED
    try:
        mode, config_path = parse_args(list(argv[1:]))
    except ValueError as e:
        print(e, file=sys.stderr)
        return 2
    if mode == 'help':
        print(USAGE)
        return 0
    if mode == 'hash':
        return print_hash()
    if not config_path:
        near = os.path.join(os.path.dirname(os.path.abspath(__file__)), 'config.json')
        config_path = DEFAULT_CONFIG if os.path.isfile(DEFAULT_CONFIG) else near
    try:
        cfg = build_config(load_config(config_path), os.path.dirname(os.path.abspath(config_path)))
    except (OSError, ValueError) as e:
        print('cannot load %s: %s' % (config_path, e), file=sys.stderr)
        return 2
    apply_config(cfg)
    try:
        CRED = Credentials(S.auth_file)
    except OSError as e:
        print('cannot read the auth file: %s' % e, file=sys.stderr)
        return 2
    STATE.update(load_traffic_state())
    threading.Thread(target=traffic_loop, daemon=True).start()
    print('awg-panel %s: http://%s:%d/' % (VERSION, S.listen[0], S.listen[1]), flush=True)
    try:
        httpd = ThreadingHTTPServer(S.listen, Handler)
    except OSError as e:
        print('cannot listen on %s:%d: %s\nIs the tunnel up? A Docker container can only use the '
              "tunnel's address with --network host." % (S.listen[0], S.listen[1], e),
              file=sys.stderr)
        return 2
    httpd.serve_forever()
    return 0


if __name__ == '__main__':
    sys.exit(main(sys.argv))
