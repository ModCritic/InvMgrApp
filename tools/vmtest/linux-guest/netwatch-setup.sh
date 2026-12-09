#!/bin/sh
# For netwatch.py: run as root once, while the VM still has no network card. Installs the firewall
# (netwatch.nft) as a unit that runs before any network comes up, makes NetworkManager refuse to
# start unless that unit succeeded, so a firewall that fails to load leaves the VM offline, and
# adds the user the tested program runs as. Prints the checks it made.
set -eu
here="$(dirname "$0")"
install -m 0644 "$here/netwatch.nft" /etc/netwatch.nft
install -m 0644 "$here/netwatch-firewall.service" /etc/systemd/system/netwatch-firewall.service
mkdir -p /etc/systemd/system/NetworkManager.service.d
printf '[Unit]\nRequires=netwatch-firewall.service\nAfter=netwatch-firewall.service\n' \
    > /etc/systemd/system/NetworkManager.service.d/netwatch.conf
id netprobe >/dev/null 2>&1 || useradd --uid 1500 --create-home netprobe
systemctl daemon-reload
systemctl enable netwatch-firewall.service
systemctl start netwatch-firewall.service
nft list table inet netwatch >/dev/null && echo "firewall loaded"
systemctl show NetworkManager.service -p Requires | grep -q netwatch-firewall && echo "NetworkManager requires it"
echo "netprobe is uid $(id -u netprobe)"
