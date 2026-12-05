#define _GNU_SOURCE
#include <stdio.h>
#include <stdlib.h>
#include <string.h>
#include <unistd.h>
#include <errno.h>
#include <sched.h>
#include <signal.h>
#include <stdatomic.h>
#include <sys/mman.h>
#include <sys/resource.h>
#include <sys/wait.h>
#include <sys/prctl.h>
#include <sys/syscall.h>

static int crasher_fn(void *x)
{
    (void)x;
    printf("[crash] pid=%d tgid=%d dumpable=%d\n",
           (int)syscall(SYS_gettid), (int)getpid(),
           prctl(PR_GET_DUMPABLE, 0, 0, 0, 0));
    usleep(300000);
    printf("[crash] faulting\n");
    *(volatile int *)0 = 1;
    return 0;
}

static int run(void)
{
    void *st = mmap(NULL, 1 << 20, PROT_READ | PROT_WRITE,
                    MAP_PRIVATE | MAP_ANONYMOUS, -1, 0);
    printf("[T] pid=%d dumpable=%d\n", (int)getpid(),
           prctl(PR_GET_DUMPABLE, 0, 0, 0, 0));
    int p = clone(crasher_fn, (char *)st + (1 << 20), CLONE_VM | SIGCHLD, NULL);
    if (p < 0) {
        perror("clone");
        return 1;
    }
    printf("[T] crasher=%d\n", p);
    for (int i = 0; i < 200; i++)
        usleep(10000);
    printf("[T] survived 2s\n");
    return 0;
}

int main(int argc, char **argv)
{
    struct rlimit rl = { 0, 0 };
    if (argc > 1 && !strcmp(argv[1], "core"))
        setrlimit(RLIMIT_CORE, &(struct rlimit){ RLIM_INFINITY, RLIM_INFINITY });
    else
        setrlimit(RLIMIT_CORE, &rl);
    setvbuf(stdout, NULL, _IONBF, 0);
    pid_t T = fork();
    if (T == 0) {
        chdir("/data/local/tmp");
        run();
        _exit(0);
    }
    siginfo_t si;
    memset(&si, 0, sizeof(si));
    int st = 0;
    pid_t r = waitpid(T, &st, 0);
    if (r < 0) {
        perror("waitpid");
        return 1;
    }
    if (WIFSIGNALED(st))
        printf("target killed by signal %d\n", WTERMSIG(st));
    else
        printf("target exited %d\n", WEXITSTATUS(st));
    return 0;
}

