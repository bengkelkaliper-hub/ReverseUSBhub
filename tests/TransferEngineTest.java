package com.usbdata.probe;
import java.io.*;
import java.util.*;
import java.util.concurrent.*;
class TransferEngineTest{
 static void check(boolean b,String s){if(!b)throw new AssertionError(s);}
 static final TransferEngine.Monitor MON=new TransferEngine.Monitor(){public void log(String s){}public void progress(String s,long d,long t,long start){}public void check(){}};
 static class Link implements TransferEngine.Wire{
  final InputStream in;final OutputStream out;boolean corrupt;int depth=4;
  public int window(){return depth;}
  Link(InputStream i,OutputStream o){in=i;out=o;}
  public void send(byte[] b)throws IOException{if(corrupt&&b.length==TransferEngine.FRAME){b=b.clone();b[0]^=1;corrupt=false;}out.write(b);out.flush();}
  public void recv(byte[] b)throws IOException{TransferEngine.readExactly(in,b,b.length);}
 }
 static void run(boolean corrupt,boolean reverse,boolean hyper)throws Exception{
  PipedInputStream ai=new PipedInputStream(262144),bi=new PipedInputStream(262144);
  PipedOutputStream ao=new PipedOutputStream(bi),bo=new PipedOutputStream(ai);
  Link a=new Link(ai,ao),b=new Link(bi,bo);
  Link sender=reverse?b:a,receiver=reverse?a:b;sender.corrupt=corrupt;if(hyper)a.depth=32;
  byte[][] input={new byte[0],new byte[1],new byte[16383],new byte[16384],new byte[250017],new byte[16383*32+1],new byte[16383*70+17]};
  Random r=new Random(42);for(byte[] bytes:input)r.nextBytes(bytes);
  Map<String,byte[]> stored=new HashMap<>();int[] aborted={0};
  TransferEngine.Storage src=new TransferEngine.Storage(){
   public int count(){return input.length;}
   public TransferEngine.Source open(int i){return new TransferEngine.Source(){public String name(){return "file"+i+".bin";}public long length(){return input[i].length;}public InputStream stream(){return new ByteArrayInputStream(input[i]);}public void close(){}};}
   public TransferEngine.Target create(String n,long s)throws IOException{throw new IOException("unexpected");}
  };
  TransferEngine.Storage dst=new TransferEngine.Storage(){
   public int count(){return 0;}public TransferEngine.Source open(int i)throws IOException{throw new IOException("unexpected");}
   public TransferEngine.Target create(String n,long s){return new TransferEngine.Target(){final ByteArrayOutputStream o=new ByteArrayOutputStream();public OutputStream stream(){return o;}public void close(){}public void commit(){stored.put(n,o.toByteArray());}public void abort(){aborted[0]++;}};}
  };
  ExecutorService ex=Executors.newFixedThreadPool(2);
  Future<?> f=ex.submit(()->{try{int m=TransferEngine.negotiate(sender,!reverse,TransferEngine.SEND);TransferEngine.files(sender,m,src,MON);}catch(IOException e){throw new UncheckedIOException(e);}finally{try{sender.out.close();}catch(IOException ignored){}}});
  Future<?> g=ex.submit(()->{try{int m=TransferEngine.negotiate(receiver,reverse,TransferEngine.RECEIVE);TransferEngine.files(receiver,m,dst,MON);}catch(IOException e){throw new UncheckedIOException(e);}finally{try{receiver.out.close();}catch(IOException ignored){}}});
  boolean fail=false;try{f.get(10,TimeUnit.SECONDS);}catch(ExecutionException e){fail=true;}try{g.get(10,TimeUnit.SECONDS);}catch(ExecutionException e){fail=true;}finally{ex.shutdownNow();ai.close();bi.close();}
  if(corrupt){check(fail&&aborted[0]==1&&!stored.containsKey("file1.bin"),"corruption/cleanup");}
  else{check(!fail&&stored.size()==input.length,"batch");for(int i=0;i<input.length;i++)check(Arrays.equals(stored.get("file"+i+".bin"),input[i]),"content "+i);}
 }
 public static void main(String[] args)throws Exception{
  run(false,false,false);run(false,true,false);run(true,false,false);run(false,false,true);run(false,true,true);run(true,false,true);run(true,true,true);
  long size=9L*1024*1024*1024;check(TransferEngine.parse(TransferEngine.metadata(0,"large.apks",size),0).size==size,"64-bit size");
  try{TransferEngine.metadata(0,"../bad",0);throw new AssertionError("path accepted");}catch(IOException expected){}
  try{TransferEngine.metadata(0,"bad",-1);throw new AssertionError("unknown size accepted");}catch(IOException expected){}
  System.out.println("PASS: Stable/HyperTurbo asymmetric windows, multi-window pipeline, bidirectional roles, multi-file, zero-byte, frame boundaries, digest corruption cleanup, 64-bit metadata, unsafe name/size rejection");
 }
}
