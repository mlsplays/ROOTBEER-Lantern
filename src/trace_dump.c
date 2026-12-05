/*
 * trace_dump.c - dump raw ftrace ring pages for one CPU to a file.
 *
 * Usage:
 *   trace_dump <cpu> <outfile> <phase> [count]
 *
 * phases:
 *   timers  - create <count> CLOCK_THREAD_CPUTIME_ID timers (default 512)
 *   setuid  - call setuid(getuid()) <count> times (default 16)
 *   fault   - map/touch/unmap 32MB
 *   order   - allocate/free order-1 and order-2 pages via pipes
 *   mixed   - setuid burst plus a 16MB fault burst
 *
 * The file is a concatenation of complete 4KB ring-buffer pages.  Each page
 * starts with the ring page header (commit at +8) and records at +16.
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
#include <sys/socket.h>

#define TR "/sys/kernel/tracing"
#define PAGE 4096UL
#define MAXBUF (64UL << 20)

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

static void reset_trace(int cpu)
{
    wr(TR "/tracing_on", "0");
    wr(TR "/trace", "\n");
    drain_cpu(cpu);
}

static void trig(const char *ev, int on)
{
    char cmd[128];
    snprintf(cmd, sizeof(cmd), "%senable_event:kmem:%s", on ? "" : "!", ev);
    wr(TR "/events/kmem/rss_stat/trigger", cmd);
}

static void fault_pages(size_t len)
{
    unsigned char *p = mmap(NULL, len, PROT_READ | PROT_WRITE,
                            MAP_PRIVATE | MAP_ANONYMOUS, -1, 0);
    if (p == MAP_FAILED)
        return;
    for (size_t i = 0; i < len; i += PAGE)
        p[i] = 1;
    munmap(p, len);
}

static void do_timers(int n)
{
    struct sigevent ev;
    for (int i = 0; i < n; i++) {
        timer_t t;
        memset(&ev, 0, sizeof(ev));
        ev.sigev_notify = SIGEV_NONE;
        if (timer_create(CLOCK_THREAD_CPUTIME_ID, &ev, &t))
            break;
    }
}

static void do_setuid(int n)
{
    for (int i = 0; i < n; i++)
        setuid(getuid());
}

static int do_cred(void)
{
    int pfd[2];
    pid_t p;
    char ch = 0;

    if (pipe(pfd))
        return -1;
    p = fork();
    if (p == 0) {
        char *const av[] = { (char *)"", (char *)"credchild", NULL };
        char *const ep[] = { NULL };
        pin(2);
        dup2(pfd[1], 3);
        close(pfd[0]);
        close(pfd[1]);
        execve("/proc/self/exe", av, ep);
        _exit(127);
    }
    close(pfd[1]);
    if (read(pfd[0], &ch, 1) != 1)
        return -1;
    close(pfd[0]);
    kill(p, SIGKILL);
    waitpid(p, NULL, 0);
    return 0;
}

static void do_exec(void)
{
    pid_t p = fork();
    if (p == 0) {
        char *const av[] = { (char *)"", NULL };
        char *const ep[] = { NULL };
        execve("/proc/self/exe", av, ep);
        _exit(127);
    }
    waitpid(p, NULL, 0);
}

static int g_sock[512][2];
static int g_sock_n;

static void do_sock(void)
{
    int snd = 16 << 20;
    char b[8192];

    memset(b, 0x43, sizeof(b));
    for (int i = 0; i < 512; i++) {
        if (socketpair(AF_UNIX, SOCK_STREAM, 0, g_sock[i]))
            break;
        setsockopt(g_sock[i][0], SOL_SOCKET, SO_SNDBUF, &snd, sizeof(snd));
        setsockopt(g_sock[i][1], SOL_SOCKET, SO_RCVBUF, &snd, sizeof(snd));
        g_sock_n++;
    }
    for (int i = 0; i < g_sock_n; i++) {
        for (int w = 0; w < 64; w++)
            if (write(g_sock[i][0], b, sizeof(b)) != sizeof(b))
                break;
    }
}

static void do_order(void)
{
    int p1[2], p2[2];
    char b1[8192], b2[16384];
    if (pipe(p1) || pipe(p2))
        return;
    memset(b1, 0x41, sizeof(b1));
    memset(b2, 0x42, sizeof(b2));
    for (int i = 0; i < 64; i++) {
        if (write(p1[1], b1, sizeof(b1)) != sizeof(b1))
            break;
        if (write(p2[1], b2, sizeof(b2)) != sizeof(b2))
            break;
    }
    close(p1[1]);
    close(p2[1]);
    close(p1[0]);
    close(p2[0]);
}

int main(int argc, char **argv)
{
    int cpu = 2;
    const char *out;
    const char *phase;
    int count = 0;
    unsigned char *buf;
    size_t cap = MAXBUF;
    char path[128];
    int fd;
    ssize_t total = 0;

    if (argc > 1 && !strcmp(argv[1], "credchild")) {
        pin(2);
        (void)syscall(SYS_setuid, (uid_t)syscall(SYS_getuid));
        if (write(3, "H", 1) != 1)
            _exit(128);
        for (;;)
            pause();
    }
    if (argc > 0 && argv[0] && argv[0][0] == '\0')
        _exit(42);
    setvbuf(stdout, NULL, _IONBF, 0);
    if (argc < 4) {
        printf("usage: %s <cpu> <outfile> <phase> [count]\n", argv[0]);
        return 2;
    }
    cpu = atoi(argv[1]);
    out = argv[2];
    phase = argv[3];
    if (argc > 4)
        count = atoi(argv[4]);

    printf("dump pid=%d tid=%d cpu=%d phase=%s count=%d\n", getpid(),
           (int)syscall(SYS_gettid), cpu, phase, count);
    pin(cpu);

    wr(TR "/buffer_size_kb", "8192");
    trig("kmem_cache_alloc", 0);
    trig("mm_page_alloc", 0);
    trig("mm_page_free", 0);
    trig("kmem_cache_alloc", 1);
    trig("mm_page_alloc", 1);

    reset_trace(cpu);
    wr(TR "/tracing_on", "1");

    if (!strcmp(phase, "timers"))
        do_timers(count ? count : 512);
    else if (!strcmp(phase, "setuid"))
        do_setuid(count ? count : 16);
    else if (!strcmp(phase, "fault"))
        fault_pages(32UL << 20);
    else if (!strcmp(phase, "sock"))
        do_sock();
    else if (!strcmp(phase, "exec"))
        do_exec();
    else if (!strcmp(phase, "cred"))
        do_cred();
    else if (!strcmp(phase, "order"))
        do_order();
    else if (!strcmp(phase, "mixed")) {
        do_setuid(count ? count : 8);
        fault_pages(16UL << 20);
    } else {
        printf("unknown phase\n");
        return 2;
    }

    wr(TR "/tracing_on", "0");
    usleep(20000);

    buf = malloc(cap);
    if (!buf) {
        printf("malloc failed\n");
        return 1;
    }
    snprintf(path, sizeof(path), TR "/per_cpu/cpu%d/trace_pipe_raw", cpu);
    fd = open(path, O_RDONLY | O_NONBLOCK);
    if (fd < 0) {
        printf("open %s: %s\n", path, strerror(errno));
        return 1;
    }
    while (total + (ssize_t)PAGE <= (ssize_t)cap) {
        ssize_t r = read(fd, buf + total, cap - total);
        if (r <= 0) {
            if (r < 0 && errno != EAGAIN)
                printf("read: %s\n", strerror(errno));
            break;
        }
        total += r;
    }
    close(fd);

    if (getenv("ALLCPU")) {
        for (int c = 0; c < 8; c++) {
            if (c == cpu)
                continue;
            snprintf(path, sizeof(path), TR "/per_cpu/cpu%d/trace_pipe_raw", c);
            fd = open(path, O_RDONLY | O_NONBLOCK);
            if (fd < 0)
                continue;
            while (total + (ssize_t)PAGE <= (ssize_t)cap) {
                ssize_t r = read(fd, buf + total, cap - total);
                if (r <= 0)
                    break;
                total += r;
            }
            close(fd);
        }
    }

    fd = open(out, O_WRONLY | O_CREAT | O_TRUNC, 0644);
    if (fd < 0) {
        printf("open %s: %s\n", out, strerror(errno));
        return 1;
    }
    if (write(fd, buf, (size_t)total) != total) {
        printf("write failed\n");
        close(fd);
        return 1;
    }
    close(fd);
    printf("dumped %ld bytes to %s\n", (long)total, out);
    return 0;
}
