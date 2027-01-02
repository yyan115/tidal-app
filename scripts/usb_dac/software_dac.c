// A USB DAC in software for the tests of bit-perfect output (see scripts/check_usb_dac.sh). It runs as root in the emulator.
//
// The kernels of the emulators from Android 14 on have a USB controller whose devices are programs (vhci_hcd, the client of USB/IP). The program plugs itself into it, so
// Android sees a DAC on a USB bus: USB Audio Class 2, high speed, with a clock of its own and a volume. The DAC takes the samples at the speed of its clock and writes them
// into a folder, one file for each start of the sound, named NUMBER-RATE-BITS.raw. The file events.txt there says when the sound started and stopped, what Android set, and
// where Android was late with the samples, as on an emulator that stands still. When the program ends, the DAC is unplugged.
//
// Usage: software_dac FOLDER RATES BITS, such as software_dac /data/local/tmp/usb-dac 44100,48000 16,24
// The messages of the controller: https://docs.kernel.org/usb/usbip_protocol.html, and the ones of the DAC: USB Device Class Definition for Audio Devices 2.0.
#include <arpa/inet.h>
#include <errno.h>
#include <fcntl.h>
#include <sched.h>
#include <poll.h>
#include <stdarg.h>
#include <stdint.h>
#include <stdio.h>
#include <stdlib.h>
#include <string.h>
#include <sys/socket.h>
#include <time.h>
#include <unistd.h>

#define CONTROLLER "/sys/devices/platform/vhci_hcd.0/"
#define LE16(x) (uint8_t)(x), (uint8_t)((x) >> 8)
#define LE32(x) LE16(x), LE16((x) >> 16)
enum { SUBMIT = 1, UNLINK = 2, SUBMITTED = 3, UNLINKED = 4 };
enum { CLOCK = 0x10, INPUT = 1, VOLUME = 2, OUTPUT = 3, MICROFRAME = 125000, LOUDEST = 0, QUIETEST = -64 * 256 };

struct message { uint32_t command, number, device, in, endpoint, value[7]; };  // every value in network order
struct packet { uint32_t offset, length, actual, status; };
struct transfer { struct transfer* next; uint32_t number, count, length; int64_t due; struct packet* packets; uint8_t* data; };
struct queue { struct transfer* first; int64_t busy; };                        // busy: until when the bus carries what is in the queue

static const char* folder;
static uint32_t rates[8], rate;
static int depths[3], rate_count, depth_count, controller, setting, sound = -1, sounds, muted;
static int16_t volume;
static unsigned long long played;
static uint8_t descriptor[512];
static int descriptor_length;
static struct queue queues[2];                                                 // the samples, and the speed of the clock that the DAC reports
static FILE* events;

static void fail(const char* what) { perror(what); exit(1); }
static int64_t now(void) { struct timespec t; clock_gettime(CLOCK_MONOTONIC, &t); return t.tv_sec * 1000000000LL + t.tv_nsec; }

static void event(const char* format, ...) {
    va_list values;
    va_start(values, format);
    fprintf(events, "%.3f ", now() / 1e9);
    vfprintf(events, format, values);
    fputc('\n', events);
    fflush(events);
    va_end(values);
}

static void take(void* to, size_t size) {
    if (size && recv(controller, to, size, MSG_WAITALL) != (ssize_t)size) { event("unplugged"); exit(0); }
}
static void give(const void* from, size_t size) {
    for (const char* at = from; size;) {
        ssize_t sent = send(controller, at, size, MSG_NOSIGNAL);
        if (sent < 0) { event("unplugged"); exit(0); }
        at += sent; size -= sent;
    }
}

static int list(const char* text, uint32_t* values, int most) {
    int count = 0;
    for (char* next = (char*)text; *next && count < most; next += *next == ',') values[count++] = strtoul(next, &next, 10);
    return count;
}

#define ADD(...) do { const uint8_t part[] = {__VA_ARGS__}; memcpy(descriptor + descriptor_length, part, sizeof part); descriptor_length += sizeof part; } while (0)
static void describe(void) {
    uint32_t fastest = 0;
    for (int i = 0; i < rate_count; i++) if (rates[i] > fastest) fastest = rates[i];
    ADD(9, 2, 0, 0, 2, 1, 0, 0x80, 50);                                        // two interfaces in one function for sound
    ADD(8, 11, 0, 2, 1, 0, 0x20, 0);
    ADD(9, 4, 0, 0, 0, 1, 1, 0x20, 0);                                         // the control: clock, input, volume and headphones
    ADD(9, 0x24, 1, LE16(0x0200), 4, LE16(64), 0);
    ADD(8, 0x24, 10, CLOCK, 3, 7, 0, 0);
    ADD(17, 0x24, 2, INPUT, LE16(0x0101), 0, CLOCK, 2, LE32(3), 0, LE16(0), 0);
    ADD(18, 0x24, 6, VOLUME, INPUT, LE32(0x0F), LE32(0), LE32(0), 0);
    ADD(12, 0x24, 3, OUTPUT, LE16(0x0302), 0, VOLUME, CLOCK, LE16(0), 0);
    ADD(9, 4, 1, 0, 0, 1, 2, 0x20, 0);                                         // the sound: off, and one setting for each depth
    for (int i = 0; i < depth_count; i++) {
        int bytes = depths[i] / 8, largest = (fastest / 8000 + 2) * 2 * bytes;
        ADD(9, 4, 1, i + 1, 2, 1, 2, 0x20, 0);
        ADD(16, 0x24, 1, INPUT, 0, 1, LE32(1), 2, LE32(3), 0);
        ADD(6, 0x24, 2, 1, bytes, depths[i]);
        ADD(7, 5, 0x01, 0x05, LE16(largest), 1);
        ADD(8, 0x25, 1, 0, 0, 0, LE16(0));
        ADD(7, 5, 0x81, 0x11, LE16(4), 4);
    }
    descriptor[2] = descriptor_length; descriptor[3] = descriptor_length >> 8;
}

static void stop_sound(void) {
    if (sound < 0) return;
    close(sound);
    sound = -1;
    event("stop %d bytes %llu", sounds, played);
}
static void start_sound(void) {
    char name[256];
    snprintf(name, sizeof name, "%s/%03d-%u-%d.raw", folder, ++sounds, rate, depths[setting - 1]);
    if ((sound = open(name, O_WRONLY | O_CREAT | O_TRUNC, 0644)) < 0) fail(name);
    played = 0;
    event("start %d rate %u bits %d", sounds, rate, depths[setting - 1]);
}

// Answers a request about the DAC. Gives the number of bytes of the answer, or -1 when the DAC does not know the request.
static int answer(const uint8_t* request, const uint8_t* in, uint8_t* out) {
    int type = request[0], what = request[1], value = request[2] | request[3] << 8, index = request[4] | request[5] << 8;
    int get = type & 0x80, part = index >> 8, topic = value >> 8;
#define ANSWER(...) do { const uint8_t bytes[] = {__VA_ARGS__}; memcpy(out, bytes, sizeof bytes); return sizeof bytes; } while (0)
    if (type == 0x80 && what == 6 && topic == 1) ANSWER(18, 1, LE16(0x0200), 0xEF, 2, 1, 64, LE16(0x1209), LE16(0x0001), LE16(0x0100), 1, 2, 3, 1);
    if (type == 0x80 && what == 6 && topic == 2) { memcpy(out, descriptor, descriptor_length); return descriptor_length; }
    if (type == 0x80 && what == 6 && value == 0x0300) ANSWER(4, 3, LE16(0x0409));
    if (type == 0x80 && what == 6 && topic == 3) {
        const char* text = (value & 255) == 1 ? "OpenTune" : (value & 255) == 2 ? "Software DAC" : "1";
        out[0] = 2 + 2 * strlen(text); out[1] = 3;
        for (int i = 0; text[i]; i++) { out[2 + 2 * i] = text[i]; out[3 + 2 * i] = 0; }
        return out[0];
    }
    if (type == 0x80 && what == 0) ANSWER(0, 0);
    if (type == 0x80 && what == 8) ANSWER(1);
    if (type == 0x00 && what == 9) return 0;
    if (!(type & 0x60) && (what == 1 || what == 3)) return 0;
    if (type == 0x81 && what == 10) ANSWER(index == 1 ? setting : 0);
    if (type == 0x01 && what == 11 && value <= depth_count) {
        if (index == 1) { stop_sound(); setting = value; queues[0].busy = queues[1].busy = 0; }
        return 0;
    }
    if ((type & 0x7F) != 0x21) return -1;
    if (part == CLOCK && topic == 1 && what == 1 && get) ANSWER(LE32(rate));
    if (part == CLOCK && topic == 1 && what == 1) {
        uint32_t wanted = in[0] | in[1] << 8 | in[2] << 16 | (uint32_t)in[3] << 24;
        for (int i = 0; i < rate_count; i++) if (rates[i] == wanted) { rate = wanted; return 0; }
        return -1;
    }
    if (part == CLOCK && topic == 1 && what == 2) {
        out[0] = rate_count; out[1] = 0;
        for (int i = 0; i < rate_count; i++) { const uint8_t range[12] = {LE32(rates[i]), LE32(rates[i]), LE32(0)}; memcpy(out + 2 + 12 * i, range, 12); }
        return 2 + 12 * rate_count;
    }
    if (part == CLOCK && topic == 2) ANSWER(1);
    if (part == VOLUME && topic == 1 && what == 1 && get) ANSWER(muted);
    if (part == VOLUME && topic == 1 && what == 1) { event("mute %d", muted = in[0]); return 0; }
    if (part == VOLUME && topic == 2 && what == 1 && get) ANSWER(LE16(volume));
    if (part == VOLUME && topic == 2 && what == 1) { volume = in[0] | in[1] << 8; event("volume %.1f dB", volume / 256.0); return 0; }
    if (part == VOLUME && topic == 2 && what == 2) ANSWER(LE16(1), LE16(QUIETEST), LE16(LOUDEST), LE16(128));
    return -1;
}

static void reply(uint32_t command, uint32_t number, int status, uint32_t length, const void* data, uint32_t count, struct packet* packets) {
    struct message m = {htonl(command), htonl(number), 0, 0, 0, {htonl(status), htonl(length), 0, htonl(count), 0, 0, 0}};
    give(&m, sizeof m);
    if (data) give(data, length);
    for (uint32_t i = 0; i < count * 4; i++) ((uint32_t*)packets)[i] = htonl(((uint32_t*)packets)[i]);
    give(packets, count * sizeof *packets);
}

static void finish(struct transfer* t, int reports) {
    uint8_t speed[4096];
    uint32_t length = 0, step = ((uint64_t)rate << 16) / 8000;                 // the frames of a microframe, as a number with 16 binary places
    if (!reports && setting && sound < 0) start_sound();
    for (uint32_t i = 0; i < t->count; i++) {
        struct packet* p = &t->packets[i];
        p->status = 0;
        p->actual = reports ? 4 : p->length;
        if (reports) memcpy(speed + length, (const uint8_t[]){LE32(step)}, 4);
        else if (sound >= 0 && write(sound, t->data + p->offset, p->length) != (ssize_t)p->length) fail("the file of the samples");
        length += p->actual;
    }
    if (!reports) played += length;
    reply(SUBMITTED, t->number, 0, length, reports ? speed : NULL, t->count, t->packets);
}
static void drop(struct transfer* t) { free(t->packets); free(t->data); free(t); }

static void receive(void) {
    struct message m;
    uint8_t out[512], *data = NULL;
    take(&m, sizeof m);
    uint32_t number = ntohl(m.number), in = ntohl(m.in), length = ntohl(m.value[1]), count = ntohl(m.value[3]), interval = ntohl(m.value[4]);
    if (ntohl(m.command) == UNLINK) {
        int found = 0;
        for (int i = 0; i < 2; i++) for (struct transfer** at = &queues[i].first; *at && !found; at = found ? at : &(*at)->next)
            if ((*at)->number == ntohl(m.value[0])) { struct transfer* gone = *at; *at = gone->next; drop(gone); found = 1; }
        return reply(UNLINKED, number, found ? -ECONNRESET : 0, 0, NULL, 0, NULL);
    }
    if (ntohl(m.command) != SUBMIT || length > 1 << 20) { errno = EPROTO; fail("a message of the controller"); }
    if (!in) { data = calloc(1, length + 4); take(data, length); }
    if (!ntohl(m.endpoint)) {
        int size = answer((uint8_t*)&m.value[5], data, out);
        reply(SUBMITTED, number, size < 0 ? -EPIPE : 0, size < 0 ? 0 : !in ? length : (uint32_t)size < length ? (uint32_t)size : length, in && size > 0 ? out : NULL, 0, NULL);
        return free(data);
    }
    if (!count || count > 1024) { errno = EPROTO; fail("a transfer without packets"); }
    struct transfer* t = calloc(1, sizeof *t);
    *t = (struct transfer){.number = number, .count = count, .length = length, .data = data, .packets = calloc(count, sizeof *t->packets)};
    take(t->packets, count * sizeof *t->packets);
    for (uint32_t i = 0; i < count * 4; i++) ((uint32_t*)t->packets)[i] = ntohl(((uint32_t*)t->packets)[i]);
    struct queue* queue = &queues[in];
    int64_t time = now();
    if (queue->busy < time) {
        if (!in && sound >= 0 && time - queue->busy > MICROFRAME) event("late by %.1f ms at byte %llu", (time - queue->busy) / 1e6, played);
        queue->busy = time;
    }
    t->due = queue->busy += (int64_t)count * interval * MICROFRAME;
    struct transfer** end = &queue->first;
    while (*end) end = &(*end)->next;
    *end = t;
}

static void plug(void) {
    char line[128], hub[8];
    int ends[2], port = -1, state;
    FILE* ports = fopen(CONTROLLER "status", "r");
    if (!ports) fail(CONTROLLER "status");
    while (fgets(line, sizeof line, ports) && (sscanf(line, "%7s %d %d", hub, &port, &state) != 3 || strcmp(hub, "hs") || state != 4)) port = -1;
    fclose(ports);
    if (port < 0 || socketpair(AF_UNIX, SOCK_STREAM, 0, ends)) fail("a free port of the controller");
    int attach = open(CONTROLLER "attach", O_WRONLY), length = snprintf(line, sizeof line, "%d %d %d 3", port, ends[1], 1 << 16 | 2);  // 3 is high speed
    if (attach < 0 || write(attach, line, length) != length) fail(CONTROLLER "attach");
    close(attach);
    close(ends[1]);
    controller = ends[0];
    event("plugged into port %d", port);
}

int main(int count, char** words) {
    if (count != 4) { fprintf(stderr, "usage: software_dac FOLDER RATES BITS\n"); return 2; }
    char name[256];
    folder = words[1];
    rate_count = list(words[2], rates, 8);
    depth_count = list(words[3], (uint32_t*)depths, 3);
    rate = rates[0];
    snprintf(name, sizeof name, "%s/events.txt", folder);
    if (!(events = fopen(name, "w"))) fail(name);
    sched_setscheduler(0, SCHED_FIFO, &(struct sched_param){.sched_priority = 50});
    describe();
    plug();
    for (;;) {
        int64_t due = INT64_MAX;
        for (int i = 0; i < 2; i++) if (queues[i].first && queues[i].first->due < due) due = queues[i].first->due;
        int64_t wait = due == INT64_MAX ? 1000000000 : due > now() ? due - now() : 0;
        struct pollfd ready = {.fd = controller, .events = POLLIN};
        if (ppoll(&ready, 1, &(struct timespec){wait / 1000000000, wait % 1000000000}, NULL) < 0 && errno != EINTR) fail("poll");
        if (ready.revents) receive();
        for (int i = 0; i < 2; i++) while (queues[i].first && queues[i].first->due <= now()) {
            struct transfer* t = queues[i].first;
            queues[i].first = t->next;
            finish(t, i);
            drop(t);
        }
    }
}
