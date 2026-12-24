// The job logic on a computer: c++ -std=c++17 -Wall -Wextra -fsanitize=address,undefined -o /tmp/job_test test/job_test.cpp && /tmp/job_test
#include "../job.h"

#include <cstdio>
#include <cstdlib>
#include <vector>

#define CHECK(x) \
  do { \
    if (!(x)) { \
      std::printf("FAILED %s:%d: %s\n", __FILE__, __LINE__, #x); \
      std::exit(1); \
    } \
  } while (0)

using namespace fsk;
using SmallJob = Job<8>;

static std::vector<uint8_t> play(SmallJob& j) {
  std::vector<uint8_t> keys;
  Stroke s;
  while (j.peek(s)) {
    keys.push_back(s.key);
    j.finish(j.id());
  }
  return keys;
}

static void feed(SmallJob& j, int from, int count) {
  for (int i = 0; i < count; i++) {
    uint8_t b[2] = {0, (uint8_t)(from + i)};
    CHECK(j.push(b, 2));
  }
}

int main() {
  SmallJob j;
  Stroke s;
  uint8_t st[SmallJob::STATUS_SIZE];

  // Nothing started: nothing accepted, nothing played.
  uint8_t one[2] = {0, 4};
  CHECK(!j.push(one, 2) && !j.peek(s) && !j.active());

  // More strokes than fit, sent as room appears: all of them, in order, over the ring's end.
  j.start(20, 5);
  CHECK(j.active() && j.hold() == 5);
  std::vector<uint8_t> typed;
  for (int sent = 0; sent < 20;) {
    int room = 8 - (int)(j.received() - j.done());
    int n = room < 20 - sent ? room : 20 - sent;
    if (n > 5) n = 5;
    feed(j, 10 + sent, n);
    sent += n;
    if (j.peek(s)) {
      typed.push_back(s.key);
      j.finish(j.id());
    }
  }
  for (uint8_t k : play(j)) typed.push_back(k);
  CHECK(typed.size() == 20);
  for (int i = 0; i < 20; i++) CHECK(typed[i] == 10 + i);
  CHECK(!j.active() && j.done() == 20);

  // A write that ends in the middle of a stroke.
  j.start(2, 1);
  uint8_t split[4] = {2, 30, 1, 31};
  CHECK(j.push(split, 3) && j.received() == 1 && j.push(split + 3, 1) && j.received() == 2);
  CHECK(j.peek(s) && s.mods == 2 && s.key == 30);
  play(j);

  // Too much at once ends the job instead of leaving a gap.
  j.start(20, 1);
  feed(j, 4, 8);
  CHECK(!j.push(one, 2) && !j.active());
  j.status(st, 0, 7);
  CHECK(st[3] == STOP_LINK && !(st[1] & FLAG_TYPING));

  // A new job drops the old one; a stroke of the old one that ends late does not advance the new one.
  j.start(3, 1);
  uint8_t old = j.id();
  feed(j, 4, 3);
  CHECK(j.peek(s));
  j.start(2, 1);
  feed(j, 40, 1);
  j.finish(old);
  CHECK(j.done() == 0 && j.peek(s) && s.key == 40);

  // The link drops: a whole job goes on, a part of one stops.
  j.linkLost();
  CHECK(!j.active() && !j.peek(s));
  j.start(2, 1);
  feed(j, 4, 2);
  j.linkLost();
  CHECK(j.active() && play(j).size() == 2 && !j.active());

  // Status bytes, as the phone reads them (BoardStatus.kt).
  j.start(3, 1);
  feed(j, 4, 2);
  CHECK(j.peek(s));
  j.finish(j.id());
  j.status(st, FLAG_USB | FLAG_CAPS, 0x01020304);
  CHECK(st[0] == PROTOCOL && st[1] == (FLAG_USB | FLAG_CAPS | FLAG_TYPING) && st[2] == j.id() && st[3] == STOP_NONE);
  CHECK(get32(st + 4) == 2 && get32(st + 8) == 1 && get32(st + 12) == 8 && get32(st + 16) == 0x01020304);
  j.end(STOP_BUTTON);
  j.end(STOP_PHONE);  // the first reason stays
  j.status(st, 0, 1);
  CHECK(st[3] == STOP_BUTTON);

  j.start(0, 0);
  CHECK(!j.active() && j.hold() == 1);
  std::puts("job: ok");
}
