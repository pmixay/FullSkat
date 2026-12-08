# $1: the uploaded archive of the server's code. Code in /opt/fullskat, data in /var/lib/fullskat (kept on reinstall).
archive="$1"
id -u fullskat >/dev/null 2>&1 || useradd --system --home-dir /var/lib/fullskat --shell /usr/sbin/nologin fullskat
install -d -o fullskat -g fullskat -m 750 /var/lib/fullskat
install -d -m 755 /opt/fullskat /etc/fullskat
rm -rf /opt/fullskat/server.new
mkdir /opt/fullskat/server.new
tar -xzf "$archive" -C /opt/fullskat/server.new
rm -rf /opt/fullskat/server
mv /opt/fullskat/server.new /opt/fullskat/server
rm -f "$archive"
# Python lives under /opt so the service user can run it (uv's default is root's home).
export UV_PYTHON_INSTALL_DIR=/opt/fullskat/python
[ -x /opt/fullskat/venv/bin/python ] || uv venv -q --python 3.12 /opt/fullskat/venv
uv pip install -q --python /opt/fullskat/venv/bin/python --reinstall-package fullskat-server "/opt/fullskat/server[heic]"
echo "installed"
