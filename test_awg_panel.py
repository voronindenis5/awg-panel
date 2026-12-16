#!/usr/bin/env python3
"""In-memory tests for awg-panel:  python3 -m unittest -v test_awg_panel

Files and the tunnel are replaced with fakes: nothing is written to disk and no
real WireGuard or Docker command is run.
"""
import base64
import io
import ipaddress
import json
import os
import re
import socket
import threading
import time
import types
import unittest
from unittest import mock

import awg_panel as m

REAL_WG = m.wg
REAL_SUBPROCESS = m.subprocess

WG0, INV = 'wg0.conf', 'clients.tsv'
NIC = '/sys/class/net/test0/statistics/'
# "tv" stands for a short client name; the keys contain it to catch accidental key edits.
TV_PUB = 'BBBBtv'
SAMPLE = """[Interface]
PrivateKey = serverkey
Jc = 7

# alice (added 2026-01-01T00:00:00Z)
[Peer]
PublicKey = tvAAAA
PresharedKey = aaaa
AllowedIPs = 10.8.0.2/32

# tv (added 2026-01-02T00:00:00Z)
[Peer]
PublicKey = BBBBtv
PresharedKey = tvbbbb
AllowedIPs = 10.8.0.3/32

# carol (added 2026-01-03T00:00:00Z)
[Peer]
PublicKey = CCCC
PresharedKey = cccc
AllowedIPs = 10.8.0.4/32
"""
ALICE = SAMPLE.split('\n')[4:10]
CAROL = SAMPLE.split('\n')[16:22]
# The legacy inventory starts with a header row that must not show up as a client.
TV_INV = ('name\tipv4\tipv6\tpublic_key\n'
          'tv\t10.8.0.3\tfd11:2233:4455:1::3\t' + TV_PUB + '\tpriv\tpsk\n')


class PanelTestCase(unittest.TestCase):
    """A panel whose files live in a dict and whose tunnel is scripted."""

    def setUp(self):
        self.store = {WG0: SAMPLE, INV: TV_INV, NIC + 'rx_bytes': '1000', NIC + 'tx_bytes': '2000'}
        self.dump = ''
        self.calls = []
        self.reject_syncconf = False
        m.S.__init__()
        m.S.wg0, m.S.inv = WG0, INV
        m.S.traffic_files = ('traffic-a.json', 'traffic-b.json')
        m.S.net4 = ipaddress.ip_network('10.8.0.0/24')
        m.S.net6 = ipaddress.ip_network('fd11:2233:4455:1::/64')
        m.S.uplink = 'test0'
        m.STATE.clear()
        m.STATE.update({'updated': 0, 'slot': 0, 'saved': 0, 'prev': {}, 'prev_nic': [0, 0], 'months': {}})
        m.LAST.clear()
        m.read = self.fake_read
        m.tee = self.fake_tee
        m.wg = self.fake_wg

    def fake_read(self, path):
        if path not in self.store:
            raise FileNotFoundError(path)
        return self.store[path]

    def fake_tee(self, path, content):
        self.store[path] = content

    def fake_wg(self, args, stdin=None):
        """Everything is scripted, but pubkey still needs its key on stdin like the real one."""
        self.calls.append(list(args))
        out, err, rc = '', '', 0
        if args[0] == 'genkey':
            out = 'ZPRIVKEYZ\n'
        elif args[0] == 'pubkey':
            if stdin is None:
                rc, err = 1, 'wg: Key is not the correct length or format'
            else:
                out = 'PUB' + stdin.strip() + '\n'
        elif args[0] == 'genpsk':
            out = 'ZPSKZ\n'
        elif args[0] == 'syncconf' and self.reject_syncconf:
            rc, err = 1, 'wg: Line recognition failed'
        elif args[0] == 'show' and args[-1] == 'dump':
            out = self.dump
        elif args[0] == 'show' and args[-1] == 'public-key':
            out = 'SERVERPUBKEY=\n'
        elif args[0] == 'show':
            out = 'jc: 7\ns1: 86\nh1: 1\n'
        return types.SimpleNamespace(returncode=rc, stdout=out, stderr=err)

    def set_counters(self, nic_rx, nic_tx, *peers):
        """(pubkey, received, sent) per peer, as `wg show <iface> dump` prints them."""
        self.store[NIC + 'rx_bytes'] = str(nic_rx)
        self.store[NIC + 'tx_bytes'] = str(nic_tx)
        self.dump = 'private\tpublic\tport\tfwmark\n' + ''.join(
            '%s\t\t203.0.113.1:1\t10.8.0.2/32\t%s\t%d\t%d\toff\n' % p for p in peers)

    def block(self, pub):
        rng = m.find_peer_lines(self.store[WG0], pub)
        return None if rng is None else self.store[WG0].split('\n')[rng[0]:rng[1]]


class TestTunnelCommand(PanelTestCase):
    def test_stdin_is_forwarded_only_when_needed(self):
        seen = []

        def fake_run(cmd, **kwargs):
            seen.append(cmd)
            ok = '-i' in cmd or cmd[0] == 'wg'
            return types.SimpleNamespace(returncode=0 if ok else 1,
                                         stdout='KEY\n' if ok else '', stderr='')

        m.subprocess = types.SimpleNamespace(run=fake_run)
        try:
            m.S.container = 'tunnel'
            self.assertEqual(REAL_WG(['pubkey'], stdin='K\n').stdout, 'KEY\n')
            self.assertEqual(seen[-1], ['docker', 'exec', '-i', 'tunnel', 'wg', 'pubkey'])
            REAL_WG(['genkey'])
            self.assertEqual(seen[-1], ['docker', 'exec', 'tunnel', 'wg', 'genkey'])
            m.S.container = None
            REAL_WG(['show', 'wg0'])
            self.assertEqual(seen[-1], ['wg', 'show', 'wg0'])
        finally:
            m.subprocess = REAL_SUBPROCESS

    def test_keys_are_checked_before_use(self):
        m.wg = lambda args, stdin=None: types.SimpleNamespace(returncode=1, stdout='', stderr='x')
        with self.assertRaises(ValueError):
            m.gen_keys()


class TestConfig(unittest.TestCase):
    TUNNEL = ('[Interface]\nPrivateKey = serverkey\nAddress = 10.8.0.1/24, fd11:2233:4455:1::1/64\n'
              'Jc = 7\n\n[Peer]\nPublicKey = abc\nAddress = 10.9.9.9/24\n')
    ENDPOINT = {'clients': {'endpoint': 'vpn.example.com:51820'}}
    ADDR = ipaddress.ip_interface('10.8.0.1/24')

    def test_addresses_come_from_the_tunnel(self):
        cfg = m.build_config(self.ENDPOINT, '/base', self.ADDR)
        self.assertEqual(cfg['listen'], ('10.8.0.1', 51821))       # only the [Interface] counts
        self.assertEqual(str(cfg['net4']), '10.8.0.0/24')
        self.assertIsNone(cfg['net6'])                             # IPv6 is opt-in
        self.assertIsNone(cfg['uplink'])                           # detected at run time
        self.assertEqual(cfg['wg0'], os.path.join('/base', 'wg0.conf'))
        self.assertEqual(cfg['auth_file'], os.path.join('/base', 'htpasswd'))
        self.assertIsNone(cfg['container'])

    def test_explicit_addresses_win(self):
        raw = {'listen': ['10.9.8.1', 9000], 'uplink': 'eth1',
               'clients': {'endpoint': 'vpn.example.com:51820', 'ipv4_network': '10.9.8.1/24',
                           'ipv6_prefix': 'fd11:2233:4455:2::/64'}}
        cfg = m.build_config(raw, '/base', self.ADDR)
        self.assertEqual(cfg['listen'], ('10.9.8.1', 9000))
        self.assertEqual((str(cfg['net4']), str(cfg['net6'])), ('10.9.8.0/24', 'fd11:2233:4455:2::/64'))
        self.assertEqual(cfg['uplink'], 'eth1')

    def test_listen_port_can_be_set_on_its_own(self):
        cfg = m.build_config(dict(self.ENDPOINT, listen=[None, 9000], uplink=False), '/base', self.ADDR)
        self.assertEqual(cfg['listen'], ('10.8.0.1', 9000))
        self.assertEqual(cfg['uplink'], '')                        # '' = do not track the server

    def test_without_a_tunnel_address_the_values_must_be_set(self):
        raw = dict(self.ENDPOINT, listen=['10.9.8.1', 9000],
                   clients={'endpoint': 'x:1', 'ipv4_network': '10.9.8.0/24'})
        self.assertEqual(m.build_config(raw, '/base', None)['listen'], ('10.9.8.1', 9000))
        with self.assertRaises(ValueError) as caught:
            m.build_config(self.ENDPOINT, '/base', None)
        message = str(caught.exception)
        self.assertIn('listen: set it in the config', message)
        self.assertIn('clients.ipv4_network: set it in the config', message)

    def with_ip(self, stdout):
        """Replace subprocess for the `ip` call and return the list of commands run."""
        calls = []

        def fake_run(cmd, **kwargs):
            calls.append(cmd)
            return types.SimpleNamespace(returncode=0, stdout=stdout, stderr='')

        self.addCleanup(setattr, m, 'subprocess', m.subprocess)
        m.subprocess = types.SimpleNamespace(run=fake_run)
        return calls

    def test_address_is_taken_from_the_config_file(self):
        original = m.read_optional
        m.read_optional = lambda path: self.TUNNEL if path.endswith('wg0.conf') else ''
        try:
            self.assertEqual(m.tunnel_address('/base/wg0.conf', 'wg0'), self.ADDR)
        finally:
            m.read_optional = original

    def test_address_falls_back_to_the_running_interface(self):
        # A userspace tunnel has no Address in its config: the system assigns it.
        calls = self.with_ip(json.dumps([{'ifname': 'wg0', 'addr_info': [
            {'family': 'inet6', 'local': 'fd11::1', 'prefixlen': 64},
            {'family': 'inet', 'local': '10.8.0.1', 'prefixlen': 24}]}]))
        self.assertEqual(m.tunnel_address('/no/such/wg0.conf', 'wg0'), self.ADDR)
        self.assertEqual(calls, [['ip', '-j', '-4', 'addr', 'show', 'dev', 'wg0']])

    def test_no_address_anywhere_means_none(self):
        self.with_ip('')
        self.assertIsNone(m.tunnel_address('/no/such/wg0.conf', 'wg0'))
        self.with_ip('not json')
        self.assertIsNone(m.iface_ipv4('wg0'))

    def test_build_config_looks_the_address_up_by_default(self):
        cfg = m.build_config({'clients': {'endpoint': 'x:1'}, 'tunnel': {'interface': 'tun7'}},
                             '/base', self.ADDR)
        self.assertEqual(cfg['iface'], 'tun7')

    @unittest.skipIf(os.name != 'posix', 'POSIX path semantics')
    def test_absolute_paths_are_kept(self):
        raw = dict(self.ENDPOINT, auth_file='/etc/awg-panel/htpasswd')
        cfg = m.build_config(raw, '/base', self.ADDR)
        self.assertEqual(cfg['auth_file'], '/etc/awg-panel/htpasswd')

    def test_problems_are_reported_together(self):
        raw = {'tunnel': {'container': 'tunnel'},
               'clients': {'ipv4_network': '10.8.0.0/16', 'ipv6_prefix': 'fd11::/48'}}
        with self.assertRaises(ValueError) as caught:
            m.build_config(raw, '/base', None)
        message = str(caught.exception)
        self.assertIn('clients.endpoint is required', message)
        self.assertIn('must be a /24', message)
        self.assertIn('must be a /64', message)
        self.assertIn('config_in_container is required', message)
        self.assertIn('listen: set it in the config', message)

    def test_bad_network_is_reported_not_crashed(self):
        with self.assertRaises(ValueError) as caught:
            m.build_config({'clients': {'endpoint': 'x:1', 'ipv4_network': 'nope'}}, '/base', self.ADDR)
        self.assertIn('bad network', str(caught.exception))

    def test_listen_address_is_an_allowed_host(self):
        raw = dict(self.ENDPOINT, listen=['10.9.8.1', 9000], allowed_hosts=['WG.LAN:9000'])
        m.apply_config(m.build_config(raw, '/base', self.ADDR))
        self.assertEqual(m.S.allowed_hosts, {'10.9.8.1:9000', 'wg.lan:9000'})
        self.assertEqual(m.S.listen, ('10.9.8.1', 9000))

    def test_comment_lines_are_ignored(self):
        text = ('// where the panel listens\n{"listen": ["10.9.8.1", 9000],\n'
                '  // "uplink": "eth0",\n'
                '  "tunnel": {"config_path": "/etc/wireguard/wg0.conf"}}\n')
        original = m.read
        m.read = lambda path: text
        try:
            cfg = m.load_config('config.json')
        finally:
            m.read = original
        self.assertEqual(cfg, {'listen': ['10.9.8.1', 9000], 'tunnel': {'config_path': '/etc/wireguard/wg0.conf'}})


class TestCommandLine(unittest.TestCase):
    def test_no_arguments_means_serve(self):
        with mock.patch.dict(m.os.environ, {m.CONFIG_ENV: '/etc/awg-panel/config.json'}):
            self.assertEqual(m.parse_args([]), ('serve', '/etc/awg-panel/config.json'))
            self.assertEqual(m.parse_args(['-c', '/x/y.json']), ('serve', '/x/y.json'))
            self.assertEqual(m.parse_args(['--config', '/x/y.json', 'hash']), ('hash', '/x/y.json'))
        m.os.environ.pop(m.CONFIG_ENV, None)
        self.assertEqual(m.parse_args(['hash']), ('hash', None))
        self.assertEqual(m.parse_args(['--help']), ('help', None))
        self.assertEqual(m.parse_args(['-h']), ('help', None))

    def test_the_program_name_is_skipped(self):
        with mock.patch('sys.stdout', new_callable=io.StringIO) as out:
            self.assertEqual(m.main(['awg_panel.py', '--help']), 0)
        self.assertIn('usage: awg_panel.py', out.getvalue())
        with mock.patch('sys.stderr', new_callable=io.StringIO) as err:
            self.assertEqual(m.main(['awg_panel.py', 'nonsense']), 2)
        self.assertIn('unknown argument: nonsense', err.getvalue())

    def test_hash_prints_only_the_line_to_stdout(self):
        """`awg_panel.py hash >> htpasswd` must put exactly one clean line into the file."""
        passwords = iter(['pw', 'pw'])
        with mock.patch.object(m.getpass, 'getpass', side_effect=lambda *a: next(passwords)), \
                mock.patch('sys.stdin', io.StringIO('bob\n')), \
                mock.patch('sys.stdout', new_callable=io.StringIO) as out, \
                mock.patch('sys.stderr', new_callable=io.StringIO) as err:
            self.assertEqual(m.main(['awg_panel.py', 'hash']), 0)
        line = out.getvalue()
        self.assertTrue(line.startswith('bob:pbkdf2_sha256$200000$'))
        self.assertTrue(line.endswith('\n'))
        self.assertEqual(line.count('\n'), 1)
        self.assertTrue(m.verify_password(line.strip().split(':', 1)[1], 'pw'))
        self.assertIn('add this line to the auth file', err.getvalue())

    def test_hash_refuses_mismatched_or_empty_passwords(self):
        for pair in (['pw', 'other'], ['', ''], ['pw', '']):
            passwords = iter(pair)
            with self.subTest(pair=pair), \
                    mock.patch.object(m.getpass, 'getpass', side_effect=lambda *a: next(passwords)), \
                    mock.patch('sys.stdin', io.StringIO('bob\n')), \
                    mock.patch('sys.stdout', new_callable=io.StringIO) as out, \
                    mock.patch('sys.stderr', new_callable=io.StringIO):
                self.assertEqual(m.main(['awg_panel.py', 'hash']), 2)
            self.assertEqual(out.getvalue(), '')

    def test_unknown_arguments_are_refused(self):
        for bad in (['bogus'], ['-c'], ['--config'], ['hash', 'extra']):
            with self.subTest(args=bad), self.assertRaises(ValueError) as caught:
                m.parse_args(list(bad))
            self.assertIn('unknown argument', str(caught.exception))


class TestExampleConfig(unittest.TestCase):
    def test_example_config_loads(self):
        path = os.path.join(os.path.dirname(os.path.abspath(__file__)), 'config.example.json')
        cfg = m.build_config(m.load_config(path), os.path.dirname(path),
                             ipaddress.ip_interface('10.8.0.1/24'))
        self.assertEqual(cfg['listen'], ('10.8.0.1', 51821))
        self.assertEqual(str(cfg['net4']), '10.8.0.0/24')
        self.assertIsNone(cfg['container'])
        self.assertIsNone(cfg['net6'])
        self.assertIsNone(cfg['uplink'])
        self.assertTrue(cfg['wg0'].endswith('/etc/wireguard/wg0.conf'))


class TestPasswords(unittest.TestCase):
    def test_hash_roundtrip(self):
        password = m.secrets.token_urlsafe(12)
        entry = m.hash_password(password, iterations=1000)
        self.assertTrue(entry.startswith('pbkdf2_sha256$1000$'))
        self.assertTrue(m.verify_password(entry, password))
        self.assertFalse(m.verify_password(entry, password + 'x'))

    def test_hashes_are_salted(self):
        password = m.secrets.token_urlsafe(12)
        self.assertNotEqual(m.hash_password(password, 1000), m.hash_password(password, 1000))

    def test_legacy_plain_entry(self):
        password = m.secrets.token_urlsafe(12)
        self.assertTrue(m.verify_password(password, password))
        self.assertFalse(m.verify_password(password, password + 'x'))


class TestPeers(PanelTestCase):
    def test_disable_comments_directives_and_keeps_the_label(self):
        m.op_toggle('tv', False)
        self.assertEqual(self.block(TV_PUB), [
            '# tv (added 2026-01-02T00:00:00Z)', '# [Peer]', '# PublicKey = BBBBtv',
            '# PresharedKey = tvbbbb', '# AllowedIPs = 10.8.0.3/32', ''])
        self.assertEqual(self.block('tvAAAA'), ALICE)
        self.assertEqual(self.block('CCCC'), CAROL)
        self.assertFalse(m.is_enabled('tv', m.inventory()))

    def test_enable_restores_the_original_text(self):
        m.op_toggle('tv', False)
        m.op_toggle('tv', True)
        self.assertEqual(self.store[WG0], SAMPLE)
        self.assertTrue(m.is_enabled('tv', m.inventory()))

    def test_rename_of_a_disabled_peer_touches_the_label_only(self):
        m.op_toggle('tv', False)
        m.op_rename('tv', 'tv_home')
        text = self.store[WG0]
        self.assertIn('# tv_home (added 2026-01-02T00:00:00Z)', text)
        self.assertIn('# PublicKey = BBBBtv', text)
        self.assertIn('# PresharedKey = tvbbbb', text)
        self.assertTrue(m.inventory()['tv_home'])

    def test_delete_of_a_disabled_peer_leaves_the_rest(self):
        m.op_toggle('tv', False)
        m.op_delete('tv')
        self.assertNotIn(TV_PUB, self.store[WG0])
        self.assertEqual(self.block('tvAAAA'), ALICE)
        self.assertEqual(self.block('CCCC'), CAROL)
        self.assertEqual(m.inventory(), {})

    def test_add_appends_a_well_formed_block(self):
        m.op_add('zz_test')
        blk = self.block('PUBZPRIVKEYZ')
        self.assertEqual(len(blk), 6)
        self.assertTrue(blk[0].startswith('# zz_test (added '))
        self.assertEqual(blk[1:], [
            '[Peer]', 'PublicKey = PUBZPRIVKEYZ', 'PresharedKey = ZPSKZ',
            'AllowedIPs = 10.8.0.5/32, fd11:2233:4455:1::5/128', ''])
        self.assertEqual(m.inventory()['zz_test']['priv'], 'ZPRIVKEYZ')

    def test_add_then_delete_restores_both_files(self):
        base_inv = self.store[INV].split('\n', 1)[1]      # the legacy header row is not kept
        m.op_add('zz_test')
        m.op_delete('zz_test')
        self.assertEqual(self.store[WG0], SAMPLE)
        self.assertEqual(self.store[INV], base_inv)

    def test_add_rejects_invalid_names(self):
        for bad in ('', 'bad name', 'tv/x', 'тв', 'x' * 33, 'tv'):
            with self.subTest(name=bad), self.assertRaises(ValueError):
                m.op_add(bad)
        self.assertEqual(self.store[WG0], SAMPLE)

    def test_client_config_is_generated_from_the_inventory(self):
        conf = m.client_conf_text('tv')
        for line in ('PrivateKey = priv\n', 'Address = 10.8.0.3/24\n', 'DNS = 1.1.1.1, 8.8.8.8\n',
                     'Jc = 7\n', 'PublicKey = SERVERPUBKEY=\n', 'PresharedKey = psk\n',
                     'AllowedIPs = 0.0.0.0/0\n', 'Endpoint = vpn.example.com:51820\n'):
            self.assertIn(line, conf)
        self.assertIsNone(m.client_conf_text('nobody'))

    def test_ipv4_only_tunnel(self):
        m.S.net6 = None
        m.op_add('zz_test')
        self.assertTrue(self.block('PUBZPRIVKEYZ')[-2].endswith('AllowedIPs = 10.8.0.5/32'))

    def test_clients_without_a_private_key_get_no_config_links(self):
        self.store[INV] = ('tv\t10.8.0.3\t\tBBBBtv\n'          # listed by hand: public key only
                           'carol\t10.8.0.4\t\tCCCC\tcarolpriv\tcarolpsk\n')
        m.S.listen = ('10.8.0.1', 51821)
        page = m.render_page()
        self.assertIn("href='/conf/carol'", page)
        self.assertIn("href='/qr/carol.png'", page)
        self.assertNotIn('/conf/tv', page)
        self.assertNotIn('/qr/tv', page)
        self.assertIn("rn('tv')", page)                        # still can be renamed, toggled, deleted
        self.assertIn("tg('tv','off')", page)
        self.assertIn("value='tv'", page)

    def test_page_does_not_use_the_clipboard(self):
        # The panel is reached over plain HTTP, where the browser gives a page no clipboard API.
        m.S.listen = ('10.8.0.1', 51821)
        page = m.render_page()
        self.assertNotIn('clipboard', page)
        self.assertNotIn('копир', page)


class TestRollback(PanelTestCase):
    def setUp(self):
        super().setUp()
        m.op_delete('tv')                      # keep only alice and carol around
        self.before = dict(self.store)

    def assert_untouched(self):
        self.assertEqual(self.store, self.before)

    def test_validation_failure_changes_nothing(self):
        with self.assertRaises(ValueError):
            m.run_op(m.op_add, 'bad name')
        self.assert_untouched()

    def test_failed_key_generation_writes_nothing(self):
        real = self.fake_wg
        self.fake_wg = lambda args, stdin=None: (
            types.SimpleNamespace(returncode=1, stdout='', stderr='boom')
            if args[0] == 'pubkey' else real(args, stdin))
        m.wg = self.fake_wg
        with self.assertRaises(ValueError):
            m.run_op(m.op_add, 'zz_test')
        self.assert_untouched()

    def test_config_rejected_by_the_tunnel_is_rolled_back(self):
        self.reject_syncconf = True
        with self.assertRaises(ValueError) as caught:
            m.run_op(m.op_add, 'zz_test')
        self.assertIn('отменены', str(caught.exception))
        self.assert_untouched()

    def test_operation_failing_midway_is_rolled_back(self):
        def half_done(name):
            m.tee(WG0, self.store[WG0] + '\n[Peer]\n')
            raise ValueError('boom')

        with self.assertRaises(ValueError):
            m.run_op(half_done, 'x')
        self.assert_untouched()


class TestStatus(PanelTestCase):
    def test_rows_come_from_the_inventory_and_the_live_counters(self):
        now = int(time.time())
        self.set_counters(0, 0, (TV_PUB, now, 300, 700))
        rows = {r['name']: r for r in m.client_rows()}
        self.assertEqual(list(rows), ['tv'])    # the header row is not a client
        self.assertTrue(rows['tv']['online'])
        self.assertEqual((rows['tv']['rx'], rows['tv']['tx']), (300, 700))
        self.assertEqual(rows['tv']['hs'], '0 сек')

    def test_active_clients_get_different_colours(self):
        self.store[INV] += 'carol\t10.8.0.4\t\tCCCC\tcarolpriv\tcarolpsk\n'
        now = int(time.time())
        self.set_counters(0, 0, (TV_PUB, now, 100, 100), ('CCCC', now, 100, 100))
        m.client_rows()                                    # first poll: the starting point
        for pub in (TV_PUB, 'CCCC'):
            m.LAST[pub]['t'] -= 10                         # pretend it was 10 s ago
        self.set_counters(0, 0, (TV_PUB, now, 5100, 5100), ('CCCC', now, 5100, 5100))
        m.S.listen = ('10.8.0.1', 51821)
        page = m.render_page()                             # the render is the second poll
        self.assertEqual(page.count("class='act'"), 2)
        self.assertEqual(re.findall(r"--c:([0-9 ]+)'", page), m.PALETTE[:2])   # one colour each, in a row
        self.assertEqual(page.count('--c:'), 2)
        self.assertIn('var PALETTE=' + json.dumps(m.PALETTE), page)
        self.assertEqual(len(set(m.PALETTE)), len(m.PALETTE))
        self.assertTrue(all(len(c.split()) == 3 for c in m.PALETTE))

    def test_rates_need_two_polls_and_flags_active_traffic(self):
        self.set_counters(0, 0, (TV_PUB, int(time.time()), 100, 100))
        row = m.client_rows()[0]
        self.assertFalse(row['active'])
        m.LAST[TV_PUB]['t'] -= 10                # pretend the previous poll was 10 s ago
        self.set_counters(0, 0, (TV_PUB, int(time.time()), 3100, 21100))
        row = m.client_rows()[0]
        self.assertAlmostEqual(row['rin'], 300, delta=30)
        self.assertAlmostEqual(row['rout'], 2100, delta=30)
        self.assertTrue(row['active'])
        self.assertEqual(row['level'], 1)


class TestTraffic(PanelTestCase):
    def test_accounting_starts_from_the_first_sample(self):
        self.set_counters(1000, 2000, (TV_PUB, 0, 100, 200))
        m.sample_traffic()
        self.assertEqual(m.traffic_summary()['vpn'], [0, 0])
        self.assertEqual(m.traffic_summary()['nic'], [0, 0])
        self.assertTrue(m.traffic_summary()['since'])

    def test_each_sample_adds_the_difference(self):
        self.set_counters(1000, 2000, (TV_PUB, 0, 100, 200))
        m.sample_traffic()
        self.set_counters(1500, 2600, (TV_PUB, 0, 400, 900))
        m.sample_traffic()
        summary = m.traffic_summary()
        self.assertEqual((summary['vpn'], summary['nic']), ([300, 700], [500, 600]))
        self.assertEqual(summary['clients'], 1)

    def test_counters_that_start_over_after_a_restart_are_handled(self):
        self.set_counters(1000, 2000, (TV_PUB, 0, 100, 200))
        m.sample_traffic()
        self.set_counters(5, 7, (TV_PUB, 0, 10, 20))
        m.sample_traffic()
        summary = m.traffic_summary()
        self.assertEqual((summary['vpn'], summary['nic']), ([10, 20], [5, 7]))

    def test_new_peers_are_counted_too(self):
        self.set_counters(0, 0, (TV_PUB, 0, 10, 10))
        m.sample_traffic()
        self.set_counters(0, 0, (TV_PUB, 0, 40, 60), ('CCCC', 0, 5, 5))
        m.sample_traffic()
        self.assertEqual(m.traffic_summary()['vpn'], [35, 55])

    def test_state_survives_a_restart(self):
        self.set_counters(1000, 2000, (TV_PUB, 0, 100, 200))
        m.sample_traffic()
        self.set_counters(1500, 2600, (TV_PUB, 0, 400, 900))
        m.sample_traffic()
        m.save_traffic_state()
        months = m.STATE['months']
        m.STATE['months'] = {}
        m.STATE.update(m.load_traffic_state())
        self.assertEqual(m.STATE['months'], months)

    def test_page_tiles_show_month_totals(self):
        self.set_counters(1000, 2000, (TV_PUB, 0, 100, 200))
        m.sample_traffic()
        self.set_counters(1000 + 500 * 1024, 3000, (TV_PUB, 0, 100, 200))
        m.sample_traffic()
        tiles = m.traffic_tiles()
        self.assertIn('принято 500.0 KB', tiles['__T_NIC_D__'])
        self.assertIn('отправлено 1000 B', tiles['__T_NIC_D__'])
        self.assertTrue(tiles['__T_SINCE__'].startswith('учёт с '))

    def test_server_counter_can_be_turned_off(self):
        m.S.uplink = ''
        self.set_counters(1000, 2000, (TV_PUB, 0, 100, 200))
        m.sample_traffic()
        self.set_counters(9000, 9000, (TV_PUB, 0, 400, 900))
        m.sample_traffic()
        summary = m.traffic_summary()
        self.assertEqual((summary['nic'], summary['vpn']), ([0, 0], [300, 700]))
        self.assertFalse(summary['nic_tracked'])
        self.assertIn('недоступен', m.traffic_tiles()['__T_NIC_D__'])


class TestHttp(PanelTestCase):
    """The real HTTP handler, driven over a loopback socket with the faked tunnel."""

    def setUp(self):
        super().setUp()
        raw = {'listen': ['127.0.0.1', 0], 'clients': {'endpoint': 'vpn.example.com:51820'}}
        m.apply_config(m.build_config(raw, '/base', ipaddress.ip_interface('10.8.0.1/24')))
        m.S.wg0, m.S.inv = WG0, INV                  # the paths the fakes know
        self.store['auth'] = 'admin:' + m.hash_password('pw', 1000) + '\n'
        clock = mock.patch.object(m.os.path, 'getmtime', return_value=1)   # the auth file lives in a dict
        clock.start()
        self.addCleanup(clock.stop)
        m.CRED = m.Credentials('auth')
        self.addCleanup(setattr, m, 'AUTH_DELAY', m.AUTH_DELAY)
        m.AUTH_DELAY = 0
        self.httpd = m.ThreadingHTTPServer(('127.0.0.1', 0), m.Handler)
        self.port = self.httpd.server_address[1]
        m.S.allowed_hosts = {'127.0.0.1:%d' % self.port}
        threading.Thread(target=self.httpd.serve_forever, daemon=True).start()
        self.addCleanup(self.httpd.server_close)
        self.addCleanup(self.httpd.shutdown)

    def http(self, method, path, body=None, auth=True, raw=(), **headers):
        """One request to the loopback test server -> (status, body text).

        `headers` replace the defaults; `raw` are extra header lines sent as given.
        """
        fields = {'Host': '127.0.0.1:%d' % self.port, 'Connection': 'close'}
        if auth:
            fields['Authorization'] = 'Basic ' + base64.b64encode(b'admin:pw').decode()
        fields.update(headers)
        lines = ['%s: %s' % item for item in fields.items()] + list(raw)
        if body is not None:
            lines.append('Content-Length: %d' % len(body))
        request = '%s %s HTTP/1.1\r\n' % (method, path) + '\r\n'.join(lines) + '\r\n\r\n'
        sock = socket.create_connection(('127.0.0.1', self.port), timeout=10)
        try:
            sock.sendall(request.encode() + (body or b''))
            data = b''
            while True:
                chunk = sock.recv(65536)
                if not chunk:
                    break
                data += chunk
        finally:
            sock.close()
        head, _, payload = data.partition(b'\r\n\r\n')
        return int(head.split(b' ')[1]), payload.decode()

    def test_no_password_no_page(self):
        self.assertEqual(self.http('GET', '/api/status', auth=False)[0], 401)
        wrong = 'Basic ' + base64.b64encode(b'admin:nope').decode()
        self.assertEqual(self.http('GET', '/', auth=False, Authorization=wrong)[0], 401)
        self.assertEqual(self.http('GET', '/api/status')[0], 200)

    def test_other_host_names_are_refused(self):
        self.assertEqual(self.http('GET', '/', Host='evil.example')[0], 403)
        self.assertEqual(self.http('GET', '/', Host='127.0.0.1')[0], 403)      # port matters
        # a second Host header must not slip past the first one
        self.assertEqual(self.http('GET', '/', raw=('Host: evil.example',))[0], 403)
        self.assertEqual(self.http('GET', '/')[0], 200)

    def test_page_and_apis(self):
        code, page = self.http('GET', '/')
        self.assertEqual(code, 200)
        for needle in ("data-n='tv'", 'Сервер · за месяц', 'VPN-клиенты · за месяц', 'vpn.example.com:51820'):
            self.assertIn(needle, page)
        self.assertNotRegex(page, r'__[A-Z_]+__')
        self.assertEqual(json.loads(self.http('GET', '/api/status')[1])[0]['name'], 'tv')
        self.assertIn('month', json.loads(self.http('GET', '/api/traffic')[1]))
        self.assertEqual(self.http('GET', '/conf/tv')[0], 200)
        self.assertEqual(self.http('GET', '/conf/nobody')[0], 404)
        self.assertEqual(self.http('GET', '/no/such/page')[0], 404)

    def test_changes_need_the_panel_header_and_the_same_origin(self):
        data, header = b'name=bob', {'X-Awg-Panel': '1'}
        untouched = dict(self.store)
        self.assertEqual(self.http('POST', '/add?json=1', data)[0], 403)
        self.assertEqual(self.http('POST', '/add?json=1', data, Origin='http://evil.example', **header)[0], 403)
        self.assertEqual(self.http('POST', '/add?json=1', data, auth=False, **header)[0], 401)
        self.assertEqual(self.store, untouched)
        code, body = self.http('POST', '/add?json=1', data, Origin='http://127.0.0.1:%d' % self.port, **header)
        self.assertEqual((code, json.loads(body)), (200, {'ok': True, 'msg': 'Клиент добавлен'}))
        self.assertIn('# bob (added ', self.store[WG0])
        code, body = self.http('POST', '/add?json=1', data, **header)
        self.assertEqual((code, json.loads(body)['ok']), (200, False))
        self.assertEqual(json.loads(body)['msg'], 'клиент уже существует')
        code, body = self.http('POST', '/del?json=1', data, **header)
        self.assertEqual((code, json.loads(body)['ok']), (200, True))
        for key in untouched:
            if key != INV:                       # the rewritten inventory drops the legacy header row
                self.assertEqual(self.store[key], untouched[key])
        self.assertEqual(self.store[INV], untouched[INV].split('\n', 1)[1])

    def test_plain_form_post_answers_with_a_page(self):
        code, body = self.http('POST', '/rename', b'old=tv&new=tv_home')
        self.assertEqual(code, 200)
        self.assertIn('Переименовано', body)
        self.assertIn('url=/', body)
        self.assertIn('# tv_home (added ', self.store[WG0])

    def test_credentials_file_is_re_read_when_it_changes(self):
        self.assertTrue(m.CRED.check('admin', 'pw'))
        self.assertFalse(m.CRED.check('admin', 'nope'))
        self.store['auth'] = 'admin:' + m.hash_password('new', 1000) + '\n'
        with mock.patch.object(m.os.path, 'getmtime', return_value=2):
            self.assertFalse(m.CRED.check('admin', 'pw'))
            self.assertTrue(m.CRED.check('admin', 'new'))


if __name__ == '__main__':
    unittest.main()
