/*
 * robt - measure the exit_robust_list() delay that exec_mmap() pays.
 *
 * The child registers a 2048-entry robust futex list whose futex words all
 * hold the child's tgid (the pid the execing thread assumes in de_thread),
 * then execs /proc/self/exe.  The new program writes a timestamp to fd 3.
 * The parent compares that against t0 (taken immediately before execve) and
 * checks whether the futex words in the shared memfd were touched.
 */
#define _GNU_SOURCE
#include <stdio.h>
#include <stdlib.h>
#include <stddef.h>
#include <string.h>
#include <unistd.h>
#include <errno.h>
#include <stdint.h>
#include <time.h>
#include <sys/mman.h>
#include <sys/syscall.h>
#include <sys/wait.h>
#include <sys/types.h>

#define ENT 2048
struct rl {
    struct rl *next;
    uint32_t futex;
} __attribute__((aligned(16)));
struct rh {
    struct rl *next;
    long futex_offset;
    struct rl *pending;
};

static uint64_t now_ns(void)
{
    struct timespec ts;
    clock_gettime(CLOCK_MONOTONIC, &ts);
    return (uint64_t)ts.tv_sec * 1000000000ULL + ts.tv_nsec;
}

int main(int argc, char **argv)
{
    int use = 1;
    int fd = memfd_create("rob", 0);
    size_t len = 1 << 20;
    volatile uint64_t *sh;
    int pfd[2];
    struct rl *ent;
    struct rh *head;

    if (argv[0] && argv[0][0] == '\0') {
        uint64_t t = now_ns();
        write(3, &t, sizeof(t));
        _exit(42);
    }
    if (argc > 1 && !strcmp(argv[1], "off"))
        use = 0;
    if (fd < 0 || ftruncate(fd, len))
        return 1;
    sh = mmap(NULL, len, PROT_READ | PROT_WRITE, MAP_SHARED, fd, 0);
    if (sh == MAP_FAILED)
        return 1;
    pipe(pfd);
    ent = (struct rl *)((char *)sh + 4096);
    head = (struct rh *)((char *)sh + 4096 + sizeof(struct rl) * ENT + 64);
    setvbuf(stdout, NULL, _IONBF, 0);

    pid_t p = fork();
    if (p == 0) {
        uint32_t tgid = (uint32_t)getpid();
        int ok;
        dup2(pfd[1], 3);
        close(pfd[0]);
        close(pfd[1]);
        for (int i = 0; i < ENT; i++) {
            ent[i].next = (i + 1 < ENT) ? &ent[i + 1] : (struct rl *)&head->next;
            ent[i].futex = tgid;
        }
        head->next = &ent[0];
        head->futex_offset = (long)offsetof(struct rl, futex);
        head->pending = NULL;
        ok = use ? (int)syscall(SYS_set_robust_list, head, sizeof(*head)) : -100;
        sh[0] = (uint64_t)(ok < 0 ? -errno : 0);
        sh[1] = now_ns();
        {
            char *const av[] = { (char *)"", NULL };
            char *const ep[] = { NULL };
            execve("/proc/self/exe", av, ep);
        }
        _exit(43);
    }
    close(pfd[1]);
    {
        uint64_t t0, t1 = 0;
        ssize_t r;
        int st;
        r = read(pfd[0], &t1, sizeof(t1));
        waitpid(p, &st, 0);
        t0 = sh[1];
        printf("use=%d set_robust_err=%lld read=%zd\n",
               use, (long long)sh[0], r);
        printf("futex[0]=0x%08x futex[last]=0x%08x tgid=%d\n",
               ent[0].futex, ent[ENT - 1].futex, (int)p);
        if (t0 && t1)
            printf("exec_delta_us=%llu\n", (unsigned long long)(t1 - t0) / 1000);
        else
            printf("no timestamps\n");
    }
    return 0;
}
