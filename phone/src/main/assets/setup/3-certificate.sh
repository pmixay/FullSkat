# $1: the address the apps use (an IP or a host name). A self-signed certificate for it; the app pins it.
host="$1"
dir=/var/lib/fullskat/tls
install -d -o fullskat -g fullskat -m 700 "$dir"
if [ ! -s "$dir/cert.pem" ]; then
  if [[ "$host" =~ ^[0-9.]+$ || "$host" == *:* ]]; then san="IP:$host"; else san="DNS:$host"; fi
  openssl req -x509 -newkey ec -pkeyopt ec_paramgen_curve:prime256v1 -nodes -days 3650 \
    -subj "/CN=FullSkat" -addext "subjectAltName=$san" -keyout "$dir/key.pem" -out "$dir/cert.pem" 2>/dev/null
  chown fullskat:fullskat "$dir/key.pem" "$dir/cert.pem"
  chmod 600 "$dir/key.pem"
fi
echo "@@CERT"
cat "$dir/cert.pem"
