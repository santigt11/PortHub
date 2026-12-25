#include <time.h>
#include <stdint.h>
int SystemNative_LChflagsCanSetHiddenFlag(void){return 0;}
int CallBack(int(*f)(int,float),int n){int s=0;for(int i=0;i<n;i++)s+=f(i,2.5f);return s;}
