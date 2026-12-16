# awg-panel

[English](README.md) · [Русский](README.ru.md)

A single-file web panel for [WireGuard](https://www.wireguard.com/) / [AmneziaWG](https://docs.amnezia.org/documentation/amnezia-wg/) clients: add, rename, enable, disable and delete them while the tunnel keeps running.

- **Clients**: add, rename, enable, disable, delete. The other clients keep their sessions.
- **Status**: online or offline, last handshake, received and sent, current speed. A client that transfers data right now is highlighted in its own colour.
- **Configs**: download a `.conf`, show a QR code for the AmneziaVPN app, copy to the clipboard.
- **Monthly traffic**: the server's network interface and the VPN clients.
- **Runs anywhere**: systemd or Docker. Python 3.8+, standard library only, no database.

The interface is in Russian.

![awg-panel: clients with status, speeds and monthly traffic](docs/screenshot.png)

*The clients on the screenshot are invented.*

## How it works

The panel does not run the tunnel and never touches its keys. It edits two files, the tunnel config (one `[Peer]` block per client; a disabled client is the same block commented out) and the client inventory, and then runs `wg syncconf`, which applies the change to the running tunnel without dropping other sessions. If the tunnel rejects the new config, both files are put back.

The tunnel may run on the host or in a Docker container. In the second case the panel runs `wg` inside that container with `docker exec`.

## Requirements

- Linux with Python 3.8+.
- A running WireGuard or AmneziaWG tunnel. `wg` must be reachable: on the host or inside the tunnel's Docker container.
- `ip` (iproute2), to find the tunnel's address and the server's uplink interface.
- Optional: `qrencode` for the QR codes.

## Install with Docker

```bash
git clone https://github.com/voronindenis5/awg-panel.git
cd awg-panel
mkdir data
cp config.example.json data/config.json
docker compose build
docker compose run --rm awg-panel python awg_panel.py hash >> data/htpasswd   # first login
${EDITOR:-nano} data/config.json
docker compose up -d
```

Open `http://<tunnel address>:51821/` from a device connected to the VPN.

`docker-compose.yml` starts the panel in the host network and mounts:

| Mount | Purpose |
|---|---|
| `./data` → `/data` | `config.json`, `htpasswd`, `clients.tsv`, traffic counters |
| `/etc/wireguard` → `/etc/wireguard` | the tunnel config the panel edits |
| `/var/run/docker.sock` | to run `wg` inside the tunnel container. For a tunnel on the host remove it and add `cap_add: [NET_ADMIN]` instead |

The same with `docker run`:

```bash
docker build -t awg-panel .
docker run -d --name awg-panel --restart unless-stopped \
  --network host \
  -e TZ=Europe/Berlin \
  -v "$PWD/data:/data" \
  -v /etc/wireguard:/etc/wireguard \
  -v /var/run/docker.sock:/var/run/docker.sock \
  awg-panel
```

<details>
<summary>Tunnel in a container, other paths, bridge network</summary>

**The tunnel runs in a container.** Name it in the config, and tell the panel where the same config file lives inside it:

```json
"tunnel": {
  "container": "wireguard",
  "config_path": "/opt/wireguard/wg0.conf",
  "config_in_container": "/config/wg0.conf"
}
```

Mount the host directory of the config at the same path as on the host (`/opt/wireguard:/opt/wireguard` instead of `/etc/wireguard:/etc/wireguard`).

**The tunnel config is elsewhere.** Change `tunnel.config_path` and the mount together.

**Bridge network instead of the host network.** The panel needs the host network to bind the tunnel's address and to see the server's traffic counters. In a bridge network it needs explicit values:

```json
"listen": ["0.0.0.0", 51821], "allowed_hosts": ["127.0.0.1:51821"], "uplink": "",
"clients": { "ipv4_network": "10.8.0.0/24", ... }
```

Publish the port to localhost only (`-p 127.0.0.1:51821:51821`) and reach it through an SSH tunnel: `ssh -L 51821:127.0.0.1:51821 user@server`.

</details>

## Install with systemd

```bash
sudo mkdir -p /opt/awg-panel /etc/awg-panel /var/lib/awg-panel
sudo cp awg_panel.py /opt/awg-panel/
sudo cp config.example.json /etc/awg-panel/config.json
sudo python3 /opt/awg-panel/awg_panel.py hash | sudo tee -a /etc/awg-panel/htpasswd
sudoedit /etc/awg-panel/config.json        # "state_dir": "/var/lib/awg-panel" and your paths
sudo cp awg-panel.service /etc/systemd/system/
sudo systemctl enable --now awg-panel
```

On the host, `wg` has to be installed (`wireguard-tools`) unless the tunnel runs in a container, and `docker` has to be installed if it does. Debian or Ubuntu: `sudo apt install wireguard-tools iproute2 qrencode`.

## Configuration

The config file is looked up at `--config PATH`, then `$AWG_PANEL_CONFIG`, then `/etc/awg-panel/config.json`, then `config.json` next to the script. Lines that start with `//` are comments. Relative paths are relative to the config file. See `config.example.json` for every key.

| Key | Default | Meaning |
|---|---|---|
| `listen` | `[null, 51821]` | `[address, port]`. `null` address: the tunnel's own address |
| `allowed_hosts` | none | Extra `Host` headers to accept, for example a DNS name of the server |
| `auth_file` | `htpasswd` | Panel logins, one `login:hash` per line |
| `state_dir` | `.` | Where the monthly traffic counters are kept |
| `uplink` | `null` | Server interface of the "Server" tile: `null` = interface of the default route, `""` = do not count |
| `tunnel.container` | `null` | Docker container the tunnel runs in |
| `tunnel.interface` | `wg0` | WireGuard interface name |
| `tunnel.config_path` | `wg0.conf` | The tunnel config, as seen by the panel |
| `tunnel.config_in_container` | none | The same file inside the tunnel container; required with `tunnel.container` |
| `clients.inventory` | `clients.tsv` | The client list |
| `clients.endpoint` | required | `host:port` the clients connect to |
| `clients.dns` | `1.1.1.1`, `8.8.8.8` | DNS servers written into client configs |
| `clients.allowed_ips` | `0.0.0.0/0` | Addresses routed through the tunnel, written into client configs |
| `clients.ipv4_network` | `null` | Network of the clients' IPv4 addresses, a `/24`. `null`: the network of the tunnel's own address |
| `clients.ipv6_prefix` | `null` | Also give clients an IPv6 address from this `/64`. `null`: IPv4-only configs |

The tunnel's own address is the first IPv4 address in the `[Interface]` section of the tunnel config or, when the config has none, the address of the running interface. The panel binds it, so it is reachable only through the VPN.

## Client inventory

One line per client in `clients.tsv`, tab-separated:

```
name	ipv4	ipv6	public key	private key	preshared key
laptop	10.8.0.2		<public key>	<private key>	<preshared key>
tv	10.8.0.3		<public key>
```

The second line is a client listed by hand. The panel writes the file for the clients it adds. To show clients that were created before the panel, add a line for each of them: the `name`, the `IPv4`, an empty IPv6 field and the **public key** from the tunnel config are enough to see, rename, enable, disable and delete the client. The private key and the preshared key are only needed to build its config, so without them the panel hides the config, QR and copy buttons of that client.

## Panel users

`python3 awg_panel.py hash` asks for a login and a password and prints the line for the auth file. In Docker: `docker compose run --rm awg-panel python awg_panel.py hash`. The file is read again when it changes, so new users work without a restart.

## Monthly traffic

- **Server** is everything the server's uplink interface receives and sends; **VPN clients** is the sum of the clients' WireGuard counters.
- Counting starts when the panel is first started; the right tile shows the date. WireGuard and the network card only keep running totals, so there is nothing to show for earlier months.
- Months follow the time zone of the panel process: `TZ` in `docker-compose.yml`, or the system time zone under systemd.

## Security

- Bind it to the tunnel's address and do not expose the port to the internet. For access without the VPN use an SSH tunnel: `ssh -L 51821:<tunnel address>:51821 user@server`.
- Passwords are stored as salted PBKDF2-HMAC-SHA256 hashes, and a wrong password costs half a second.
- Other web pages cannot drive the panel: only the expected `Host` is accepted, a POST must come from the panel's own origin and carry a header browsers do not send cross-site on their own.
- It is an admin tool: it edits the tunnel config and controls the tunnel, so it runs as root and, for a tunnel in a container, with the Docker socket mounted. Treat it accordingly.

## Tests

```bash
python3 -m unittest -v test_awg_panel
```

Files and the tunnel are replaced with fakes: nothing is written and no real `wg` command runs.

## License

[MIT](LICENSE)
