package com.usbdata.probe;
import java.io.*;
import java.nio.*;
import java.nio.file.*;
import java.security.*;
import java.util.*;

final class ResumeEngine {
 static final int CHUNK=TransferEngine.FRAME*256, FAST_CHUNK=CHUNK*4;
 static int checkpoint(TransferEngine.Wire w)throws IOException{int n=w.checkpointBytes();if(n!=CHUNK&&n!=FAST_CHUNK)throw new IOException("Invalid checkpoint mode");return n;}
 static final int BATCH=30, MANIFEST=31, OFFER=32, OFFSET=33, ACTION=34, CHECKPOINT=35, ACK=36, FINAL=37, FINISHED=38, END=39;
 static final long GO=0, PAUSE=1, REMOVE=2;
 interface Monitor extends TransferEngine.Monitor {
  default long action(int i){return GO;}
  void row(int i,String name,long done,long total,double rate,String state);
  default void published(int i,String name,String locator){}
 }
 static byte[] msg(int op,int i,long n,byte[] d){return TransferEngine.control(op,i,n,d);}
 static ByteBuffer read(TransferEngine.Wire w,int op,int i)throws IOException{return TransferEngine.decode(TransferEngine.receive(w),op,i);}
 static long val(TransferEngine.Wire w,int op,int i)throws IOException{return read(w,op,i).getLong();}
 static byte[] hash(ByteBuffer b){byte[] d=new byte[32];b.get(d);return d;}
 static byte[] uuid(UUID id){return ByteBuffer.allocate(32).putLong(id.getMostSignificantBits()).putLong(id.getLeastSignificantBits()).array();}
 static UUID uuid(byte[] a){ByteBuffer b=ByteBuffer.wrap(a);return new UUID(b.getLong(),b.getLong());}
 static byte[] prefix(InputStream in,long n,MessageDigest full,Monitor m)throws IOException{
  MessageDigest d=TransferEngine.sha();byte[] b=new byte[256*1024];
  while(n>0){m.check();int k=(int)Math.min(n,b.length);TransferEngine.readExactly(in,b,k);d.update(b,0,k);full.update(b,0,k);n-=k;}
  return d.digest();
 }
 static final class Limit extends InputStream{
  final InputStream in;long left;Limit(InputStream in,long n){this.in=in;left=n;}
  public int read()throws IOException{if(left==0)return -1;int x=in.read();if(x>=0)left--;return x;}
  public int read(byte[] b,int off,int n)throws IOException{if(left==0)return -1;int k=in.read(b,off,(int)Math.min(n,left));if(k>0)left-=k;return k;}
 }
 static final class Entry{
  final File part,journal;final String name;final long total;
  long offset;boolean complete;byte[] finalHash;String locator="";
  Entry(File root,UUID id,int i,String name,long total)throws IOException{
   this.name=name;this.total=total;
   File dir=new File(root,id.toString());if(!dir.isDirectory()&&!dir.mkdirs())throw new IOException("Cannot create checkpoint");
   part=new File(dir,i+".part");journal=new File(dir,i+".state");
   if(journal.exists()){
    try(DataInputStream in=new DataInputStream(new FileInputStream(journal))){
     if(!name.equals(in.readUTF())||total!=in.readLong())throw new IOException("Resume metadata changed");
     offset=in.readLong();complete=in.readBoolean();finalHash=new byte[32];in.readFully(finalHash);try{locator=in.readUTF();}catch(EOFException oldReceipt){locator="";}
    }
    if(offset<0||offset>total||(!complete&&offset!=total&&offset%CHUNK!=0)||(complete&&offset!=total))throw new IOException("Invalid checkpoint");
    if(!complete&&(!part.exists()||part.length()<offset))throw new IOException("Checkpoint data missing");
   }else{
    try(RandomAccessFile f=new RandomAccessFile(part,"rw")){f.setLength(0);}
    save(0,false,new byte[32]);
   }
  }
  void save(long n,boolean finished,byte[] hash)throws IOException{
   File tmp=new File(journal.getPath()+".tmp");
   try(FileOutputStream raw=new FileOutputStream(tmp);DataOutputStream out=new DataOutputStream(raw)){
    out.writeUTF(name);out.writeLong(total);out.writeLong(n);out.writeBoolean(finished);out.write(hash);out.writeUTF(locator);out.flush();raw.getFD().sync();
   }
   Files.move(tmp.toPath(),journal.toPath(),StandardCopyOption.ATOMIC_MOVE,StandardCopyOption.REPLACE_EXISTING);
   offset=n;complete=finished;finalHash=hash.clone();
  }
  void remove()throws IOException{Files.deleteIfExists(journal.toPath());Files.deleteIfExists(part.toPath());}
 }
 static TransferEngine.Monitor silent(Monitor m){
  return new TransferEngine.Monitor(){public void log(String s){m.log(s);}public void check()throws IOException{m.check();}public void progress(String n,long d,long t,long s){}};
 }
 static String status(long a){return a==REMOVE?"Dibatalkan":"Dijeda";}
 static void send(TransferEngine.Wire w,TransferEngine.Storage storage,UUID id,Monitor m)throws IOException{
  final int chunk=checkpoint(w);m.log("Checkpoint TX bytes="+chunk);
  int count=storage.count();if(count<1||count>TransferEngine.MAX_FILES)throw new IOException("Invalid count");
  w.send(msg(BATCH,-1,count,uuid(id)));TransferEngine.Meta[] meta=new TransferEngine.Meta[count];
  for(int i=0;i<count;i++){m.check();try(TransferEngine.Source s=storage.open(i)){meta[i]=new TransferEngine.Meta(s.name(),s.length());w.send(TransferEngine.metadata(i,s.name(),s.length()));m.row(i,s.name(),-1,s.length(),0,"Antrean");}}
  if(val(w,MANIFEST,-1)!=count)throw new IOException("Manifest rejected");
  for(int i=0;i<count;i++){
   TransferEngine.Meta x=meta[i];long action=m.action(i);w.send(msg(OFFER,i,action,null));
   if(action!=GO){if(val(w,ACK,i)!=action)throw new IOException("Action mismatch");m.row(i,x.name,action==REMOVE?0:-1,x.size,0,status(action));continue;}
   try(TransferEngine.Source s=storage.open(i)){
    if(s.length()!=x.size||!s.name().equals(x.name))throw new IOException("Source changed");
    ByteBuffer reply=read(w,OFFSET,i);long offset=reply.getLong();byte[] expected=hash(reply);
    if(offset<0||offset>x.size||(offset!=x.size&&offset%CHUNK!=0))throw new IOException("Invalid resume offset");
    MessageDigest full=TransferEngine.sha();InputStream input=s.stream();
    TransferEngine.equal(prefix(input,offset,full,m),expected);
    long done=offset,start=System.nanoTime(),payloadNs=0,ackNs=0;int chunks=0;m.row(i,x.name,done,x.size,0,offset>0?"Melanjutkan":"Mengirim");
    while(done<x.size){
     m.check();action=m.action(i);w.send(msg(ACTION,i,action,null));
     if(action!=GO){if(val(w,ACK,i)!=action)throw new IOException("Action mismatch");m.row(i,x.name,action==REMOVE?0:done,x.size,0,status(action));break;}
     long n=Math.min(chunk,x.size-done);
     long tick=System.nanoTime();byte[] d=TransferEngine.payload(w,new DigestInputStream(new Limit(input,n),full),null,n,true,silent(m),x.name);payloadNs+=System.nanoTime()-tick;tick=System.nanoTime();
     w.send(msg(CHECKPOINT,i,done+n,d));TransferEngine.equal(d,TransferEngine.digestFrom(w,ACK,i,done+n));done+=n;ackNs+=System.nanoTime()-tick;chunks++;
     if(chunks%16==0)m.log(String.format(Locale.US,"PROFILE TX chunks=%d payload+read+hash=%.2fs checkpoint-ACK wait=%.2fs",chunks,payloadNs/1e9,ackNs/1e9));
     m.row(i,x.name,done,x.size,(done-offset)/1e6/Math.max(.001,(System.nanoTime()-start)/1e9),"Mengirim");
    }
    if(action!=GO)continue;
    if(input.read()!=-1)throw new IOException("Source grew");
    action=m.action(i);w.send(msg(ACTION,i,action,null));
    if(action!=GO){if(val(w,ACK,i)!=action)throw new IOException("Action mismatch");m.row(i,x.name,action==REMOVE?0:done,x.size,0,status(action));continue;}
    byte[] digest=full.digest();w.send(msg(FINAL,i,x.size,digest));TransferEngine.equal(digest,TransferEngine.digestFrom(w,FINISHED,i,x.size));m.row(i,x.name,x.size,x.size,0,"Selesai");m.log("VERIFIED "+x.name+" SHA256="+TransferEngine.hex(digest));
   }
  }
  w.send(msg(END,-1,count,null));if(val(w,END,-1)!=count)throw new IOException("Batch close mismatch");m.log("QUEUE END: session closed; inspect per-file status");
 }
 static void receive(TransferEngine.Wire w,TransferEngine.Storage storage,File root,Monitor m)throws IOException{
  final int chunk=checkpoint(w);m.log("Checkpoint RX bytes="+chunk);
  ByteBuffer h=read(w,BATCH,-1);long n=h.getLong();if(n<1||n>TransferEngine.MAX_FILES)throw new IOException("Invalid count");UUID id=uuid(hash(h));int count=(int)n;
  TransferEngine.Meta[] meta=new TransferEngine.Meta[count];
  for(int i=0;i<count;i++){byte[] b=new byte[TransferEngine.META];w.recv(b);meta[i]=TransferEngine.parse(b,i);m.row(i,meta[i].name,-1,meta[i].size,0,"Antrean");}
  w.send(msg(MANIFEST,-1,count,null));
  for(int i=0;i<count;i++){
   m.check();TransferEngine.Meta x=meta[i];long action=val(w,OFFER,i);Entry e=new Entry(root,id,i,x.name,x.size);
   if(action==PAUSE||action==REMOVE){if(e.complete)m.published(i,x.name,e.locator);if(action==REMOVE&&!e.complete)e.remove();w.send(msg(ACK,i,action,null));m.row(i,x.name,e.complete?x.size:action==REMOVE?0:e.offset,x.size,0,e.complete?"Selesai":status(action));continue;}
   if(action!=GO)throw new IOException("Invalid action");
   // Current staged-copy design needs space for remaining checkpoint bytes plus final file.
   if(!e.complete&&e.part.getUsableSpace()<x.size+(x.size-e.offset))throw new IOException("Insufficient free space for resumable staged copy");
   MessageDigest full=TransferEngine.sha();byte[] pre;
   if(e.complete)pre=e.finalHash;else{
    try(RandomAccessFile f=new RandomAccessFile(e.part,"rw")){f.setLength(e.offset);}
    try(InputStream in=new BufferedInputStream(new FileInputStream(e.part))){pre=prefix(in,e.offset,full,m);}
   }
   w.send(msg(OFFSET,i,e.offset,pre));long initial=e.offset,done=e.offset,start=System.nanoTime(),payloadNs=0,syncNs=0,journalNs=0;int chunks=0;
   if(e.complete)m.published(i,x.name,e.locator);
   m.row(i,x.name,done,x.size,0,e.complete?"Selesai":done>0?"Melanjutkan":"Menerima");
   while(done<x.size){
    action=val(w,ACTION,i);
    if(action!=GO){if(action!=PAUSE&&action!=REMOVE)throw new IOException("Invalid action");if(action==REMOVE)e.remove();w.send(msg(ACK,i,action,null));m.row(i,x.name,action==REMOVE?0:done,x.size,0,status(action));break;}
    long bytes=Math.min(chunk,x.size-done);
    if(e.part.getUsableSpace()<bytes)throw new IOException("Insufficient checkpoint storage");
    byte[] d;long tick=System.nanoTime();
    try(FileOutputStream raw=new FileOutputStream(e.part,true);BufferedOutputStream buf=new BufferedOutputStream(raw,256*1024)){
     d=TransferEngine.payload(w,null,new DigestOutputStream(buf,full),bytes,false,silent(m),x.name);
     payloadNs+=System.nanoTime()-tick;tick=System.nanoTime();buf.flush();raw.getFD().sync();syncNs+=System.nanoTime()-tick;
    }
    TransferEngine.equal(d,TransferEngine.digestFrom(w,CHECKPOINT,i,done+bytes));
    tick=System.nanoTime();e.save(done+bytes,false,new byte[32]);journalNs+=System.nanoTime()-tick;done+=bytes;w.send(msg(ACK,i,done,d));chunks++;if(chunks%16==0)m.log(String.format(Locale.US,"PROFILE RX chunks=%d payload+write+hash=%.2fs file-sync=%.2fs journal=%.2fs",chunks,payloadNs/1e9,syncNs/1e9,journalNs/1e9));m.row(i,x.name,done,x.size,(done-initial)/1e6/Math.max(.001,(System.nanoTime()-start)/1e9),"Menerima");
   }
   if(action!=GO)continue;
   action=val(w,ACTION,i);if(action!=GO){if(action!=REMOVE&&action!=PAUSE)throw new IOException("Invalid action");if(action==REMOVE&&!e.complete)e.remove();w.send(msg(ACK,i,action,null));m.row(i,x.name,e.complete?x.size:action==REMOVE?0:done,x.size,0,e.complete?"Selesai":status(action));continue;}
   byte[] digest=e.complete?e.finalHash:full.digest();TransferEngine.equal(digest,TransferEngine.digestFrom(w,FINAL,i,x.size));
   if(!e.complete){
    if(e.part.getUsableSpace()<x.size)throw new IOException("Insufficient free space for final copy");
    m.row(i,x.name,x.size,x.size,0,"Menyimpan");
    TransferEngine.Target target=storage.create(x.name,x.size);boolean published=false;
    try(InputStream in=new BufferedInputStream(new FileInputStream(e.part))){
     byte[] b=new byte[256*1024];long left=x.size;MessageDigest copy=TransferEngine.sha();
     while(left>0){m.check();int k=(int)Math.min(left,b.length);TransferEngine.readExactly(in,b,k);target.stream().write(b,0,k);copy.update(b,0,k);left-=k;}
     if(in.read()!=-1)throw new IOException("Checkpoint length mismatch");TransferEngine.equal(digest,copy.digest());target.close();target.commit();published=true;e.locator=target.locator();e.save(x.size,true,digest);Files.deleteIfExists(e.part.toPath());
    }finally{if(!published)target.abort();}
   }
   m.published(i,x.name,e.locator);m.row(i,x.name,x.size,x.size,0,"Selesai");
   w.send(msg(FINISHED,i,x.size,digest));m.row(i,x.name,x.size,x.size,0,"Selesai");m.log("SAVED "+x.name+" SHA256="+TransferEngine.hex(digest));
  }
  if(val(w,END,-1)!=count)throw new IOException("Batch close mismatch");w.send(msg(END,-1,count,null));m.log("QUEUE END: session closed; inspect per-file status");
 }
}
