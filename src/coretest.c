#define _GNU_SOURCE
#include <stdio.h>
#include <stdlib.h>
#include <string.h>
#include <unistd.h>
#include <errno.h>
#include <signal.h>
#include <stdint.h>
#include <time.h>
#include <sys/mman.h>
#include <sys/resource.h>
#include <sys/wait.h>

static long now_ms(void)
{
    struct timespec ts;
    clock_gettime(CLOCK_MONOTONIC, &ts);
    return (long)ts.tv_sec * 1000 + ts.tv_nsec / 1000000;
}

int main(int argc, char **argv)
{
    int mb = argc > 1 ? atoi(argv[1]) : 64;
    int sparse = argc > 2 ? atoi(argv[2]) : 0;
    struct rlimit rl = { RLIM_INFINITY, RLIM_INFINITY };
    pid_t p;
    long t0;
    int st;

    setvbuf(stdout, NULL, _IONBF, 0);
    if (setrlimit(RLIMIT_CORE, &rl))
        perror("setrlimit");
    chdir("/data/local/tmp");
    printf("coretest pid=%d mb=%d sparse=%d\n", getpid(), mb, sparse);
    p = fork();
    if (p == 0) {
        size_t n = (size_t)mb << 20;
        unsigned char *m = mmap(NULL, n, PROT_READ | PROT_WRITE,
                                MAP_PRIVATE | MAP_ANONYMOUS, -1, 0);
        if (m == MAP_FAILED) _exit(2);
        if (sparse)
            m[0] = 1;
        else
            for (size_t i = 0; i < n; i += 4096)
                m[i] = (unsigned char)i;
        raise(SIGSEGV);
        _exit(3);
    }
    t0 = now_ms();
    waitpid(p, &st, 0);
    printf("child=%d status=%#x elapsed=%ldms\n", p, st, now_ms() - t0);
    return 0;
}
