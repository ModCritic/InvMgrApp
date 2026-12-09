#!/bin/sh
# The inside of the seal sealed.py makes. Runs as root of a new user namespace (root only inside it:
# to the rest of the machine it is still the user who started it), in new network, mount and process
# namespaces, sets them up, and then runs the command as the user again.
#
# usage: inside.sh <this folder> <run folder> <uid> <gid> <home> <seconds to linger> <command...>
#
# The run folder holds read.list (a name, a tab and a path a line: what the command may read, each
# mounted read-only at /mnt/read/<name>), net/ with the resolv.conf, hosts and nsswitch.conf to use,
# results/ (writable, at /mnt/run/results) and sealed/, the empty throwaway folders. After the
# command, this waits the seconds given, so anything the command left running has time to act, and
# writes what is still running and what nftables saw into net/.
#
# Exit status: the command's own, or 90 when the file system view could not be set up, 91 the
# network, 92 nftables, 93 the stand-ins.
set -u
H=$1 R=$2 USER_ID=$3 GROUP_ID=$4 HOME_DIR=$5 LINGER=$6
shift 6
stop() { echo "sealed: could not set up $2" >&2; exit "$1"; }

# What the run may see of the real files, gathered under /mnt before the home folder is hidden:
# this folder read-only, the run folder writable, and each path read.list names read-only.
mount -t tmpfs -o mode=755 sealed /mnt || stop 90 "a staging area on /mnt"
mkdir /mnt/harness /mnt/run /mnt/read
{ mount --bind "$H" /mnt/harness && mount -o remount,bind,ro /mnt/harness; } || stop 90 "$H"
mount --bind "$R" /mnt/run || stop 90 "$R"
TAB=$(printf '\t')
while IFS="$TAB" read -r name path; do
    if [ -d "$path" ]; then mkdir "/mnt/read/$name"; else : > "/mnt/read/$name"; fi
    { mount --bind "$path" "/mnt/read/$name" && mount -o remount,bind,ro "/mnt/read/$name"; } \
        || stop 90 "$path"
done < "$R/read.list"

# Everything else read-only, and an empty throwaway folder over every place the user can write:
# the folder holding the home folder (so the real home, and the app's real data in it, are out of
# sight), /tmp, /var/tmp, /dev/shm, and /run, where the desktop's sockets and mounted drives are.
mount -o remount,bind,ro / || stop 90 "a read-only root"
S=/mnt/run/sealed
mount -t tmpfs -o mode=755 sealed "$(dirname "$HOME_DIR")" || stop 90 "a hidden home"
{ mkdir -p "$HOME_DIR" && mount --bind "$S/home" "$HOME_DIR"; } || stop 90 "the throwaway home"
for pair in tmp:/tmp vartmp:/var/tmp shm:/dev/shm; do
    mount --bind "$S/${pair%%:*}" "${pair#*:}" || stop 90 "${pair#*:}"
done
if [ -d /media ]; then mount -t tmpfs -o mode=755 sealed /media || stop 90 /media; fi
# Name lookups use /etc/hosts and the stand-in DNS server, never the host's own resolver.
for f in resolv.conf hosts nsswitch.conf; do
    mount --bind "/mnt/run/net/$f" "/etc/$f" || stop 90 "/etc/$f"
done
# /run last: once it is the throwaway one, `mount` keeps a table of its own mounts in /run/mount,
# which would then count as a file the run wrote.
mount --bind "$S/run" /run || stop 90 /run

# The network: loopback is the only interface, and every route leads into it.
{ ip link set lo up && ip route add default dev lo && ip -6 route add default dev lo; } \
    || stop 91 "loopback and its routes"
nft -f /mnt/harness/watch.nft || stop 92 "nftables"

# The stand-ins, started as root of the namespace so they can take port 53.
python3 -I /mnt/harness/listen.py /mnt/run/net/log.jsonl "$USER_ID" 2>> /mnt/run/net/listen.log &
L=$!
i=0
until grep -q '"ready"' /mnt/run/net/log.jsonl 2>/dev/null; do
    i=$((i + 1))
    [ "$i" -gt 150 ] && stop 93 "the stand-ins (net/listen.log says why)"
    sleep 0.1
done

# The command, as the user again: a nested user namespace maps the user's own id back.
unshare --user --map-user="$USER_ID" --map-group="$GROUP_ID" -- "$@" > /mnt/run/results/command.log 2>&1
RC=$?
sleep "$LINGER"
# Everything still running, for sealed.py to leave out this script, the stand-ins and ps itself.
# Straight into a file: through a pipe, ps could catch the shell's fork for the next command in the
# moment before it became that command, and list it as a second copy of this script.
echo "$L" > /mnt/run/net/stand-ins.pid
ps -e -o pid=,args= > /mnt/run/net/processes.txt
nft -j list table inet watch > /mnt/run/net/nft.json
exit "$RC"
