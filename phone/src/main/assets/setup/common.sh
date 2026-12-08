# Shared by the installer steps (the phone app runs each step as root over SSH, after this file).
set -euo pipefail
export DEBIAN_FRONTEND=noninteractive
export PATH="/usr/local/bin:/usr/local/sbin:/usr/sbin:/sbin:$PATH"
export UV_CACHE_DIR=/var/cache/fullskat-uv

# setenv KEY VALUE FILE: sets KEY=VALUE in an env file, replacing an existing line.
setenv() {
  local key="$1" value="$2" file="$3"
  touch "$file"
  if grep -q "^$key=" "$file"; then
    sed -i "s|^$key=.*|$key=$value|" "$file"
  else
    printf '%s=%s\n' "$key" "$value" >> "$file"
  fi
}

# wait_for URL SECONDS [curl options]: until the address answers with 2xx.
wait_for() {
  local url="$1" seconds="$2"; shift 2
  for _ in $(seq 1 "$seconds"); do
    curl -sf -o /dev/null "$@" "$url" && return 0
    sleep 1
  done
  return 1
}

ENV_FILE=/etc/fullskat/fullskat.env
