# The tools the other steps use: curl, openssl, tar; systemd runs the services.
command -v systemctl >/dev/null || { echo "This server has no systemd; FullSkat needs it."; exit 1; }
if command -v apt-get >/dev/null; then
  apt-get -o DPkg::Lock::Timeout=300 update -q
  apt-get -o DPkg::Lock::Timeout=300 install -y -q curl ca-certificates openssl tar
elif command -v dnf >/dev/null; then
  dnf install -y -q curl ca-certificates openssl tar
elif command -v yum >/dev/null; then
  yum install -y -q curl ca-certificates openssl tar
else
  for tool in curl openssl tar; do
    command -v "$tool" >/dev/null || { echo "$tool is missing and no known package manager was found."; exit 1; }
  done
fi
# uv installs Python and the server's packages, whatever Python the system has.
if ! command -v uv >/dev/null; then
  curl -LsSf https://astral.sh/uv/install.sh | env UV_INSTALL_DIR=/usr/local/bin UV_NO_MODIFY_PATH=1 INSTALLER_NO_MODIFY_PATH=1 sh
fi
uv --version
