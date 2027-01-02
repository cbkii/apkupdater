#!/bin/sh
set -eu
umask 022
cd "$(dirname "$0")"
dest=$(mktemp -d)
trap 'rm -rf -- "$dest"' EXIT
install -d "$dest/DEBIAN" "$dest/usr/bin" "$dest/usr/lib/apkupdater" "$dest/usr/share/doc/apkupdater-service"
cat > "$dest/DEBIAN/control" <<'CONTROL'
Package: apkupdater-service
Version: 3.1.17
Architecture: all
Maintainer: APKUpdater contributors <noreply@github.com>
Section: utils
Priority: optional
Depends: python3 (>= 3.11), curl, ca-certificates, aapt, apksigner (>= 31), default-jre-headless, openssh-client
Recommends: openssh-server
Suggests: python3-telethon
Description: On-demand APKUpdater companion for private release sources
 Uses an existing restricted SSH command. Does not change sshd or trust settings.
CONTROL
for name in main common discovery releases upstream management acquisition listings protocol inspect_apk assets projects metadata fingerprint rock browser routes targets variants preload free_links channels broadcast; do
 install -m644 "service/$name.py" "$dest/usr/lib/apkupdater"
done
install -d "$dest/usr/lib/systemd/user"
install -m644 apkupdater-prefetch.service apkupdater-prefetch.timer "$dest/usr/lib/systemd/user/"
install -m644 README.md example.json "$dest/usr/share/doc/apkupdater-service/"
printf '%s\n' '#!/bin/sh' 'export PATH=/usr/bin:/bin' 'exec /usr/bin/python3 -IB /usr/lib/apkupdater/main.py "$@"' >"$dest/usr/bin/apkupdater-service"
chmod 755 "$dest" "$dest/usr/bin/apkupdater-service"
dpkg-deb --root-owner-group --build "$dest" apkupdater-service_3.1.17_all.deb
