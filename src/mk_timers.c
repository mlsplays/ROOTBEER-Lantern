#define _GNU_SOURCE
#include <stdio.h>
#include <string.h>
#include <time.h>
#include <sched.h>
int main(void){cpu_set_t s;CPU_ZERO(&s);CPU_SET(2,&s);sched_setaffinity(0,sizeof(s),&s);
 struct sigevent ev; for(int i=0;i<64;i++){timer_t t;memset(&ev,0,sizeof(ev));ev.sigev_notify=SIGEV_NONE;if(timer_create(CLOCK_MONOTONIC,&ev,&t)){perror("timer_create");return 1;}}
 printf("made 64\n"); return 0;}
