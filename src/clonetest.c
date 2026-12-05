#define _GNU_SOURCE
#include <stdio.h>
#include <string.h>
#include <unistd.h>
#include <fcntl.h>
#include <sched.h>
#include <signal.h>
#include <stdlib.h>
#include <sys/mman.h>
#include <sys/syscall.h>

static char stk[1 << 16];

static int fn(void *x)
{
    char buf[1024];
    int n;

    n = snprintf(buf, sizeof(buf),
                 "[child] gettid=%d getpid=%d rawpid=%d\n",
                 (int)syscall(SYS_gettid), (int)getpid(),
                 (int)syscall(SYS_getpid));
    write(1, buf, n);
    int fd = open("/proc/self/status", O_RDONLY);
    if (fd >= 0) {
        n = read(fd, buf, sizeof(buf) - 1);
        close(fd);
        if (n > 0) {
            buf[n] = 0;
            char *p = strstr(buf, "Tgid:");
            if (p) {
                char *e = strchr(p, '\n');
                if (e) *e = 0;
                dprintf(1, "[child] %s\n", p);
            }
            p = strstr(buf, "Pid:");
            if (p) {
                char *e = strchr(p, '\n');
                if (e) *e = 0;
                dprintf(1, "[child] %s\n", p);
            }
        }
    }
    _exit(0);
}

int main(void)
{
    int p;
    char b[256];
    int n = snprintf(b, sizeof(b), "[parent] gettid=%d getpid=%d rawpid=%d\n",
                     (int)syscall(SYS_gettid), (int)getpid(),
                     (int)syscall(SYS_getpid));
    write(1, b, n);
    p = clone(fn, stk + sizeof(stk), CLONE_VM | SIGCHLD, NULL);
    dprintf(1, "[parent] clone=%d\n", p);
    sleep(1);
    dprintf(1, "[parent] /proc/self/task count: ");
    system("ls /proc/self/task | wc -l");
    return 0;
}
