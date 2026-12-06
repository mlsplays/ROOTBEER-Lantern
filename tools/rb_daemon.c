/*
 * rb_daemon - uid-0 command daemon for the Rootbeer fallback path.
 *
 * This is ONLY used when the CVE-2026-98260 root shell lands uid 0 but the
 * Magisk bootstrap cannot run (e.g. CapEff=0, no CAP_DAC_OVERRIDE). It does not
 * try to replace Magisk: it just executes /system/bin/sh -c <command> as the
 * uid-0 process that started it, so the app can still run root commands.
 *
 * Transport: AF_UNIX SOCK_STREAM at /data/local/tmp/rootbeer_daemon.sock.
 * Protocol : 4-byte network-order length + command bytes; the daemon writes the
 *            command's stdout+stderr, then "\n__RB_EXIT__:<status>\n" and closes.
 * Auth     : SO_PEERCRED; only uid 0 and uid 2000 (adb shell) are accepted.
 *            The socket is left world-connectable (0666) on purpose so the
 *            daemon does not need CAP_CHOWN/CAP_FOWNER to chgrp it; the peer
 *            credential check is the real access control.
 */
#define _GNU_SOURCE
#include <arpa/inet.h>
#include <errno.h>
#include <fcntl.h>
#include <signal.h>
#include <stdint.h>
#include <stdio.h>
#include <stdlib.h>
#include <string.h>
#include <sys/socket.h>
#include <sys/stat.h>
#include <sys/types.h>
#include <sys/un.h>
#include <sys/wait.h>
#include <unistd.h>

#define DEFAULT_SOCK "/data/local/tmp/rootbeer_daemon.sock"
#define DEFAULT_PID  "/data/local/tmp/rootbeer_daemon.pid"
#define MAX_CMD      (1024u * 1024u)

static int read_full(int fd, void *buf, size_t n)
{
    unsigned char *p = buf;

    while (n) {
        ssize_t r = read(fd, p, n);

        if (r < 0) {
            if (errno == EINTR)
                continue;
            return -1;
        }
        if (r == 0)
            return -1;
        p += r;
        n -= (size_t)r;
    }
    return 0;
}

static int write_full(int fd, const void *buf, size_t n)
{
    const unsigned char *p = buf;

    while (n) {
        ssize_t r = write(fd, p, n);

        if (r < 0) {
            if (errno == EINTR)
                continue;
            return -1;
        }
        p += r;
        n -= (size_t)r;
    }
    return 0;
}

static int peer_allowed(int cfd)
{
    struct ucred cr;
    socklen_t len = sizeof(cr);

    if (getsockopt(cfd, SOL_SOCKET, SO_PEERCRED, &cr, &len) != 0)
        return 0;
    return cr.uid == 0 || cr.uid == 2000;
}

static void handle_conn(int cfd)
{
    uint32_t n = 0;
    char *cmd;
    pid_t p;
    int st = 0, code;
    char trailer[64];
    int tlen;

    /* A handler is forked per connection; give its own command child a
     * normal SIGCHLD so waitpid() below works. */
    signal(SIGCHLD, SIG_DFL);

    if (!peer_allowed(cfd)) {
        static const char msg[] = "rb_daemon: permission denied\n";
        write_full(cfd, msg, sizeof(msg) - 1);
        return;
    }
    if (read_full(cfd, &n, sizeof(n)) != 0)
        return;
    n = ntohl(n);
    if (n == 0 || n > MAX_CMD)
        return;
    cmd = malloc((size_t)n + 1);
    if (!cmd)
        return;
    if (read_full(cfd, cmd, n) != 0) {
        free(cmd);
        return;
    }
    cmd[n] = '\0';

    p = fork();
    if (p < 0) {
        free(cmd);
        return;
    }
    if (p == 0) {
        int devnull = open("/dev/null", O_RDONLY);

        if (devnull >= 0) {
            dup2(devnull, 0);
            if (devnull > 0)
                close(devnull);
        }
        dup2(cfd, 1);
        dup2(cfd, 2);
        execl("/system/bin/sh", "sh", "-c", cmd, (char *)NULL);
        _exit(127);
    }

    waitpid(p, &st, 0);
    if (WIFEXITED(st))
        code = WEXITSTATUS(st);
    else if (WIFSIGNALED(st))
        code = 128 + WTERMSIG(st);
    else
        code = 255;
    tlen = snprintf(trailer, sizeof(trailer), "\n__RB_EXIT__:%d\n", code);
    if (tlen > 0)
        write_full(cfd, trailer, (size_t)tlen);
    free(cmd);
}

static int already_running(const char *path)
{
    int fd;
    struct sockaddr_un a;

    fd = socket(AF_UNIX, SOCK_STREAM, 0);
    if (fd < 0)
        return 0;
    memset(&a, 0, sizeof(a));
    a.sun_family = AF_UNIX;
    strncpy(a.sun_path, path, sizeof(a.sun_path) - 1);
    if (connect(fd, (struct sockaddr *)&a, sizeof(a)) == 0) {
        uint32_t zero = 0;

        write_full(fd, &zero, sizeof(zero));  /* empty frame: handler exits */
        close(fd);
        return 1;
    }
    close(fd);
    return 0;
}

int main(int argc, char **argv)
{
    const char *path = DEFAULT_SOCK;
    int foreground = 0;
    int lfd;
    struct sockaddr_un addr;
    FILE *pf;

    if (argc > 1 && strcmp(argv[1], "--foreground") == 0) {
        foreground = 1;
        if (argc > 2)
            path = argv[2];
    } else if (argc > 1) {
        path = argv[1];
    }

    if (already_running(path))
        return 0;

    if (!foreground) {
        pid_t p = fork();

        if (p < 0)
            return 1;
        if (p > 0)
            return 0;           /* first parent: let session.sh continue */
        setsid();
        p = fork();
        if (p < 0)
            _exit(1);
        if (p > 0)
            _exit(0);           /* session leader exits; grandchild is detached */
        chdir("/");
        {
            int fd = open("/dev/null", O_RDWR);

            if (fd >= 0) {
                dup2(fd, 0);
                dup2(fd, 1);
                dup2(fd, 2);
                if (fd > 2)
                    close(fd);
            }
        }
        signal(SIGHUP, SIG_IGN);
    }

    signal(SIGPIPE, SIG_IGN);
    signal(SIGCHLD, SIG_IGN);   /* auto-reap per-connection handlers */

    lfd = socket(AF_UNIX, SOCK_STREAM, 0);
    if (lfd < 0)
        return 1;
    unlink(path);
    memset(&addr, 0, sizeof(addr));
    addr.sun_family = AF_UNIX;
    strncpy(addr.sun_path, path, sizeof(addr.sun_path) - 1);
    if (bind(lfd, (struct sockaddr *)&addr, sizeof(addr)) != 0) {
        close(lfd);
        return 1;
    }
    chmod(path, 0666);
    if (listen(lfd, 16) != 0) {
        close(lfd);
        return 1;
    }

    pf = fopen(DEFAULT_PID, "w");
    if (pf) {
        fprintf(pf, "%d\n", (int)getpid());
        fclose(pf);
    }

    for (;;) {
        int cfd = accept(lfd, NULL, NULL);
        pid_t h;

        if (cfd < 0) {
            if (errno == EINTR)
                continue;
            break;
        }
        h = fork();
        if (h == 0) {
            close(lfd);
            handle_conn(cfd);
            close(cfd);
            _exit(0);
        }
        if (h > 0) {
            close(cfd);
        } else {
            /* fork failed: handle inline so the request is not lost */
            handle_conn(cfd);
            close(cfd);
        }
    }
    close(lfd);
    return 0;
}
