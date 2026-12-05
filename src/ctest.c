/*
 * ctest - validate the 5.10 exec abort path used by the exploit.
 *
 * A non-leader thread execs this binary.  After de_thread() has exchanged
 * its tid (detected from another CPU with tgkill(...,0) == ESRCH) a
 * CLONE_VM helper crashes, so do_coredump() sets ->core_state on the shared
 * old mm and zaps the exec thread.  exec_mmap() then refuses the exec with
 * -EINTR, after de_thread, which is exactly the state the bug needs.
 *
 * No CLOCK_THREAD_CPUTIME_ID timers are created here, so the zombie can be
 * reaped safely.  Success is visible through /proc/<pid>/comm: "yexec"
 * means the exec died at exec_mmap, the binary name means it went through.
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
#include <time.h>
#include <pthread.h>
#include <sys/mman.h>
#include <sys/resource.h>
#include <sys/syscall.h>
#include <sys/wait.h>
#include <sys/prctl.h>

#define HELPER_STACK (1 << 20)
#define CPU_EXEC 2
#define CPU_KILL 0

static _Atomic int g_exec_tid;
static _Atomic int g_tgid;
static int g_fd_inflate = 1;
static int g_use_core = 1;

static void pin(int cpu)
{
    cpu_set_t s;
    CPU_ZERO(&s);
    CPU_SET(cpu, &s);
    sched_setaffinity(0, sizeof(s), &s);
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
    pin(CPU_KILL);
    while (!(tid = atomic_load(&g_exec_tid)))
        sched_yield();
    tgid = atomic_load(&g_tgid);
    for (;;) {
        long r = syscall(SYS_tgkill, tgid, tid, 0);
        if (r < 0 && errno == ESRCH)
            break;
        sched_yield();
    }
    {
        int f = open("/data/local/tmp/ctest_mark", O_CREAT | O_WRONLY | O_APPEND, 0644);
        if (f >= 0) {
            (void)write(f, "E\n", 2);
            close(f);
        }
    }
    /* real fault, default action is a core dump on the shared mm */
    *(volatile int *)0 = 1;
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
    if (g_use_core)
        setrlimit(RLIMIT_CORE, &rl);
    if (g_fd_inflate) {
        inflate_fds();
        if (spawn_files() < 0)
            _exit(111);
    }
    if (spawn_vm(coredump_fn) < 0)
        _exit(112);
    if (pthread_create(&th, NULL, exec_thread_fn, NULL))
        _exit(114);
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
    snprintf(path, sizeof(path), "/proc/%d/comm", (int)pid);
    int fd = open(path, O_RDONLY);
    if (fd < 0)
        return -1;
    ssize_t r = read(fd, buf, n - 1);
    close(fd);
    if (r < 0)
        return -1;
    buf[r] = 0;
    buf[strcspn(buf, "\n")] = 0;
    return 0;
}

#define NREADERS 8
static pid_t spawn_reader(pid_t target, int cpu)
{
    pid_t r = fork();
    if (r == 0) {
        char path[64];
        char b[256];
        pin(cpu);
        snprintf(path, sizeof(path), "/proc/%d/io", (int)target);
        for (;;) {
            int fd = open(path, O_RDONLY);
            if (fd >= 0) {
                (void)lseek(fd, 0, SEEK_SET);
                (void)read(fd, b, sizeof(b));
                close(fd);
            }
        }
        _exit(0);
    }
    return r;
}


int main(int argc, char **argv)
{
    int iters = 10;
    const char *mode = "fd";
    int nreaders = 0;

    if (argv[0] && argv[0][0] == '\0')
        _exit(42);
    if (argc > 1)
        mode = argv[1];
    if (argc > 2)
        iters = atoi(argv[2]);
    if (!strcmp(mode, "nofd")) {
        g_fd_inflate = 0;
    } else if (!strcmp(mode, "nocore")) {
        g_use_core = 0;
    } else if (!strcmp(mode, "rd")) {
        nreaders = NREADERS;
    } else if (!strcmp(mode, "rd0")) {
        nreaders = NREADERS;
        g_fd_inflate = 0;
    }
    setvbuf(stdout, NULL, _IONBF, 0);

    printf("ctest mode=%s iters=%d readers=%d fd=%d\n", mode, iters, nreaders, g_fd_inflate);
    for (int k = 0; k < iters; k++) {
        siginfo_t si;
        int st = 0;
        pid_t rd[NREADERS];
        pid_t T = fork();
        if (T < 0)
            return 1;
        if (T == 0) {
            run_target();
            _exit(115);
        }
        for (int i = 0; i < nreaders; i++)
            rd[i] = spawn_reader(T, (i % 2) ? 1 : 3);
        if (wait_zombie(T, &si)) {
            printf("[%d] no zombie\n", k);
            kill(T, SIGKILL);
            waitpid(T, NULL, 0);
        } else {
            char comm[64] = "?";
            read_comm(T, comm, sizeof(comm));
            int aborted = !strcmp(comm, "yexec");
            printf("[%d] pid=%d code=%d status=%d comm=%s %s\n",
                   k, T, si.si_code, si.si_status, comm,
                   aborted ? "ABORTED" : "exec-ok");
            waitpid(T, &st, 0);
        }
        for (int i = 0; i < nreaders; i++) {
            if (rd[i] > 0) {
                kill(rd[i], SIGKILL);
                waitpid(rd[i], NULL, 0);
            }
        }
    }
    return 0;
}
