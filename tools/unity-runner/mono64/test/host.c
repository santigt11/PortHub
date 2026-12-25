#include <dlfcn.h>
#include <stdio.h>
#include <stdint.h>
#include <stdlib.h>
typedef struct{float x,y,z;}V3; typedef struct{float m[16];}M4;
static void*L;
#define F(r,n,...) r(*n)(__VA_ARGS__)=(r(*)(__VA_ARGS__))dlsym(L,#n); if(!n){printf("no %s\n",#n);return 1;}
static void*(*newstr)(void*,const char*);static void*(*dom)(void);static char*(*utf8)(void*);static void(*raise_)(void*);static void*(*exc)(void*,const char*,const char*,const char*);static void*(*corlib)(void);
static int Add(int a,int b){return a+b;} static void Scale(V3*v,float f,V3*r){r->x=v->x*f;r->y=v->y*f;r->z=v->z*f;}
static V3 ByValue(V3 v,float f){V3 r={v.x*f,v.y*f,v.z*f};return r;}
static double Many(int a,float b,double c,int64_t d,V3 v,M4 m,void*s,int e,int f,int g,int h,float i,float j,float k,float l,float n,float o,float p){char*u=utf8(s);int q=0;while(u[q])q++;return a+b+c+d+v.x+v.y+v.z+m.m[0]+m.m[15]+q+e+f+g+h+i+j+k+l+n+o+p;}
static void*Str(void*s){char b[64];snprintf(b,64,"%s!",utf8(s));return newstr(dom(),b);}
static void Print(void*s){puts(utf8(s));}
static void Throws(void){raise_(exc(corlib(),"System","InvalidOperationException","from native"));}
__attribute__((visibility("default"))) int CallBack(int(*f)(int,float),int n){int s=0;for(int i=0;i<n;i++)s+=f(i,2.5f);return s;}
#define X __attribute__((visibility("default")))
X int SystemNative_LChflagsCanSetHiddenFlag(void){return 0;}
X int SystemNative_DoubleToString(double d,const char*f,char*b,int n){return snprintf(b,n,f,d);}
X int SystemNative_SNPrintF(char*b,int n,const char*f,double d){return snprintf(b,n,f,d);}
int main(int c,char**v){ setvbuf(stdout,0,_IONBF,0); L=dlopen(v[1],RTLD_NOW|RTLD_GLOBAL); if(!L){puts(dlerror());return 1;}
 F(void,mono_set_dirs,const char*,const char*) F(void,mono_set_assemblies_path,const char*) F(void,mono_config_parse,const char*) F(void*,mono_jit_init_version,const char*,const char*) F(void,mono_add_internal_call,const char*,const void*)
 F(void*,mono_domain_assembly_open,void*,const char*) F(int,mono_jit_exec,void*,void*,int,char**)
 F(void*,mono_string_new,void*,const char*) F(void*,mono_domain_get,void) F(char*,mono_string_to_utf8,void*) F(void,mono_raise_exception,void*) F(void*,mono_exception_from_name_msg,void*,const char*,const char*,const char*) F(void*,mono_get_corlib,void)
 F(void,mono_config_parse_memory,const char*) static char cfg[900]; snprintf(cfg,900,"<configuration><dllmap dll=\"System.Native\" target=\"%s\"/><dllmap dll=\"helper\" target=\"%s\"/><dllmap dll=\"MonoPosixHelper\" target=\"%s\"/></configuration>",v[4],v[4],c>5?v[5]:""); mono_config_parse_memory(cfg);
 newstr=mono_string_new;dom=mono_domain_get;utf8=mono_string_to_utf8;raise_=mono_raise_exception;exc=mono_exception_from_name_msg;corlib=mono_get_corlib;
 mono_set_dirs(v[2],v[2]); mono_set_assemblies_path(v[2]); void*d=mono_jit_init_version("test","v4.0.30319"); if(!d){puts("no domain");return 1;}
 mono_add_internal_call("T::Add",Add);mono_add_internal_call("T::Print",Print);mono_add_internal_call("T::Scale",Scale);mono_add_internal_call("T::ByValue",ByValue);mono_add_internal_call("T::Many",Many);mono_add_internal_call("T::Str",Str);mono_add_internal_call("T::Throws",Throws);
 void*a=mono_domain_assembly_open(d,v[3]); if(!a){puts("no assembly");return 1;} int r=mono_jit_exec(d,a,1,v+3); printf("exit %d\n",r); fflush(0); _Exit(r); }
