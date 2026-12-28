// FullSkat Keyboard: an ESP32-S3 that types on a computer what the FullSkat phone app sends it.
//
// The computer sees an ordinary USB keyboard on the board's native USB port (no driver). The phone sends key strokes
// over Bluetooth LE to the service below; only a paired phone can. README.md: how to flash it, the protocol, the LED.
//
// Build: see build.sh (arduino-cli, esp32 core 4.0.0, NimBLE-Arduino 2.6.1).

#include <Arduino.h>
#if !defined(CONFIG_IDF_TARGET_ESP32S3)
#error "FullSkat Keyboard needs an ESP32-S3: the one with both a USB OTG port and Bluetooth"
#endif

#include <NimBLEDevice.h>
#include <USB.h>
#include <USBHID.h>
#include <tusb.h>
#include <atomic>
#include <vector>

#include "job.h"

static constexpr uint32_t FIRMWARE_VERSION = 1;
static const char* DEVICE_NAME = "FullSkat Keyboard";
static const char* SERVICE = "f5ca0001-6b65-7962-6f61-7264466c5374";
static const char* KEYS = "f5ca0002-6b65-7962-6f61-7264466c5374";     // write: strokes (job.h)
static const char* CONTROL = "f5ca0003-6b65-7962-6f61-7264466c5374";  // write: start, stop, forget
static const char* STATUS = "f5ca0004-6b65-7962-6f61-7264466c5374";   // read, notify: Job::status

static constexpr int BUTTON = 0;                      // BOOT, on every S3 board
static constexpr uint32_t PAIRING_MS = 60000;         // new phones may pair this long after a press of BOOT
static constexpr uint32_t FORGET_HOLD_MS = 5000;      // BOOT held this long forgets every phone
static constexpr uint32_t UNPAIRED_MS = 45000;        // a connection that did not pair by then is dropped
static constexpr uint32_t USB_LOST_MS = 3000;         // no computer for this long ends the job
static constexpr uint32_t STATUS_EVERY_MS = 150;
static constexpr uint16_t NO_CONN = 0xFFFF;

static fsk::Job<40960> job;  // 80 KB: about 20,000 characters with a pause after each one
static SemaphoreHandle_t lock;
struct Locked {
  Locked() { xSemaphoreTake(lock, portMAX_DELAY); }
  ~Locked() { xSemaphoreGive(lock); }
};

// ---------------------------------------------------------------- USB keyboard

static const uint8_t DESCRIPTOR[] = {TUD_HID_REPORT_DESC_KEYBOARD(HID_REPORT_ID(HID_REPORT_ID_KEYBOARD))};

// The core's USBHIDKeyboard drops a report the computer was not ready for without saying so, which would lose a
// character. This one tells.
class Keyboard : public USBHIDDevice {
 public:
  Keyboard() : hid(HID_ITF_PROTOCOL_KEYBOARD) {
    static bool added = false;
    if (!added) added = hid.addDevice(this, sizeof(DESCRIPTOR));
  }
  void begin() { hid.begin(); }
  bool report(uint8_t mods, uint8_t key) {
    hid_keyboard_report_t r = {};
    r.modifier = mods;
    r.keycode[0] = key;
    return hid.SendReport(HID_REPORT_ID_KEYBOARD, &r, sizeof(r), 200);
  }
  bool caps() const { return leds & KEYBOARD_LED_CAPSLOCK; }

  uint16_t _onGetDescriptor(uint8_t* buffer) override {
    memcpy(buffer, DESCRIPTOR, sizeof(DESCRIPTOR));
    return sizeof(DESCRIPTOR);
  }
  void _onOutput(uint8_t reportId, const uint8_t* buffer, uint16_t len) override {
    if (reportId == HID_REPORT_ID_KEYBOARD && len > 0) leds = buffer[0];
  }

 private:
  USBHID hid;
  volatile uint8_t leds = 0;
};
static Keyboard keyboard;

static bool usbReady() { return tud_mounted() && !tud_suspended(); }

// ---------------------------------------------------------------- Bluetooth

static NimBLECharacteristic* statusChar;
static std::vector<NimBLEAddress> phones;  // paired phones; only the BLE task and setup() touch it, under the lock
static std::atomic<uint16_t> conn{NO_CONN};
static std::atomic<bool> trusted{false};  // the connected phone is paired
static std::atomic<uint32_t> connectedAt{0};
static std::atomic<uint32_t> pairingUntil{0};
static std::atomic<uint32_t> reloadAt{0};
static std::atomic<bool> forgetAll{false};

static void loadPhones() {
  std::vector<NimBLEAddress> now;
  for (int i = 0; i < NimBLEDevice::getNumBonds(); i++) now.push_back(NimBLEDevice::getBondedAddress(i));
  Locked l;
  phones = now;
}

static bool pairingOpen() {
  Locked l;
  return phones.empty() || (int32_t)(pairingUntil - millis()) > 0;
}

static bool known(const NimBLEAddress& a) {
  Locked l;
  for (auto& p : phones)
    if (p == a) return true;
  return false;
}

class ServerEvents : public NimBLEServerCallbacks {
  void onConnect(NimBLEServer* server, NimBLEConnInfo& info) override {
    trusted = false;
    connectedAt = millis();
    conn = info.getConnHandle();
    Serial.println("phone connected");
  }
  void onDisconnect(NimBLEServer*, NimBLEConnInfo& info, int reason) override {
    if (conn != info.getConnHandle()) return;
    trusted = false;
    conn = NO_CONN;
    {
      Locked l;
      job.linkLost();
    }
    Serial.printf("phone disconnected (%d)\n", reason);
    NimBLEDevice::startAdvertising();
  }
  // Every new encryption, by a new pairing or by the keys of an earlier one.
  void onAuthenticationComplete(NimBLEConnInfo& info) override {
    if (!info.isEncrypted()) {
      NimBLEDevice::getServer()->disconnect(info.getConnHandle());
      return;
    }
    if (known(info.getIdAddress())) {
      trusted = true;
      Serial.println("known phone");
    } else if (pairingOpen()) {
      trusted = true;
      pairingUntil = millis();  // one phone per press
      // Its keys are stored right after this; the list is read back then.
      uint32_t at = millis() + 1500;
      reloadAt = at ? at : 1;
      Serial.println("new phone paired");
    } else {
      Serial.println("pairing refused: press BOOT first");
      NimBLEDevice::deleteBond(info.getIdAddress());
      NimBLEDevice::getServer()->disconnect(info.getConnHandle());
    }
  }
};

class ControlEvents : public NimBLECharacteristicCallbacks {
  void onWrite(NimBLECharacteristic* c, NimBLEConnInfo& info) override {
    if (!trusted) return;
    NimBLEAttValue v = c->getValue();
    const uint8_t* p = v.data();
    if (v.size() >= 7 && p[0] == fsk::CTL_START) {
      Locked l;
      job.start(fsk::get32(p + 1), p[5] | p[6] << 8);
    } else if (v.size() >= 1 && p[0] == fsk::CTL_STOP) {
      Locked l;
      job.end(fsk::STOP_PHONE);
    } else if (v.size() >= 1 && p[0] == fsk::CTL_FORGET) {
      trusted = false;
      NimBLEDevice::deleteBond(info.getIdAddress());
      uint32_t at = millis() + 200;
      reloadAt = at ? at : 1;
      NimBLEDevice::getServer()->disconnect(info.getConnHandle());
    }
  }
};

class KeysEvents : public NimBLECharacteristicCallbacks {
  void onWrite(NimBLECharacteristic* c, NimBLEConnInfo&) override {
    if (!trusted) return;
    NimBLEAttValue v = c->getValue();
    Locked l;
    job.push(v.data(), v.size());
  }
};

static void fillStatus(uint8_t* s) {
  uint8_t flags = (usbReady() ? fsk::FLAG_USB : 0) | (keyboard.caps() ? fsk::FLAG_CAPS : 0) | (pairingOpen() ? fsk::FLAG_PAIRING : 0);
  Locked l;
  job.status(s, flags, FIRMWARE_VERSION);
}

class StatusEvents : public NimBLECharacteristicCallbacks {
  void onRead(NimBLECharacteristic* c, NimBLEConnInfo&) override {
    uint8_t s[job.STATUS_SIZE];
    fillStatus(s);
    c->setValue(s, sizeof(s));
  }
};

static ServerEvents serverEvents;
static ControlEvents controlEvents;
static KeysEvents keysEvents;
static StatusEvents statusEvents;

static void beginBluetooth() {
  NimBLEDevice::init(DEVICE_NAME);
  NimBLEDevice::setMTU(247);  // one radio packet per write
  // Bonding with LE Secure Connections. A board without a display has nothing to compare ("just works"), so pairing
  // is only possible for the first phone or within a minute of pressing BOOT.
  NimBLEDevice::setSecurityAuth(true, false, true);
  NimBLEDevice::setSecurityIOCap(BLE_HS_IO_NO_INPUT_OUTPUT);
  loadPhones();

  NimBLEServer* server = NimBLEDevice::createServer();
  server->setCallbacks(&serverEvents, false);
  server->advertiseOnDisconnect(false);  // done in onDisconnect
  NimBLEService* s = server->createService(SERVICE);
  s->createCharacteristic(KEYS, NIMBLE_PROPERTY::WRITE | NIMBLE_PROPERTY::WRITE_ENC)->setCallbacks(&keysEvents);
  s->createCharacteristic(CONTROL, NIMBLE_PROPERTY::WRITE | NIMBLE_PROPERTY::WRITE_ENC, 16)->setCallbacks(&controlEvents);
  statusChar = s->createCharacteristic(STATUS, NIMBLE_PROPERTY::READ | NIMBLE_PROPERTY::READ_ENC | NIMBLE_PROPERTY::NOTIFY, 32);
  statusChar->setCallbacks(&statusEvents);
  server->start();

  NimBLEAdvertising* adv = NimBLEDevice::getAdvertising();
  adv->addServiceUUID(SERVICE);
  adv->enableScanResponse(true);  // the name does not fit beside a 128-bit id
  adv->setName(DEVICE_NAME);
  adv->start();
}

// ---------------------------------------------------------------- typing (its own task: button and status go on)

// Waits, but not past the end of the job.
static bool wait(uint32_t ms, uint8_t id) {
  uint32_t from = millis();
  while (millis() - from < ms) {
    {
      Locked l;
      if (!job.active() || job.id() != id) return false;
    }
    vTaskDelay(ms - (millis() - from) > 20 ? pdMS_TO_TICKS(10) : 1);
  }
  return true;
}

// Sends one report, again while the computer is not ready; false when it stays away or the job ended.
static bool report(uint8_t mods, uint8_t key, uint8_t id) {
  uint32_t from = millis();
  while (!(usbReady() && keyboard.report(mods, key))) {
    {
      Locked l;
      if (!job.active() || job.id() != id) return false;
      if (millis() - from > USB_LOST_MS) {
        job.end(fsk::STOP_USB);
        return false;
      }
    }
    vTaskDelay(1);
  }
  return true;
}

static void releaseAll() {
  for (int i = 0; i < 10 && !keyboard.report(0, 0); i++) vTaskDelay(pdMS_TO_TICKS(5));
}

static void typingTask(void*) {
  for (;;) {
    fsk::Stroke s;
    uint8_t id;
    uint16_t hold;
    bool any;
    {
      Locked l;
      any = job.peek(s);
      id = job.id();
      hold = job.hold();
    }
    if (!any) {
      vTaskDelay(pdMS_TO_TICKS(2));
      continue;
    }
    if (s.key == fsk::OP_WAIT_MS) {
      wait(s.mods, id);
    } else if (s.key == fsk::OP_WAIT_10MS) {
      wait(s.mods * 10u, id);
    } else if (s.key != fsk::OP_RESERVED) {
      // The modifiers go down before the key, as on a real keyboard: remote desktops and some games miss a Shift
      // that arrives together with its key.
      bool ok = s.mods == 0 || report(s.mods, 0, id);
      if (ok && s.key != fsk::OP_MODS) ok = report(s.mods, s.key, id);
      if (ok) wait(hold, id);
      if (!report(0, 0, id)) releaseAll();  // stopped meanwhile: never leave a key down
    }
    Locked l;
    job.finish(id);
  }
}

// ---------------------------------------------------------------- button, LED, status

static void led(uint8_t r, uint8_t g, uint8_t b) {
#ifdef RGB_BUILTIN
  static uint32_t shown = 0xFFFFFFFF;
  uint32_t c = r << 16 | g << 8 | b;
  if (c == shown) return;
  shown = c;
  rgbLedWrite(RGB_BUILTIN, r, g, b);
#endif
}

static void updateLed(bool typing) {
  bool blink = millis() / 400 % 2;
  if (typing) led(blink ? 24 : 6, blink ? 12 : 3, 0);          // amber, pulsing: typing
  else if (trusted) led(0, 10, 0);                             // green: the phone is connected
  else if (pairingOpen()) led(0, 0, blink ? 24 : 0);           // blue, blinking: a phone may pair
  else led(1, 1, 1);                                           // faint white: ready, waiting for the phone
}

static void updateButton(bool typing) {
  static uint32_t downAt = 0;
  static bool handled = false;
  bool down = digitalRead(BUTTON) == LOW;
  if (down && !downAt) {
    downAt = millis() | 1;
    handled = false;
    if (typing) {
      Locked l;
      job.end(fsk::STOP_BUTTON);
      handled = true;
    }
  } else if (down && !handled && millis() - downAt > FORGET_HOLD_MS) {
    handled = true;
    forgetAll = true;
  } else if (!down && downAt) {
    if (!handled && millis() - downAt > 30) pairingUntil = millis() + PAIRING_MS;
    downAt = 0;
  }
}

void setup() {
  lock = xSemaphoreCreateMutex();
  Serial.begin(115200);  // the UART port: the native USB port is only a keyboard
  Serial.printf("\nFullSkat Keyboard, firmware %u\n", (unsigned)FIRMWARE_VERSION);
  pinMode(BUTTON, INPUT_PULLUP);

  USB.productName(DEVICE_NAME);
  USB.manufacturerName("FullSkat");
  keyboard.begin();
  USB.begin();
  Serial.println("usb started");
  beginBluetooth();
  Serial.printf("bluetooth started, %u paired\n", (unsigned)phones.size());
  xTaskCreatePinnedToCore(typingTask, "typing", 4096, nullptr, 5, nullptr, 1);
}

void loop() {
  static uint8_t sent[decltype(job)::STATUS_SIZE];
  static uint32_t sentAt = 0;
  bool typing;
  {
    Locked l;
    typing = job.active();
  }
  updateButton(typing);
  updateLed(typing);

  if (reloadAt && (int32_t)(millis() - reloadAt) >= 0) {
    reloadAt = 0;
    loadPhones();
  }
  uint16_t c = conn;
  if (forgetAll.exchange(false)) {
    Serial.println("forgetting every phone");
    trusted = false;
    if (c != NO_CONN) NimBLEDevice::getServer()->disconnect(c);
    NimBLEDevice::deleteAllBonds();
    loadPhones();
  } else if (c != NO_CONN && !trusted && millis() - connectedAt > UNPAIRED_MS) {
    connectedAt = millis();
    NimBLEDevice::getServer()->disconnect(c);
  }
  if (c != NO_CONN && trusted && millis() - sentAt >= STATUS_EVERY_MS) {
    uint8_t now[sizeof(sent)];
    fillStatus(now);
    // Also once a second without a change, in case one got lost.
    if (memcmp(now, sent, sizeof(now)) != 0 || millis() - sentAt >= 1000) {
      memcpy(sent, now, sizeof(now));
      sentAt = millis();
      statusChar->notify(now, sizeof(now), c);
    }
  }
  delay(10);
}
