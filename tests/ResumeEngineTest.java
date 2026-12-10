package com.usbdata.probe;
import java.io.*;
import java.nio.file.*;
import java.util.*;
import java.util.concurrent.*;
class ResumeEngineTest{
 static void check(boolean b,String s){if(!b)throw new AssertionError(s);}
 static final byte[][] DATA={new byte[70000],new byte[ResumeEngine.CHUNK*2+19],new byte[16000]};
 static final UUID ID=UUID.randomUUID();
 static class Link implements TransferEngine.Wire{
  final InputStream in;final OutputStream out;long payload;int depth,chunk=ResumeEngine.CHUNK;
  public int checkpointBytes(){return chunk;}
  Link(InputStream i,OutputStream o,int d){in=i;out=o;depth=d;}
  public int window(){return depth;}
  public void send(byte[] b)throws IOException{if(b.length==TransferEngine.FRAME)payload+=b.length;out.write(b);out.flush();}
  public void recv(byte[] b)throws IOException{TransferEngine.readExactly(in,b,b.length);}
 }
 static final Map<String,byte[]> published=new HashMap<>();static final Map<String,Integer> commits=new HashMap<>();
 static final TransferEngine.Storage SOURCE=new TransferEngine.Storage(){
  public int count(){return DATA.length;}
  public TransferEngine.Source open(int i){return new TransferEngine.Source(){
   public String name(){return "f"+i+".bin";}public long length(){return DATA[i].length;}public InputStream stream(){return new ByteArrayInputStream(DATA[i]);}public void close(){}
  };}
  public TransferEngine.Target create(String n,long s)throws IOException{throw new IOException("Unexpected");}
 };
 static final TransferEngine.Storage DEST=new TransferEngine.Storage(){
  public int count(){return 0;}public TransferEngine.Source open(int i)throws IOException{throw new IOException("Unexpected");}
  public TransferEngine.Target create(String n,long s){return new TransferEngine.Target(){
   final ByteArrayOutputStream out=new ByteArrayOutputStream();
   public OutputStream stream(){return out;}public void close(){}
   public void commit(){published.put(n,out.toByteArray());commits.merge(n,1,Integer::sum);}
   public String locator(){return "content://test.received/"+n;}
   public void abort(){}
  };}
 };
 static class Observer implements ResumeEngine.Monitor{
  boolean fail,disconnect,paused,remove;long resumed=-1;int phase;
  Observer(int p){phase=p;}
  public void check()throws IOException{if(fail)throw new IOException("simulated disconnect");}
  public void log(String s){}public void progress(String n,long d,long t,long s){}
  public long action(int i){if(i==2&&paused)return ResumeEngine.PAUSE;if(i==2&&remove)return ResumeEngine.REMOVE;return ResumeEngine.GO;}
  public void row(int i,String n,long d,long t,double rate,String state){
   if(i==1&&state.equals("Melanjutkan"))resumed=d;
   if(disconnect&&i==1&&d==ResumeEngine.CHUNK&&state.equals("Mengirim"))fail=true;
  }
 }
 static long run(File root,Observer sender,boolean reverse,boolean expectFailure)throws Exception{
  PipedInputStream ai=new PipedInputStream(524288),bi=new PipedInputStream(524288);PipedOutputStream ao=new PipedOutputStream(bi),bo=new PipedOutputStream(ai);
  Link a=new Link(ai,ao,reverse?4:32),b=new Link(bi,bo,reverse?32:4);if(sender.phase==2){a.chunk=ResumeEngine.FAST_CHUNK;b.chunk=ResumeEngine.FAST_CHUNK;}
  ExecutorService ex=Executors.newFixedThreadPool(2);
  Future<?> sf=ex.submit(()->{try{TransferEngine.negotiate(a,!reverse,TransferEngine.SEND);ResumeEngine.send(a,SOURCE,ID,sender);}catch(IOException e){throw new UncheckedIOException(e);}finally{try{ao.close();}catch(IOException ignored){}}});
  Future<?> rf=ex.submit(()->{try{TransferEngine.negotiate(b,reverse,TransferEngine.RECEIVE);ResumeEngine.receive(b,DEST,root,new Observer(0));}catch(IOException e){throw new UncheckedIOException(e);}finally{try{bo.close();}catch(IOException ignored){}}});
  boolean failed=false;try{sf.get(45,TimeUnit.SECONDS);}catch(ExecutionException e){failed=true;if(!expectFailure)throw e;}
  try{rf.get(45,TimeUnit.SECONDS);}catch(ExecutionException e){failed=true;if(!expectFailure)throw e;}finally{ex.shutdownNow();ai.close();bi.close();}
  check(failed==expectFailure,"unexpected session status");return a.payload;
 }
 public static void main(String[] args)throws Exception{
  Random r=new Random(3);for(byte[] d:DATA)r.nextBytes(d);
  File root=Files.createTempDirectory("sharec-resume").toFile();
  Observer one=new Observer(1);one.disconnect=true;run(root,one,false,true);
  check(commits.get("f0.bin")==1&&!published.containsKey("f1.bin"),"first file completed, second incomplete");
  ResumeEngine.Entry e=new ResumeEngine.Entry(root,ID,1,"f1.bin",DATA[1].length);check(e.offset==ResumeEngine.CHUNK,"checkpoint");
  // Extra unacknowledged bytes must be truncated at resume.
  try(FileOutputStream out=new FileOutputStream(e.part,true)){out.write(new byte[123]);}
  Observer two=new Observer(2);two.paused=true;long bytes=run(root,two,true,false);
  check(two.resumed==ResumeEngine.CHUNK,"resume offset");
  check(bytes==ResumeEngine.CHUNK+TransferEngine.FRAME,"only missing frames transmitted: "+bytes);
  check(commits.get("f0.bin")==1&&commits.get("f1.bin")==1&&!published.containsKey("f2.bin"),"skip completed and paused");
  check(Arrays.equals(DATA[1],published.get("f1.bin")),"resumed data");
  Observer three=new Observer(3);run(root,three,false,false);
  check(commits.get("f2.bin")==1&&Arrays.equals(DATA[2],published.get("f2.bin")),"resume paused third");
  check(new ResumeEngine.Entry(root,ID,1,"f1.bin",DATA[1].length).locator.equals("content://test.received/f1.bin"),"published locator retained in receipt");
  Observer four=new Observer(4);four.remove=true;check(run(root,four,false,false)==0,"completed files no payload");
  check(commits.values().stream().allMatch(x->x==1),"no duplicate publication");
  // Fresh root verifies removal of a not-yet-transferred file.
  File empty=Files.createTempDirectory("sharec-remove").toFile();published.clear();commits.clear();Observer five=new Observer(5);five.remove=true;run(empty,five,true,false);
  check(!published.containsKey("f2.bin")&&!new File(new File(empty,ID.toString()),"2.part").exists(),"remove cleanup");
  System.out.println("PASS: interrupted session, checkpoint resume across 4/16 MiB modes, tail truncation, completed skip, pause, resume, remove, reversed roles, exact bytes");
 }
}
