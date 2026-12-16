# awg-panel does not run the tunnel. It only needs to reach the tunnel's `wg`
# tool, the tunnel config and the client inventory; see README.md.
FROM python:3.12-alpine

# docker-cli       wg runs inside the tunnel container (tunnel.container in config.json)
# wireguard-tools  wg for a tunnel that runs on the host kernel (--cap-add NET_ADMIN)
# libqrencode-tools  the qrencode binary for QR codes (named "qrencode" in older Alpine)
# iproute2         finds the server's uplink interface for the monthly traffic counter
# tzdata           named time zones for TZ (month boundaries of the traffic counter)
RUN apk add --no-cache docker-cli wireguard-tools iproute2 tzdata \
 && (apk add --no-cache qrencode || apk add --no-cache libqrencode-tools)

COPY awg_panel.py /app/awg_panel.py

ENV AWG_PANEL_CONFIG=/data/config.json \
    PYTHONUNBUFFERED=1

# config.json, htpasswd, clients.tsv and the monthly traffic counters live here
VOLUME /data

EXPOSE 51821
WORKDIR /app
CMD ["python", "awg_panel.py"]
