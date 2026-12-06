#include <stdio.h>
#include <stdlib.h>
extern "C" {
char* itoa(int v,char*s,int r){ if(r==10) sprintf(s,"%d",v); else if(r==16) sprintf(s,"%x",v); else sprintf(s,"%o",v); return s;}
char* ltoa(long v,char*s,int r){ if(r==10) sprintf(s,"%ld",v); else sprintf(s,"%lx",v); return s;}
char* utoa(unsigned v,char*s,int r){ if(r==10) sprintf(s,"%u",v); else sprintf(s,"%x",v); return s;}
char* ultoa(unsigned long v,char*s,int r){ if(r==10) sprintf(s,"%lu",v); else sprintf(s,"%lx",v); return s;}
char* dtostrf(double v,signed char w,unsigned char p,char*s){ sprintf(s,"%*.*f",w,p,v); return s;}
}
