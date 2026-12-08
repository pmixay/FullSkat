# $1: the HTTPS port. The service, its settings, the firewall, then a health check.
port="$1"
setenv DATA_DIR /var/lib/fullskat "$ENV_FILE"
setenv HOST 0.0.0.0 "$ENV_FILE"
setenv PORT "$port" "$ENV_FILE"
setenv SSL_CERTFILE /var/lib/fullskat/tls/cert.pem "$ENV_FILE"
setenv SSL_KEYFILE /var/lib/fullskat/tls/key.pem "$ENV_FILE"
chown root:fullskat "$ENV_FILE"
chmod 640 "$ENV_FILE"
cat > /etc/systemd/system/fullskat.service <<'UNIT'
[Unit]
Description=FullSkat server
After=network-online.target
Wants=network-online.target

[Service]
User=fullskat
Group=fullskat
WorkingDirectory=/var/lib/fullskat
EnvironmentFile=/etc/fullskat/fullskat.env
ExecStart=/opt/fullskat/venv/bin/python -m fullskat_server
Restart=always
RestartSec=3
NoNewPrivileges=true

[Install]
WantedBy=multi-user.target
UNIT
systemctl daemon-reload
systemctl enable fullskat >/dev/null 2>&1
systemctl restart fullskat
if command -v ufw >/dev/null && ufw status 2>/dev/null | grep -q "Status: active"; then ufw allow "$port/tcp" >/dev/null; fi
if command -v firewall-cmd >/dev/null && firewall-cmd --state >/dev/null 2>&1; then
  firewall-cmd -q --permanent --add-port="$port/tcp" && firewall-cmd -q --reload
fi
if ! wait_for "https://127.0.0.1:$port/healthz" 40 -k; then
  echo "FullSkat did not start:"
  journalctl -u fullskat -n 25 --no-pager || true
  exit 1
fi
echo "running"
