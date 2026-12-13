#!/usr/bin/env bash
# Runs a command while a disposable Samba server listens on 127.0.0.1:1445 (shares: "test" read/write, "ro" read-only).
# Verified flow: Ubuntu + `apt-get install samba`, smbd run as root. Credentials are throw-away test values.
#   tools/samba/with-samba.sh ./gradlew :smb:test
set -uo pipefail
SUDO=""; [ "$(id -u)" -ne 0 ] && SUDO="sudo"
W="${SAMBA_WORKDIR:-/tmp/sharehop-samba}"; HERE="$(cd "$(dirname "$0")" && pwd)"
$SUDO rm -rf "$W"; mkdir -p "$W"/{test,ro,state,priv,lock,cache,run}; chmod 777 "$W/test"; cp "$HERE/ro/hello.txt" "$W/ro/"
id tester >/dev/null 2>&1 || $SUDO useradd -M -s /usr/sbin/nologin tester
$SUDO chown -R tester "$W/test"
cat > "$W/smb.conf" <<CONF
[global]
  workgroup = WORKGROUP
  server role = standalone server
  map to guest = never
  smb ports = 1445
  bind interfaces only = yes
  interfaces = 127.0.0.1
  log level = 1
  log file = $W/log.%m
  state directory = $W/state
  private dir = $W/priv
  lock directory = $W/lock
  cache directory = $W/cache
  pid directory = $W/run
  server min protocol = SMB2
  disable spoolss = yes
  load printers = no
  printing = bsd
  printcap name = /dev/null
[test]
  path = $W/test
  read only = no
  valid users = tester
  force user = tester
  create mask = 0644
  directory mask = 0755
[ro]
  path = $W/ro
  read only = yes
  valid users = tester
CONF
$SUDO mkdir -p /run/samba /var/run/samba
printf 'testpass\ntestpass\n' | $SUDO smbpasswd -s -a -c "$W/smb.conf" tester >/dev/null
$SUDO smbd -D -s "$W/smb.conf"
for _ in $(seq 1 40); do (echo > /dev/tcp/127.0.0.1/1445) 2>/dev/null && break; sleep 0.5; done
(echo > /dev/tcp/127.0.0.1/1445) 2>/dev/null || { echo "Samba did not start; see $W/log.smbd" >&2; exit 2; }
export SMB_TEST_HOST=127.0.0.1 SMB_TEST_PORT=1445 SMB_TEST_SHARE=test SMB_TEST_USER=tester SMB_TEST_PASS=testpass SMB_TEST_RO_SHARE=ro SMB_TEST_REQUIRED=1
"$@"; rc=$?
$SUDO pkill smbd || true
exit $rc
