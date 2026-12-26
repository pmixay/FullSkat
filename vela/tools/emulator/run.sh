#!/bin/bash
# Builds FullSkat Lite from vela/src, installs it on the running emulator and starts it.
#   tools/emulator/run.sh            as it is (shows "link needed": the emulator has no phone)
#   tools/emulator/run.sh --sample   a copy that starts linked with five sample dialogs, to look at the pages
#   tools/emulator/run.sh --phone    a copy that talks over HTTP to the phone app's code on this computer: see
#                                    phone/src/test/java/com/fullskat/phone/xiaomi/LiteEmulatorTest.kt
# Needs adb (Android SDK platform-tools) on PATH; run from vela/.
set -e
vela=$(pwd)
work=$(mktemp -d)
cp -r "$vela/src" "$vela/package.json" "$work/"
ln -s "$vela/node_modules" "$work/node_modules"
if [ "$1" = --sample ]; then
  python3 - "$work/src/app.ux" <<'PY'
import sys, time
p = sys.argv[1]; s = open(p).read()
now = int(time.time() * 1000)
titles = ["Погода на завтра в Москве", "Рецепт борща", "Why is the sky blue?", "Курс доллара", "Translate: good morning"]
items = ",".join("{id:'d%d',title:'%s',at:%d}" % (i, t, now - i * 4000000) for i, t in enumerate(titles))
old = "cache: { linked: false, dialogs: [],"
assert old in s, "app.ux cache changed"
open(p, 'w').write(s.replace(old, "cache: { linked: true, dialogs: [%s]," % items))
PY
fi
if [ "$1" = --phone ]; then
  # ".in": the toolkit looks through every .js file of the project and would ask for this one's feature in the real app too.
  cp "$vela/tools/emulator/interconnect-http.js.in" "$work/src/common/interconnect-http.js"
  sed -i "s#from '@system.interconnect'#from './interconnect-http'#" "$work/src/common/link.js"
  sed -i 's#"name": "system.interconnect"#"name": "system.fetch"#' "$work/src/manifest.json"
  grep -q interconnect-http "$work/src/common/link.js" && grep -q system.fetch "$work/src/manifest.json"
fi
(cd "$work" && npx aiot build > build.log 2>&1) || { tail -20 "$work/build.log"; exit 1; }
rpk=$(ls "$work"/dist/*.rpk | head -1)
adb=(adb -s emulator-5554)
installed() { "${adb[@]}" shell ls /data/app/com.fullskat.phone 2> /dev/null | grep -q manifest; }
# The emulator's firmware sometimes crashes when it closes an app on the screen and restarts, with the old build still
# there: then once more.
for try in 1 2 3; do
  installed || break
  "${adb[@]}" shell pm uninstall com.fullskat.phone > /dev/null 2>&1 || true
  sleep 3
  for wait in $(seq 20); do "${adb[@]}" shell ls /data/app > /dev/null 2>&1 && break; sleep 1; done
done
if installed; then echo "cannot remove the old build"; exit 1; fi
"${adb[@]}" push "$rpk" /data/quickapp/app/com.fullskat.phone.rpk
"${adb[@]}" shell pm install /data/quickapp/app/com.fullskat.phone.rpk
sleep 6
if ! installed; then echo "the install failed"; exit 1; fi
"${adb[@]}" shell am start com.fullskat.phone
sleep 4
"${adb[@]}" shell am start com.fullskat.phone # the first start right after an install can land on the watch face
rm -rf "$work"
