/*
 * rtest - post-de_thread abort race matrix.
 *
 * Coredumper processes share the target mm and fault as soon as the execing
 * thread's old tid goes ESRCH (after de_thread exchanged pids).  The coredump
 * sets old_mm->core_state, so exec_mmap() should refuse the exec.  Variants
 * cover CPU placement of the coredumper, fd-table delay and coredumper count.
 */
#define _GNU_SOURCE
#include <stdio.h>
#include <stdlib.h>
#include <string.h>
#include <unistd.h>
#include <errno.h>
#include <fcntl.h>
#include <sched.h>
#include <signal.h>
#include <stdint.h>
#include <stdatomic.h>
#include <pthread.h>
#include <sys/mman.h>
#include <sys/resource.h>
#include <sys/syscall.h>
#include <sys/wait.h>
#include <sys/prctl.h>

#define HELPER_STACK (1 << 20)
#define CPU_EXEC 2
#define NCRASH_MAX 4

static _Atomic int g_exec_tid;
static _Atomic int g_tgid;
static int g_fd_mode = 2;
static int g_ncrash = 1;
static int g_crash_cpu[NCRASH_MAX] = { 2 };
static void *g_mp;
static size_t g_mp_len = 1024UL * 1024UL * 1024UL;
static int g_use_mp = 1;

static void pin(int cpu)
{
    cpu_set_t s;
    CPU_ZERO(&s);
    CPU_SET(cpu, &s);
    sched_setaffinity(0, sizeof(s), &s);
}

static int mp_fn(void *x)
{
    int prot = PROT_READ;
    (void)x;
    pin(1);
    for (;;) {
        syscall(SYS_mprotect, g_mp, g_mp_len, prot);
        prot = (prot == PROT_READ) ? PROT_NONE : PROT_READ;
    }
}

static int files_sleeper_fn(void *x)
{
    (void)x;
    for (int i = 0; i < 3000; i++)
        usleep(1000);
    _exit(0);
}

static int crash_fn(void *x)
{
    int tid, tgid, cpu = (int)(intptr_t)x;
    (void)x;
    pin(cpu);
    while (!(tid = atomic_load(&g_exec_tid)))
        sched_yield();
    tgid = atomic_load(&g_tgid);
    for (;;) {
        long r = syscall(SYS_tgkill, tgid, tid, 0);

        if (r < 0 && errno == ESRCH)
            break;
        sched_yield();
    }
    *(volatile int *)(uintptr_t)0 = 1;
    for (;;)
        pause();
}

static void *exec_thread_fn(void *x)
{
    char *const av[] = { (char *)"", NULL };
    char *const ep[] = { (char *)"PATH=/system/bin", NULL };
    (void)x;
    pin(CPU_EXEC);
    prctl(PR_SET_NAME, "yexec", 0, 0, 0);
    atomic_store(&g_exec_tid, (int)syscall(SYS_gettid));
    for (volatile unsigned long i = 0; i < 2000000UL; i++)
        __asm__ volatile("" ::: "memory");
    execve("/proc/self/exe", av, ep);
    _exit(123);
}

static int spawn_vm(int (*fn)(void *), void *arg)
{
    void *st = mmap(NULL, HELPER_STACK, PROT_READ | PROT_WRITE,
                    MAP_PRIVATE | MAP_ANONYMOUS, -1, 0);
    if (st == MAP_FAILED)
        return -1;
    return clone(fn, (char *)st + HELPER_STACK, CLONE_VM | SIGCHLD, arg);
}

static int spawn_files(void)
{
    void *st = mmap(NULL, HELPER_STACK, PROT_READ | PROT_WRITE,
                    MAP_PRIVATE | MAP_ANONYMOUS, -1, 0);
    if (st == MAP_FAILED)
        return -1;
    return clone(files_sleeper_fn, (char *)st + HELPER_STACK,
                 CLONE_FILES | SIGCHLD, NULL);
}

static void inflate_fds(void)
{
    if (g_fd_mode == 1) {
        int fd = open("/dev/null", O_RDONLY);
        if (fd < 0)
            return;
        for (int i = 0; i < 32000; i++)
            if (dup(fd) < 0)
                break;
    } else if (g_fd_mode == 2) {
        for (int i = 0; i < 32000; i++)
            if (open("/dev/null", O_RDONLY) < 0)
                break;
    }
}

static void run_target(void)
{
    pthread_t th;

    pin(3);
    chdir("/data/local/tmp");
    atomic_store(&g_tgid, (int)getpid());
    setrlimit(RLIMIT_CORE, &(struct rlimit){ 0, 0 });
    if (g_use_mp) {
        g_mp = mmap(NULL, g_mp_len, PROT_NONE,
                    MAP_PRIVATE | MAP_ANONYMOUS, -1, 0);
        if (g_mp == MAP_FAILED)
            _exit(113);
        if (spawn_vm(mp_fn, NULL) < 0)
            _exit(114);
    }
    if (g_fd_mode) {
        inflate_fds();
        if (spawn_files() < 0)
            _exit(111);
    }
    for (int i = 0; i < g_ncrash; i++)
        if (spawn_vm(crash_fn, (void *)(intptr_t)g_crash_cpu[i]) < 0)
            _exit(112);
    if (pthread_create(&th, NULL, exec_thread_fn, NULL))
        _exit(115);
    for (;;)
        sched_yield();
}

static int wait_zombie(pid_t pid, siginfo_t *si)
{
    struct timespec pause = { .tv_nsec = 2000000 };
    for (int i = 0; i < 1500; i++) {
        memset(si, 0, sizeof(*si));
        if (waitid(P_PID, (id_t)pid, si, WEXITED | WNOHANG | WNOWAIT))
            return -1;
        if (si->si_pid == pid)
            return 0;
        nanosleep(&pause, NULL);
    }
    return -1;
}

static int read_comm(pid_t pid, char *buf, size_t n)
{
    char path[64];
    int fd;
    ssize_t r;

    snprintf(path, sizeof(path), "/proc/%d/comm", (int)pid);
    fd = open(path, O_RDONLY);
    if (fd < 0)
        return -1;
    r = read(fd, buf, n - 1);
    close(fd);
    if (r < 0)
        return -1;
    buf[r] = 0;
    buf[strcspn(buf, "\n")] = 0;
    return 0;
}

int main(int argc, char **argv)
{
    int iters = 10;
    const char *mode = "same";
    int aborts = 0;

    if (argv[0] && argv[0][0] == '\0')
        _exit(42);
    if (argc > 1)
        mode = argv[1];
    if (argc > 2)
        iters = atoi(argv[2]);
    if (!strcmp(mode, "same")) {
        g_ncrash = 1; g_crash_cpu[0] = 2;
    } else if (!strcmp(mode, "same3")) {
        g_ncrash = 3; g_crash_cpu[0] = 2; g_crash_cpu[1] = 2; g_crash_cpu[2] = 2;
    } else if (!strcmp(mode, "spread3")) {
        g_ncrash = 3; g_crash_cpu[0] = 0; g_crash_cpu[1] = 1; g_crash_cpu[2] = 2;
    } else if (!strcmp(mode, "spread6")) {
        g_ncrash = 4; g_crash_cpu[0] = 0; g_crash_cpu[1] = 1; g_crash_cpu[2] = 2; g_crash_cpu[3] = 3;
    } else if (!strcmp(mode, "same_nomp")) {
        g_ncrash = 1; g_crash_cpu[0] = 2; g_use_mp = 0;
    } else if (!strcmp(mode, "same_nofd")) {
        g_ncrash = 1; g_crash_cpu[0] = 2; g_fd_mode = 0;
    } else if (!strcmp(mode, "same_bare")) {
        g_ncrash = 1; g_crash_cpu[0] = 2; g_fd_mode = 0; g_use_mp = 0;
    }
    setvbuf(stdout, NULL, _IONBF, 0);
    printf("rtest mode=%s iters=%d ncrash=%d fd=%d mp=%d\n",
           mode, iters, g_ncrash, g_fd_mode, g_use_mp);
    for (int k = 0; k < iters; k++) {
        siginfo_t si;
        int st = 0;
        pid_t T = fork();
        if (T < 0)
            return 1;
        if (T == 0) {
            run_target();
            _exit(116);
        }
        if (wait_zombie(T, &si)) {
            printf("[%d] no zombie\n", k);
            kill(T, SIGKILL);
            waitpid(T, NULL, 0);
            continue;
        }
        {
            char comm[64] = "?";
            int aborted;
            read_comm(T, comm, sizeof(comm));
            aborted = !strcmp(comm, "yexec");
            if (aborted)
                aborts++;
            printf("[%d] pid=%d status=%d comm=%s %s\n",
                   k, T, si.si_status, comm, aborted ? "ABORTED" : "exec-ok");
        }
        waitpid(T, &st, 0);
    }
    printf("result: %d/%d aborted\n", aborts, iters);
    return 0;
}
