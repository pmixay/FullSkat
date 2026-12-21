// The Vela watch emulator through aiot-toolkit's own VvdManager (no KVM needed: QEMU ARM, headless).
//   node tools/emulator/vvd.js create [lite]   the "redmi_watch" VVD: 432 × 514 (Redmi Watch 6) or 410 × 502 (6 Lite)
//   node tools/emulator/vvd.js start           boots it headless and keeps running (adb: emulator-5554)
//   node tools/emulator/vvd.js shot <out.png>  screenshot over the emulator's gRPC controller
//   node tools/emulator/vvd.js tap <x> <y>     a mouse tap
//   node tools/emulator/vvd.js swipe <x> <y1> <y2>  a vertical drag (finger from y1 to y2: y2 > y1 scrolls up)
// VVD=<name> picks another device for start, shot, tap and swipe. Run from vela/ after `npm ci`, once
// `npx aiot initEmulatorEnv` (downloads the SDK to ~/.vela/sdk) and once `python3 tools/emulator/patch_image.py`
// (or `... 410 502` for the Lite): the SDK's image is made for a round 466 × 466 watch and shows quick apps at that
// size whatever the screen; the patched copy shows them at the Redmi Watch's real size.
const path = require('path')
const fs = require('fs')
const os = require('os')
const lib = path.resolve('node_modules/@aiot-toolkit/emulator')
const NAME = process.env.VVD || 'redmi_watch'
const [cmd, ...args] = process.argv.slice(2)

if (cmd === 'create' || cmd === 'start') {
  const { VvdManager } = require(lib)
  const m = new VvdManager({})
  if (cmd === 'create') {
    const [width, height] = args[0] === 'lite' ? [410, 502] : [432, 514]
    const image = path.join(os.homedir(), `.vela/sdk/system-images/vela-miwear-watch-5.0-${width}x${height}`)
    if (!fs.existsSync(image)) {
      console.log(`no ${image}: run python3 tools/emulator/patch_image.py${args[0] === 'lite' ? ' 410 502' : ''}`)
      process.exit(1)
    }
    try { m.deleteVvd(NAME) } catch (e) {}
    m.createVvd({
      name: NAME, arch: 'arm', width, height, shape: 'rect', flavor: 'watch', density: 320, skin: '',
      imageDir: image, customLcdRadius: 80, imageType: 'vela-miwear-watch-5.0',
    })
    console.log(m.getVvdInfo(NAME))
  } else {
    m.startVvd({
      vvdName: NAME, qtHideWindow: true, grpcPort: 8554, debugPort: 10055,
      stdoutCallback: (l) => console.log(l), stderrCallback: (l) => console.log('ERR', l),
    }).then((r) => console.log('STARTED', JSON.stringify(r.grpcConfig)))
      .catch((e) => { console.log('FAILED', e); process.exit(1) })
  }
} else if (cmd === 'shot' || cmd === 'tap' || cmd === 'swipe') {
  const { createGrpcClient } = require(path.join(lib, 'lib/vvd/grpc'))
  const { getRunningAvdConfigByName } = require(path.join(lib, 'lib/emulatorutil'))
  const g = createGrpcClient(getRunningAvdConfigByName(NAME))
  const meta = g.getAuthMeta()
  const call = (method, req) => new Promise((res, rej) => g.client[method](req, meta, (e, r) => (e ? rej(e) : res(r))))
  ;(async () => {
    await g.waitForReady()
    if (cmd === 'tap') {
      const [x, y] = args.map(Number)
      await call('sendMouse', { x, y, buttons: 1 })
      await new Promise((r) => setTimeout(r, 80))
      await call('sendMouse', { x, y, buttons: 0 })
    } else if (cmd === 'swipe') {
      // A pressed mouse moved in small steps is a drag the pages scroll with (sendTouch's coordinates come out of
      // range on this image and leave the pointer stuck).
      const [x, y1, y2] = args.map(Number)
      await call('sendMouse', { x, y: y1, buttons: 1 })
      for (let i = 1; i <= 12; i++) {
        await new Promise((r) => setTimeout(r, 30))
        await call('sendMouse', { x, y: Math.round(y1 + ((y2 - y1) * i) / 12), buttons: 1 })
      }
      await call('sendMouse', { x, y: y2, buttons: 0 })
    } else {
      const img = await call('getScreenshot', { format: 'PNG' })
      fs.writeFileSync(args[0], img.image)
      console.log('saved', args[0])
    }
    g.close()
  })().catch((e) => { console.error(e); process.exit(1) })
} else {
  console.log('usage: node tools/emulator/vvd.js create [lite] | start | shot <out.png> | tap <x> <y> | swipe <x> <y1> <y2>')
  process.exit(2)
}
