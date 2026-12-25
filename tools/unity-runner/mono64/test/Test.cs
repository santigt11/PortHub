using System; using System.Collections.Generic; using System.Diagnostics; using System.Linq; using System.Runtime.CompilerServices; using System.Runtime.InteropServices; using System.Threading;
public struct V3 { public float x,y,z; public V3(float a,float b,float c){x=a;y=b;z=c;} }
public struct M4 { public float a0,a1,a2,a3,a4,a5,a6,a7,a8,a9,a10,a11,a12,a13,a14,a15; }
public class T {
  [MethodImpl(MethodImplOptions.InternalCall)] static extern void Print(string s);
  [MethodImpl(MethodImplOptions.InternalCall)] static extern int Add(int a,int b);
  [MethodImpl(MethodImplOptions.InternalCall)] static extern void Scale(ref V3 v,float f,out V3 r);
  [MethodImpl(MethodImplOptions.InternalCall)] static extern V3 ByValue(V3 v,float f);
  [MethodImpl(MethodImplOptions.InternalCall)] static extern double Many(int a,float b,double c,long d,V3 v,M4 m,string s,int e,int f,int g,int h,float i,float j,float k,float l,float n,float o,float p);
  [MethodImpl(MethodImplOptions.InternalCall)] static extern string Str(string s);
  [MethodImpl(MethodImplOptions.InternalCall)] static extern void Throws();
  [DllImport("libc")] static extern int getpid();
  delegate int CB(int x,float y); [DllImport("helper")] static extern int CallBack(CB f,int n);
  static int bad; static void Ok(string n,bool b,object got=null){ if(!b) bad++; Print((b?"ok   ":"FAIL ")+n+(got!=null?" "+got:"")); }
  static float Shape(object o){ return o is V3 ? ((V3)o).y : -1; }
  class Node{ public Node next; public byte[] d=new byte[100]; } static int fin; class F{ ~F(){ Interlocked.Increment(ref fin);} }
  static IEnumerable<int> Co(int n){ for(int i=0;i<n;i++) yield return i*i; }
  public static int Main(){
    Print("Mono "+Environment.Version+" pointer "+IntPtr.Size*8+" bit");
    Ok("icall",Add(2,40)==42); var v=new V3(1,2,3); V3 r; Scale(ref v,2,out r); Ok("struct by ref",r.x==2&&r.y==4&&r.z==6);
    r=ByValue(v,3); Ok("struct by value and returned",r.x==3&&r.y==6&&r.z==9,r.x+","+r.y+","+r.z);
    var m=new M4{a0=1,a15=2}; double q=Many(1,2,3,4,v,m,"abc",5,6,7,8,1,2,3,4,5,6,7); Ok("many arguments",q==1+2+3+4+6+3+3+26+28,q);
    Ok("string",Str("Übel")=="Übel!"); try{Throws();Ok("native exception",false);}catch(InvalidOperationException e){Ok("native exception",e.Message=="from native",e.Message);}
    Ok("P/Invoke",getpid()>0); int sum=0; Ok("callback",CallBack((a,b)=>{sum+=a+(int)b;return a;},10)==45&&sum==65,sum);
    string nr="no"; try{ Node n=null; n.next=null; }catch(NullReferenceException){nr="caught";} Ok("null reference",nr=="caught");
    int nn=0; var et=Enumerable.Range(0,4).Select(q0=>new Thread(()=>{ for(int k=0;k<2000;k++){ try{ Node n=null; n.d[0]=1; }catch(NullReferenceException){Interlocked.Increment(ref nn);} try{ var q9=new int[2]; q9[k+5]=1; }catch(Exception){} } })).ToList(); et.ForEach(x=>x.Start()); et.ForEach(x=>x.Join()); Ok("8000 null references on 4 threads",nn==8000,nn);
    string cast="no"; try{ object o="x"; var z=(Node)o; }catch(InvalidCastException){cast="caught";} Ok("bad cast",cast=="caught"); string ix="no"; try{ var z=new int[2]; z[sum]=1; }catch(IndexOutOfRangeException){ix="caught";} Ok("index out of range",ix=="caught");
    string deep="no"; try{ Deep(0); }catch(StackOverflowException){deep="caught";}catch(InsufficientExecutionStackException){deep="refused";} Ok("deep recursion",deep!="no",deep); string st=""; try{ Node n=null; n.next=null; }catch(Exception e){st=e.StackTrace;} Ok("stack trace",st.Contains("T.Main"));
    string so="no"; try{ int z=0; Print(""+1/z);}catch(DivideByZeroException){so="caught";} Ok("divide by zero",so=="caught");
    Ok("LINQ, iterators",Co(10).Where(x=>x%2==0).Select(x=>x+1L).Sum()==125); Ok("reflection",(int)typeof(T).GetMethod("Add",(System.Reflection.BindingFlags)40).Invoke(null,new object[]{3,4})==7);
    Ok("generic virtual",Shape(v)==2); int c=0; var ts=Enumerable.Range(0,8).Select(i=>new Thread(()=>{ for(int k=0;k<20000;k++){ Interlocked.Increment(ref c); var o=new Node(); } })).ToList(); ts.ForEach(t=>t.Start()); ts.ForEach(t=>t.Join()); Ok("8 threads allocating",c==160000,c);
    string zip="no"; try{ zip=Zip(); }catch(Exception e){zip=e.GetType().Name+" "+e.Message;} Ok("GZipStream",zip=="same",zip);
    for(int i=0;i<1000;i++) new F(); GC.Collect(); GC.WaitForPendingFinalizers(); Ok("finalizers",fin>900,fin);
    var d=new Dictionary<string,int>(); Bench("numbers",()=>{ double s=0; for(int i=1;i<20000000;i++) s+=Math.Sqrt(i)*1.5; return s;});
    Bench("vectors",()=>{ var a=new V3(0,0,0); for(int i=0;i<20000000;i++) a=Mul(Plus(a,new V3(1,2,3)),0.99f); return a.x;});
    Bench("virtual calls and lists",()=>{ var l=new List<IComparable>(); for(int i=0;i<1000;i++) l.Add(i); long s=0; for(int j=0;j<5000;j++) for(int i=0;i<l.Count;i++) s+=l[i].CompareTo(l[0]); return s;});
    Bench("dictionary, strings",()=>{ for(int i=0;i<400000;i++){ var k="k"+(i%5000); int o; d.TryGetValue(k,out o); d[k]=o+1;} return d.Count;});
    Bench("allocation",()=>{ Node h=null; for(int i=0;i<3000000;i++){ var n=new Node(); if(i%100==0){n.next=h;h=n;} if(i%300000==0)h=null;} return 0;});
    Bench("engine calls",()=>{ int s=0; for(int i=0;i<20000000;i++) s=Add(s,1); return s;});
    Print(bad==0?"ALL OK":bad+" FAILED"); return bad; }
  static string Zip(){ var a=new byte[300000]; for(int i=0;i<a.Length;i++) a[i]=(byte)(i*i>>7); var m=new System.IO.MemoryStream();
    using(var g=new System.IO.Compression.GZipStream(m,System.IO.Compression.CompressionMode.Compress,true)) g.Write(a,0,a.Length); if(m.Length>=a.Length) return "not smaller"; m.Position=0;
    var b=new System.IO.MemoryStream(); using(var g=new System.IO.Compression.GZipStream(m,System.IO.Compression.CompressionMode.Decompress)) g.CopyTo(b); return b.ToArray().SequenceEqual(a)?"same":"different"; }
  static int Deep(int n){ System.Runtime.CompilerServices.RuntimeHelpers.EnsureSufficientExecutionStack(); return Deep(n+1)+1; }
  static V3 Plus(V3 a,V3 b){return new V3(a.x+b.x,a.y+b.y,a.z+b.z);} static V3 Mul(V3 a,float f){return new V3(a.x*f,a.y*f,a.z*f);}
  static void Bench(string n,Func<double> f){ long best=long.MaxValue; for(int i=0;i<3;i++){ var w=Stopwatch.StartNew(); f(); best=Math.Min(best,w.ElapsedMilliseconds);} Print("time "+n+": "+best+" ms"); }
}
