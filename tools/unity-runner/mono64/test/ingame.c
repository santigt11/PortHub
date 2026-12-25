// Trial only: runs Test.dll inside the game, 25 s after start, on a thread of its own. See README.md, "Test".
#include <pthread.h>
#include <stdio.h>
#include <unistd.h>
#include <android/log.h>
#include <stdint.h>
#include <string.h>
typedef void* P; typedef struct{float x,y,z;}V3; typedef struct{float m[16];}M4;
extern P mono_domain_get(void),mono_get_root_domain(void),mono_thread_attach(P),mono_string_new(P,const char*),mono_exception_from_name_msg(P,const char*,const char*,const char*),mono_get_corlib(void),mono_domain_assembly_open(P,const char*),mono_assembly_get_image(P),mono_class_from_name(P,const char*,const char*),mono_class_get_method_from_name(P,const char*,int),mono_runtime_invoke(P,P,P*,P*),mono_object_to_string(P,P*);
extern char* mono_string_to_utf8(P); extern void mono_raise_exception(P),mono_add_internal_call(const char*,const void*),mono_thread_detach(P);
#define LOG(...) __android_log_print(ANDROID_LOG_INFO,"selftest",__VA_ARGS__)
static int Add(int a,int b){return a+b;} static void Scale(V3*v,float f,V3*r){r->x=v->x*f;r->y=v->y*f;r->z=v->z*f;}
static V3 ByValue(V3 v,float f){V3 r={v.x*f,v.y*f,v.z*f};return r;}
static double Many(int a,float b,double c,int64_t d,V3 v,M4 m,P s,int e,int f,int g,int h,float i,float j,float k,float l,float n,float o,float p){return a+b+c+d+v.x+v.y+v.z+m.m[0]+m.m[15]+strlen(mono_string_to_utf8(s))+e+f+g+h+i+j+k+l+n+o+p;}
static P Str(P s){char b[64];snprintf(b,64,"%s!",mono_string_to_utf8(s));return mono_string_new(mono_get_root_domain(),b);}
static void Throws(void){mono_raise_exception(mono_exception_from_name_msg(mono_get_corlib(),"System","InvalidOperationException","from native"));}
static void Print(P s){LOG("%s",mono_string_to_utf8(s));}
__attribute__((visibility("default"))) int CallBack(int(*f)(int,float),int n){int s=0;for(int i=0;i<n;i++)s+=f(i,2.5f);return s;}
static char path[700];
static P run(P x){ sleep(25); P d=mono_get_root_domain(); P t=mono_thread_attach(d);
 mono_add_internal_call("T::Add",Add);mono_add_internal_call("T::Scale",Scale);mono_add_internal_call("T::ByValue",ByValue);mono_add_internal_call("T::Many",Many);mono_add_internal_call("T::Str",Str);mono_add_internal_call("T::Throws",Throws);mono_add_internal_call("T::Print",Print);
 P a=mono_domain_assembly_open(d,path); if(!a){LOG("no Test.dll");return 0;} P e=0,m=mono_class_get_method_from_name(mono_class_from_name(mono_assembly_get_image(a),"","T"),"Main",0); mono_runtime_invoke(m,0,0,&e); P e2=0; if(e)LOG("threw %s",mono_string_to_utf8(mono_object_to_string(e,&e2))); LOG("done"); mono_thread_detach(t); return x; }
void selftest(const char* managed){ snprintf(path,sizeof path,"%s/../Test.dll",managed); pthread_t t; pthread_create(&t,0,run,0); }
