# Codex LB on this machine, reachable only from it (127.0.0.1:2455), and FullSkat set up to use and manage it.
id -u codex-lb >/dev/null 2>&1 || useradd --system --home-dir /var/lib/codex-lb --shell /usr/sbin/nologin codex-lb
install -d -o codex-lb -g codex-lb -m 700 /var/lib/codex-lb
install -d -m 755 /opt/codex-lb
export UV_PYTHON_INSTALL_DIR=/opt/codex-lb/python
[ -x /opt/codex-lb/venv/bin/python ] || uv venv -q --python 3.13 /opt/codex-lb/venv
uv pip install -q --python /opt/codex-lb/venv/bin/python --upgrade codex-lb
cat > /etc/systemd/system/codex-lb.service <<'UNIT'
[Unit]
Description=Codex LB (ChatGPT account load balancer for FullSkat)
After=network-online.target
Wants=network-online.target

[Service]
User=codex-lb
Group=codex-lb
WorkingDirectory=/var/lib/codex-lb
Environment=HOME=/var/lib/codex-lb
Environment=CODEX_LB_DATA_DIR=/var/lib/codex-lb
ExecStart=/opt/codex-lb/venv/bin/codex-lb --host 127.0.0.1 --port 2455
Restart=always
RestartSec=3
NoNewPrivileges=true

[Install]
WantedBy=multi-user.target
UNIT
systemctl daemon-reload
systemctl enable codex-lb >/dev/null 2>&1
systemctl restart codex-lb
if ! wait_for http://127.0.0.1:2455/api/accounts 90; then
  echo "Codex LB did not start:"
  journalctl -u codex-lb -n 25 --no-pager || true
  exit 1
fi
setenv CODEX_LB_URL http://127.0.0.1:2455 "$ENV_FILE"
setenv OPENAI_BASE_URL http://127.0.0.1:2455/v1 "$ENV_FILE"
# Codex LB takes any key while its proxy keys are off (it listens on this machine only); the provider needs one.
grep -q '^OPENAI_API_KEY=.' "$ENV_FILE" || setenv OPENAI_API_KEY codex-lb "$ENV_FILE"
install -d /etc/systemd/system/fullskat.service.d
cat > /etc/systemd/system/fullskat.service.d/codex-lb.conf <<'UNIT'
[Unit]
After=codex-lb.service
Wants=codex-lb.service
UNIT
systemctl daemon-reload
systemctl restart fullskat
port="$(grep '^PORT=' "$ENV_FILE" | cut -d= -f2)"
if ! wait_for "https://127.0.0.1:${port:-8443}/healthz" 40 -k; then
  echo "FullSkat did not come back:"
  journalctl -u fullskat -n 25 --no-pager || true
  exit 1
fi
echo "running"
