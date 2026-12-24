// The typing job: what the phone sent and how much of it was typed. Plain C++ without Arduino, so test/ runs it on a
// computer. The phone does the thinking (text to keys, pauses, layouts: phone/.../keyboard/KeyStrokes.kt); the board
// only plays strokes in order.
//
// A stroke is two bytes, { mods, key }: HID modifier bits and a HID keyboard usage. Usages 0..3 are never keys, so
// they carry the rest:
//   key 0: wait `mods` milliseconds
//   key 1: wait `mods` x 10 milliseconds
//   key 2: press and release only the modifiers (Alt+Shift switches the layout)
#pragma once

#include <stddef.h>
#include <stdint.h>
#include <string.h>

namespace fsk {

constexpr uint8_t PROTOCOL = 1;

constexpr uint8_t OP_WAIT_MS = 0;
constexpr uint8_t OP_WAIT_10MS = 1;
constexpr uint8_t OP_MODS = 2;
constexpr uint8_t OP_RESERVED = 3;

// First byte of a write to the control characteristic.
constexpr uint8_t CTL_START = 1;   // + total strokes (u32), hold ms (u16): a new job, dropping any earlier one
constexpr uint8_t CTL_STOP = 2;    // stop typing now
constexpr uint8_t CTL_FORGET = 3;  // forget the phone that says so

constexpr uint8_t FLAG_USB = 1;      // a computer is listening
constexpr uint8_t FLAG_TYPING = 2;   // a job is not finished
constexpr uint8_t FLAG_CAPS = 4;     // the computer's Caps Lock is on
constexpr uint8_t FLAG_PAIRING = 8;  // new phones may pair now

// Why the last job ended early.
enum Stop : uint8_t { STOP_NONE = 0, STOP_PHONE = 1, STOP_BUTTON = 2, STOP_USB = 3, STOP_LINK = 4 };

struct Stroke {
  uint8_t mods;
  uint8_t key;
};

inline void put32(uint8_t* p, uint32_t v) {
  for (int i = 0; i < 4; i++) p[i] = (uint8_t)(v >> (8 * i));
}
inline uint32_t get32(const uint8_t* p) {
  return p[0] | (uint32_t)p[1] << 8 | (uint32_t)p[2] << 16 | (uint32_t)p[3] << 24;
}

// Not thread-safe: the sketch holds a lock around every call.
template <size_t CAPACITY>
class Job {
 public:
  static constexpr size_t STATUS_SIZE = 20;

  void start(uint32_t total, uint16_t holdMs) {
    id_++;
    total_ = total;
    hold_ = holdMs < 1 ? 1 : holdMs > 1000 ? 1000 : holdMs;
    received_ = done_ = 0;
    odd_ = false;
    active_ = total > 0;
    stop_ = STOP_NONE;
  }

  // Strokes from the phone, in order; a write may end in the middle of one. False when nothing was started or the
  // phone sent more than fits (it must watch `done`): then the job stops, since a gap would garble the code.
  bool push(const uint8_t* data, size_t len) {
    if (!active_) return false;
    for (size_t i = 0; i < len; i++) {
      if (!odd_) {
        first_ = data[i];
        odd_ = true;
        continue;
      }
      odd_ = false;
      if (received_ - done_ >= CAPACITY || received_ >= total_) {
        end(STOP_LINK);
        return false;
      }
      buf_[received_ % CAPACITY] = Stroke{first_, data[i]};
      received_++;
    }
    return true;
  }

  // The next stroke to play. It counts as done with finish(), once it was typed.
  bool peek(Stroke& out) const {
    if (!active_ || done_ == received_) return false;
    out = buf_[done_ % CAPACITY];
    return true;
  }

  // `job` is the id() the stroke came from: a job started meanwhile is not advanced by the earlier one's stroke.
  void finish(uint8_t job) {
    if (!active_ || job != id_ || done_ == received_) return;
    done_++;
    if (done_ == total_) active_ = false;
  }

  void end(Stop why) {
    if (!active_) return;
    active_ = false;
    stop_ = why;
  }

  // The phone went away: what arrived whole is typed to the end, a part of a job is not.
  void linkLost() {
    if (received_ < total_) end(STOP_LINK);
  }

  bool active() const { return active_; }
  uint8_t id() const { return id_; }
  uint16_t hold() const { return hold_; }
  uint32_t done() const { return done_; }
  uint32_t received() const { return received_; }

  // { protocol, flags, job, stop reason, received u32, done u32, capacity u32, firmware version u32 }, little-endian.
  void status(uint8_t* out, uint8_t flags, uint32_t version) const {
    out[0] = PROTOCOL;
    out[1] = flags | (active_ ? FLAG_TYPING : 0);
    out[2] = id_;
    out[3] = stop_;
    put32(out + 4, received_);
    put32(out + 8, done_);
    put32(out + 12, (uint32_t)CAPACITY);
    put32(out + 16, version);
  }

 private:
  Stroke buf_[CAPACITY];
  uint32_t total_ = 0, received_ = 0, done_ = 0;
  uint16_t hold_ = 1;
  uint8_t id_ = 0, first_ = 0;
  Stop stop_ = STOP_NONE;
  bool active_ = false, odd_ = false;
};

}  // namespace fsk
