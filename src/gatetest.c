#define _GNU_SOURCE
#include <stdio.h>
#include <stdlib.h>
#include <string.h>
#include <unistd.h>
#include <errno.h>
#include <time.h>
#include <sys/mman.h>
#include <sys/syscall.h>
#include <sys/wait.h>

#define PAGE 4096UL
static void *g_base;
static size_t g_len;
static long now_ms(void){struct timespec ts;clock_gettime(CLOCK_MONOTONIC,&ts);return (long)ts.tv_sec*1000+ts.tv_nsec/1000000;}
static long now_us(void){struct timespec ts;clock_gettime(CLOCK_MONOTONIC,&ts);return (long)ts.tv_sec*1000000+ts.tv_nsec/1000;}

static void touch(void *p, size_t n){
    volatile char *c=p;
    for(size_t i=0;i<n;i+=PAGE) c[i]=1;
}

static int make_anon(long mb){
    size_t n=(size_t)mb<<20;
    void *p=mmap(NULL,n,PROT_READ|PROT_WRITE,MAP_PRIVATE|MAP_ANONYMOUS,-1,0);
    if(p==MAP_FAILED) return -1;
    touch(p,n);
    g_base=p; g_len=n; return 0;
}

static int make_vmas(long count){
    size_t n=(size_t)count*PAGE;
    int fd=(int)syscall(SYS_memfd_create,"vma-page",1);
    if(fd<0||ftruncate(fd,PAGE)) return -1;
    void *base=mmap(NULL,n,PROT_NONE,MAP_PRIVATE|MAP_ANONYMOUS,-1,0);
    if(base==MAP_FAILED) return -1;
    for(long i=0;i<count;i++){
        void *want=(char*)base+i*PAGE;
        if(mmap(want,PAGE,PROT_READ,MAP_SHARED|MAP_FIXED,fd,0)!=want) return -1;
    }
    close(fd);
    g_base=base; g_len=n; return 0;
}

int main(int argc,char**argv){
    setvbuf(stdout,NULL,_IONBF,0);
    if(argc<2) return 1;
    if(!strcmp(argv[1],"anon")){
        long mb=atol(argv[2]);
        if(make_anon(mb)){perror("anon");return 1;}
    } else if(!strcmp(argv[1],"vma")){
        long c=atol(argv[2]);
        if(make_vmas(c)){perror("vma");return 1;}
    } else if(!strcmp(argv[1],"both")){
        long mb=atol(argv[2]), c=atol(argv[3]);
        if(make_anon(mb)){perror("anon");return 1;}
        /* add many vmas on top using a second region */
        if(make_vmas(c)){perror("vma");return 1;}
    } else return 1;
    printf("range=%p len=%zu (%zu MB)\n", g_base, g_len, g_len>>20);

    long t0=now_us();
    int r=mprotect(g_base,g_len,PROT_NONE);
    long t1=now_us();
    printf("mprotect(PROT_NONE)=%d dt_us=%ld\n", r, t1-t0);
    mprotect(g_base,g_len,PROT_READ|PROT_WRITE);

    t0=now_us();
    pid_t p=fork();
    t1=now_us();
    if(p==0) _exit(0);
    printf("fork dt_us=%ld pid=%d\n", t1-t0, p);
    int st; waitpid(p,&st,0);

    /* measure fork while a child is kept alive to stress */
    return 0;
}
