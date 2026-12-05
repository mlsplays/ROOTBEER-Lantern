/*
 * trace_probe.c - standalone ftrace/raw-ring diagnostic for the Quest 3 port.
 *
 * It does not trigger the bug.  It enables the kmem trace points through the
 * writable rss_stat trigger, then dumps raw-record type histograms and field
 * samples for four controlled activities:
 *
 *   timers : timer_create(CLOCK_THREAD_CPUTIME_ID) burst
 *   fault  : anonymous mmap + touch
 *   unmap  : munmap of that mapping
 *   setuid : setuid(getuid())  (allocates a fresh struct cred)
 *
 * Build:
 *   aarch64-linux-android21-clang -static -O2 -Wall -o trace_probe trace_probe.c
 */
#define _GNU_SOURCE
#include <errno.h>
#include <fcntl.h>
#include <sched.h>
#include <signal.h>
#include <stdint.h>
#include <stdio.h>
#include <stdlib.h>
#include <string.h>
#include <time.h>
#include <unistd.h>
#include <sys/mman.h>
#include <sys/syscall.h>
#include <sys/types.h>
#include <sys/wait.h>

#define TR "/sys/kernel/tracing"
#define PAGE 4096UL
#define MAXREC 400000

struct rec {
    unsigned type;
    int pid;
    int total;
    unsigned long long v[6]; /* payload words at +0,+8,+16,+24,+32,+40 */
};

static unsigned u32(const unsigned char *b, size_t o)
{
    unsigned v;
    memcpy(&v, b + o, 4);
    return v;
}

static unsigned long long u64(const unsigned char *b, size_t o)
{
    unsigned long long v;
    memcpy(&v, b + o, 8);
    return v;
}

static int wr(const char *path, const char *s)
{
    int fd = open(path, O_WRONLY);
    int r;
    if (fd < 0)
        return -1;
    r = write(fd, s, strlen(s));
    close(fd);
    return r < 0 ? -1 : 0;
}

static void pin(int cpu)
{
    cpu_set_t set;
    CPU_ZERO(&set);
    CPU_SET(cpu, &set);
    if (sched_setaffinity(0, sizeof(set), &set))
        perror("sched_setaffinity");
}

static void kick_rss(void)
{
    size_t len = 4UL << 20;
    unsigned char *p = mmap(NULL, len, PROT_READ | PROT_WRITE,
                            MAP_PRIVATE | MAP_ANONYMOUS, -1, 0);
    if (p == MAP_FAILED)
        return;
    for (size_t i = 0; i < len; i += PAGE)
        p[i] = 1;
    munmap(p, len);
}

static void enable_events(void)
{
    static const char *evs[] = {
        "enable_event:kmem:kmem_cache_alloc\n",
        "enable_event:kmem:mm_page_alloc\n",
        "enable_event:kmem:mm_page_free\n",
    };
    for (unsigned i = 0; i < sizeof(evs) / sizeof(evs[0]); i++) {
        int r = wr(TR "/events/kmem/rss_stat/trigger", evs[i]);
        printf("[trig] %s -> %d (%s)\n", evs[i], r,
               r ? strerror(errno) : "ok");
    }
    kick_rss();
}

static void drain_cpu(int cpu)
{
    unsigned char tmp[65536];
    char path[128];
    int fd;
    snprintf(path, sizeof(path), TR "/per_cpu/cpu%d/trace_pipe_raw", cpu);
    fd = open(path, O_RDONLY | O_NONBLOCK);
    if (fd < 0)
        return;
    while (read(fd, tmp, sizeof(tmp)) > 0)
        ;
    close(fd);
}

static void trace_reset(void)
{
    wr(TR "/tracing_on", "0");
    wr(TR "/trace", "\n");
    for (int c = 0; c < 8; c++)
        drain_cpu(c);
}

static void trace_on(void)
{
    wr(TR "/tracing_on", "1");
}

static void trace_off(void)
{
    wr(TR "/tracing_on", "0");
}

static long read_cpu(int cpu, unsigned char *buf, size_t cap)
{
    char path[128];
    size_t tot = 0;
    int fd;
    snprintf(path, sizeof(path), TR "/per_cpu/cpu%d/trace_pipe_raw", cpu);
    fd = open(path, O_RDONLY | O_NONBLOCK);
    if (fd < 0) {
        printf("[read] open %s: %s\n", path, strerror(errno));
        return -1;
    }
    while (tot + PAGE <= cap) {
        ssize_t r = read(fd, buf + tot, cap - tot);
        if (r <= 0) {
            if (r < 0 && errno != EAGAIN)
                printf("[read] errno=%d %s\n", errno, strerror(errno));
            break;
        }
        tot += (size_t)r;
        if (tot > (256UL << 20))
            break;
    }
    close(fd);
    return (long)tot;
}

static int parse_recs(const unsigned char *b, size_t n, struct rec *out,
                      int max)
{
    int cnt = 0;
    for (size_t base = 0; base + PAGE <= n; base += PAGE) {
        unsigned long long commit = u64(b, base + 8);
        size_t o = base + 16;
        size_t end = base + 16 + commit;
        if (commit == 0)
            continue;
        if (end > base + PAGE)
            end = base + PAGE;
        while (o + 4 <= end) {
            unsigned hdr = u32(b, o), tl = hdr & 31, td = hdr >> 5;
            size_t total;
            int data = 0;
            if (tl == 29) {
                if (!td)
                    break;
                total = 4 + u32(b, o + 4);
            } else if (tl == 30 || tl == 31) {
                total = 8;
            } else if (tl == 0) {
                total = 4 + u32(b, o + 4);
                data = 1;
            } else {
                total = 4 + tl * 4;
                data = 1;
            }
            size_t p = o + (tl == 0 ? 8 : 4);
            if (data && total >= 8 && p + 8 <= end && cnt < max) {
                struct rec *e = &out[cnt++];
                memset(e, 0, sizeof(*e));
                e->type = u32(b, p) & 0xffff;
                memcpy(&e->pid, b + p + 4, 4);
                e->total = (int)total;
                for (int i = 0; i < 6; i++)
                    if (p + (size_t)i * 8 + 8 <= end)
                        e->v[i] = u64(b, p + (size_t)i * 8);
            }
            if (total < 4)
                break;
            o += total;
        }
    }
    return cnt;
}

struct hist {
    unsigned type;
    unsigned count;
    int pid;
    int total;
    unsigned long long v[6];
};

static void dump(const char *label, const unsigned char *b, long n)
{
    static struct rec *recs;
    struct hist h[64];
    int hn = 0;
    int c;

    if (!recs)
        recs = malloc(sizeof(*recs) * MAXREC);
    if (!recs) {
        printf("[%s] malloc failed\n", label);
        return;
    }
    c = n > 0 ? parse_recs(b, (size_t)n, recs, MAXREC) : 0;
    printf("\n=== %s: bytes=%ld recs=%d ===\n", label, n, c);
    for (int i = 0; i < c; i++) {
        int k;
        for (k = 0; k < hn; k++)
            if (h[k].type == recs[i].type)
                break;
        if (k == hn) {
            if (hn >= 64)
                continue;
            memset(&h[hn], 0, sizeof(h[hn]));
            h[hn].type = recs[i].type;
            h[hn].pid = recs[i].pid;
            h[hn].total = recs[i].total;
            memcpy(h[hn].v, recs[i].v, sizeof(h[hn].v));
            hn++;
        }
        h[k].count++;
    }
    for (int i = 0; i < hn; i++) {
        for (int j = i + 1; j < hn; j++) {
            if (h[j].count > h[i].count) {
                struct hist t = h[i];
                h[i] = h[j];
                h[j] = t;
            }
        }
    }
    for (int i = 0; i < hn && i < 20; i++) {
        printf("type=%u count=%u pid=%d len=%d "
               "w0=%#llx w1=%#llx w2=%#llx w3=%#llx w4=%#llx w5=%#llx\n",
               h[i].type, h[i].count, h[i].pid, h[i].total,
               h[i].v[0], h[i].v[1], h[i].v[2], h[i].v[3], h[i].v[4],
               h[i].v[5]);
    }
}

static void phase_timers(unsigned char *buf, size_t cap, int cpu)
{
    int made = 0;
    printf("\n[phase] timers tid=%d\n", (int)syscall(SYS_gettid));
    trace_reset();
    trace_on();
    for (int i = 0; i < 512; i++) {
        struct sigevent ev;
        timer_t t;
        memset(&ev, 0, sizeof(ev));
        ev.sigev_notify = SIGEV_NONE;
        if (timer_create(CLOCK_THREAD_CPUTIME_ID, &ev, &t))
            break;
        made++;
    }
    trace_off();
    printf("[phase] timers made=%d\n", made);
    dump("timers", buf, read_cpu(cpu, buf, cap));
}

static void phase_fault_unmap(unsigned char *buf, size_t cap, int cpu)
{
    size_t len = 32UL << 20;
    unsigned char *p = mmap(NULL, len, PROT_READ | PROT_WRITE,
                            MAP_PRIVATE | MAP_ANONYMOUS, -1, 0);
    printf("\n[phase] fault/unmap p=%p len=%zu\n", p, len);
    if (p == MAP_FAILED)
        return;
    trace_reset();
    trace_on();
    for (size_t i = 0; i < len; i += PAGE)
        p[i] = 1;
    trace_off();
    dump("fault", buf, read_cpu(cpu, buf, cap));

    trace_reset();
    trace_on();
    munmap(p, len);
    trace_off();
    dump("unmap", buf, read_cpu(cpu, buf, cap));
}

static void phase_setuid(unsigned char *buf, size_t cap, int cpu)
{
    printf("\n[phase] setuid(getuid()) tid=%d uid=%d\n",
           (int)syscall(SYS_gettid), (int)getuid());
    trace_reset();
    trace_on();
    for (int i = 0; i < 8; i++)
        setuid(getuid());
    trace_off();
    dump("setuid", buf, read_cpu(cpu, buf, cap));
}

int main(int argc, char **argv)
{
    int cpu = 2;
    unsigned char *buf;
    size_t cap = 32UL << 20;

    setvbuf(stdout, NULL, _IONBF, 0);
    if (argc > 1)
        cpu = atoi(argv[1]);
    buf = malloc(cap);
    if (!buf) {
        printf("malloc failed\n");
        return 1;
    }
    printf("probe pid=%d tid=%d cpu=%d\n", getpid(),
           (int)syscall(SYS_gettid), cpu);
    pin(cpu);
    enable_events();
    usleep(50000);

    phase_timers(buf, cap, cpu);
    phase_fault_unmap(buf, cap, cpu);
    phase_setuid(buf, cap, cpu);

    printf("\nprobe done\n");
    return 0;
}
