/*
 * atest - find a winning post-de_thread abort race on 5.10.252.
 *
 * A separate process (clone CLONE_VM, no CLONE_THREAD) shares the mm with
 * the target and faults right after the execing thread's old tid becomes
 * ESRCH (i.e. de_thread exchanged pids and released the old leader).
 * do_coredump() then sets old_mm->core_state and zaps the execing task,
 * so exec_mmap()'s core_state check should abort the exec after de_thread.
 *
 * Two levers are tested:
 *   - an mprotect locker holds mmap_lock for a while so both the coredump
 *     write-lock and the exec read-lock queue up before the check
 *   - a large shared fd table makes unshare_files() (called after de_thread
 *     and before exec_mmap) slower
 */
#define _GNU_SOURCE
#include <stdio.h>
#include <stdlib.h>
#include <stddef.h>
#include <string.h>
#include <unistd.h>
#include <errno.h>
#include <fcntl.h>
#include <sched.h>
#include <signal.h>
#include <stdint.h>
#include <stdatomic.h>
#include <time.h>
#include <pthread.h>
#include <sys/mman.h>
#include <sys/resource.h>
#include <sys/syscall.h>
#include <sys/wait.h>
#include <sys/prctl.h>

#define HELPER_STACK (1 << 20)
#define CPU_EXEC 2
#define CPU_CRASH 0
#define CPU_LOCK 1
#define MP_LEN (1024UL * 1024UL * 1024UL)

static _Atomic int g_exec_tid;
static _Atomic int g_tgid;
static _Atomic int g_mp_run, g_mp_started;
static int g_fd_inflate = 1;
static int g_use_mp = 1;
static int g_use_robust = 0;
static void *g_mp;
static size_t g_mp_len = MP_LEN;

#define ROBUST_ENTRIES 2048
struct rlist {
    struct rlist *next;
    uint32_t futex;
} __attribute__((aligned(16)));
struct rhead {
    struct rlist *next;
    long futex_offset;
    struct rlist *pending;
};
static struct rlist g_rent[ROBUST_ENTRIES];
static struct rhead g_rhead;

static void robust_setup(void)
{
    for (int i = 0; i < ROBUST_ENTRIES; i++) {
        g_rent[i].next = (i + 1 < ROBUST_ENTRIES)
                             ? &g_rent[i + 1]
                             : (struct rlist *)&g_rhead.next;
        g_rent[i].futex = (uint32_t)atomic_load(&g_tgid);
    }
    g_rhead.next = &g_rent[0];
    g_rhead.futex_offset = (long)offsetof(struct rlist, futex);
    g_rhead.pending = NULL;
}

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
    pin(CPU_LOCK);
    atomic_store(&g_mp_started, 1);
    while (atomic_load(&g_mp_run)) {
        syscall(SYS_mprotect, g_mp, g_mp_len, prot);
        prot = (prot == PROT_READ) ? PROT_NONE : PROT_READ;
    }
    _exit(0);
}

static int files_sleeper_fn(void *x)
{
    (void)x;
    for (int i = 0; i < 3000; i++)
        usleep(1000);
    _exit(0);
}

static int coredump_fn(void *x)
{
    int tid, tgid;
    (void)x;
    pin(CPU_CRASH);
    while (!(tid = atomic_load(&g_exec_tid)))
        sched_yield();
    tgid = atomic_load(&g_tgid);
    for (;;) {
        long r = syscall(SYS_tgkill, tgid, tid, 0);

        if (r < 0 && errno == ESRCH)
            break;
        sched_yield();
    }
    /* immediate fatal fault on the shared mm */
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
    if (g_use_robust)
        syscall(SYS_set_robust_list, &g_rhead, sizeof(g_rhead));
    atomic_store(&g_exec_tid, (int)syscall(SYS_gettid));
    for (volatile unsigned long i = 0; i < 2000000UL; i++)
        __asm__ volatile("" ::: "memory");
    execve("/proc/self/exe", av, ep);
    _exit(123);
}

static int spawn_vm(int (*fn)(void *))
{
    void *st = mmap(NULL, HELPER_STACK, PROT_READ | PROT_WRITE,
                    MAP_PRIVATE | MAP_ANONYMOUS, -1, 0);
    if (st == MAP_FAILED)
        return -1;
    return clone(fn, (char *)st + HELPER_STACK, CLONE_VM | SIGCHLD, NULL);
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
    int fd = open("/dev/null", O_RDONLY);
    int i;
    if (fd < 0)
        return;
    for (i = 0; i < 32000; i++) {
        int d = dup(fd);
        if (d < 0)
            break;
    }
}

static void run_target(void)
{
    pthread_t th;
    struct rlimit rl = { 0, 0 };

    pin(3);
    chdir("/data/local/tmp");
    atomic_store(&g_tgid, (int)getpid());
    setrlimit(RLIMIT_CORE, &rl);
    if (g_use_robust)
        robust_setup();
    if (g_use_mp) {
        g_mp = mmap(NULL, g_mp_len, PROT_NONE,
                    MAP_PRIVATE | MAP_ANONYMOUS, -1, 0);
        if (g_mp == MAP_FAILED)
            _exit(113);
        atomic_store(&g_mp_run, 1);
        if (spawn_vm(mp_fn) < 0)
            _exit(114);
        while (!atomic_load(&g_mp_started))
            sched_yield();
    }
    if (g_fd_inflate) {
        inflate_fds();
        if (spawn_files() < 0)
            _exit(111);
    }
    if (spawn_vm(coredump_fn) < 0)
        _exit(112);
    if (pthread_create(&th, NULL, exec_thread_fn, NULL))
        _exit(115);
    for (;;)
        sched_yield();
}

static int wait_zombie(pid_t pid, siginfo_t *si)
{
    struct timespec pause = { .tv_nsec = 2000000 };
    for (int i = 0; i < 2000; i++) {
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
    const char *mode = "mp";

    if (argv[0] && argv[0][0] == '\0')
        _exit(42);
    if (argc > 1)
        mode = argv[1];
    if (argc > 2)
        iters = atoi(argv[2]);
    if (!strcmp(mode, "mp0")) {
        g_use_mp = 0;
    } else if (!strcmp(mode, "fd0")) {
        g_fd_inflate = 0;
    } else if (!strcmp(mode, "bare")) {
        g_use_mp = 0;
        g_fd_inflate = 0;
    } else if (!strcmp(mode, "rb")) {
        g_use_mp = 0;
        g_fd_inflate = 0;
        g_use_robust = 1;
    } else if (!strcmp(mode, "rbfd")) {
        g_use_mp = 0;
        g_use_robust = 1;
    } else if (!strcmp(mode, "rbmp")) {
        g_use_robust = 1;
    }
    setvbuf(stdout, NULL, _IONBF, 0);

    printf("atest mode=%s iters=%d mp=%d fd=%d rb=%d\n",
           mode, iters, g_use_mp, g_fd_inflate, g_use_robust);
    for (int k = 0; k < iters; k++) {
        siginfo_t si;
        int st = 0;
        int aborts = 0;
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
            aborts += aborted;
            printf("[%d] pid=%d code=%d status=%d comm=%s %s\n",
                   k, T, si.si_code, si.si_status, comm,
                   aborted ? "ABORTED" : "exec-ok");
        }
        waitpid(T, &st, 0);
    }
    return 0;
}
