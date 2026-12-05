#define _GNU_SOURCE
#include <stdio.h>
#include <unistd.h>
#include <sys/syscall.h>
#include <sys/wait.h>

int main(void)
{
    pid_t raw = (pid_t)syscall(SYS_getpid);
    pid_t p;

    printf("main: getpid=%d raw=%d\n", (int)getpid(), (int)raw);
    p = fork();
    if (p == 0) {
        int r = (int)syscall(SYS_getpid);
        dprintf(1, "child: fork_ret=%d getpid=%d raw=%d\n", (int)p, (int)getpid(), r);
        _exit(0);
    }
    waitpid(p, NULL, 0);
    dprintf(1, "parent: fork child=%d getpid=%d raw=%d\n", (int)p, (int)getpid(), (int)syscall(SYS_getpid));
    return 0;
}
