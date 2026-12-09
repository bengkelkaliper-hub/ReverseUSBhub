package com.usbdata.probe;
import java.io.*;
import java.net.*;
import java.nio.file.*;
import java.util.*;
import java.util.concurrent.*;

class WirelessWireTest {
 static void check(boolean ok,String message){if(!ok)throw new AssertionError(message);}
 static final byte[][] DATA={new byte[0],new byte[16384],new byte[ResumeEngine.CHUNK+17]};
 static final Map<String,byte[]> SAVED=new HashMap<>();
 static final ResumeEngine.Monitor MON=new ResumeEngine.Monitor(){
  public void log(String s){}public void check(){}public void progress(String n,long d,long t,long started){}
  public void row(int i,String n,long d,long t,double r,String s){}
 };
 static final TransferEngine.Storage SRC=new TransferEngine.Storage(){
  public int count(){return DATA.length;}
  public TransferEngine.Source open(int i){return new TransferEngine.Source(){
   public String name(){return "wifi-"+i+".bin";}public long length(){return DATA[i].length;}
   public InputStream stream(){return new ByteArrayInputStream(DATA[i]);}public void close(){}
  };}
  public TransferEngine.Target create(String n,long s)throws IOException{throw new IOException("Unexpected");}
 };
 static final TransferEngine.Storage DST=new TransferEngine.Storage(){
  public int count(){return 0;}public TransferEngine.Source open(int i)throws IOException{throw new IOException("Unexpected");}
  public TransferEngine.Target create(String n,long s){return new TransferEngine.Target(){
   final ByteArrayOutputStream o=new ByteArrayOutputStream();
   public OutputStream stream(){return o;}public void close(){}
   public void commit(){SAVED.put(n,o.toByteArray());}public void abort(){}
  };}
 };
 static void run(boolean wrongToken)throws Exception{
  String token=WirelessWire.token();
  String clientToken=wrongToken?WirelessWire.token():token;
  ExecutorService pool=Executors.newSingleThreadExecutor();
  try(ServerSocket listener=new ServerSocket(0,1,InetAddress.getLoopbackAddress())){
   listener.setSoTimeout(15000);
   File root=Files.createTempDirectory("sharec-wifi").toFile();
   Future<Boolean> server=pool.submit(()->{
    try(Socket peer=listener.accept()){
     WirelessWire w=WirelessWire.connect(peer,token,false);
     TransferEngine.negotiate(w,false,TransferEngine.RECEIVE);
     ResumeEngine.receive(w,DST,root,MON);return true;
    }catch(IOException e){if(!wrongToken)throw e;return false;}
   });
   boolean clientOK=false;
   try(Socket client=new Socket(InetAddress.getLoopbackAddress(),listener.getLocalPort())){
    WirelessWire w=WirelessWire.connect(client,clientToken,true);
    TransferEngine.negotiate(w,true,TransferEngine.SEND);
    ResumeEngine.send(w,SRC,UUID.randomUUID(),MON);clientOK=true;
   }catch(IOException e){if(!wrongToken)throw e;}
   check(clientOK!=wrongToken,"client pairing result");
   check(server.get(60,TimeUnit.SECONDS)!=wrongToken,"server pairing result");
   if(!wrongToken)for(int i=0;i<DATA.length;i++)check(Arrays.equals(DATA[i],SAVED.get("wifi-"+i+".bin")),"file content "+i);
  }finally{pool.shutdownNow();}
 }
 public static void main(String[] args)throws Exception{
  Random r=new Random(123);for(byte[] b:DATA)r.nextBytes(b);
  check(WirelessWire.localAddress("192.168.43.1").isSiteLocalAddress(),"private address");
  for(String ip:new String[]{"8.8.8.8","localhost","127.0.0.1","192.168.1.999"})try{WirelessWire.localAddress(ip);throw new AssertionError("Accepted "+ip);}catch(IOException expected){}
  run(false);run(true);
  System.out.println("PASS: authenticated encrypted TCP, multi-file and chunk boundaries, private IP validation, wrong pairing token rejected");
 }
}
