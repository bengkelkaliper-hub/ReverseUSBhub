package com.usbdata.probe;

import java.io.*;
import java.nio.*;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.*;

final class TransferEngine {
    static final int FRAME=16383, CONTROL=63, META=1023, DEPTH=4;
    static final int MAGIC=0x55534433, BASELINE=0, FAST=1, SEND=2, RECEIVE=3;
    static final int HELLO=10, FILE=11, READY=12, DIGEST=13, VERIFIED=14, DONE=15;
    static final long MAX_SIZE=1L<<40;
    static final int MAX_FILES=100;
    interface Wire {
        void send(byte[] data)throws IOException;
        void recv(byte[] data)throws IOException;
        default void batch(byte[][] data,int count,boolean tx)throws IOException {
            for(int i=0;i<count;i++){if(tx)send(data[i]);else recv(data[i]);}
        }
    }
    interface Monitor {
        void log(String message);
        void progress(String name,long done,long total,long started);
        void check()throws IOException;
    }
    interface Source extends Closeable {
        String name(); long length(); InputStream stream();
    }
    interface Target extends Closeable {
        OutputStream stream();
        void commit()throws IOException;
        void abort();
    }
    interface Storage {
        int count();
        Source open(int index)throws IOException;
        Target create(String name,long size)throws IOException;
    }
    static byte[] control(int op,int index,long value,byte[] digest){
        byte[] b=new byte[CONTROL];
        ByteBuffer x=ByteBuffer.wrap(b);x.putInt(MAGIC).putInt(op).putInt(index).putLong(value);
        if(digest!=null)x.put(digest);return b;
    }
    static ByteBuffer decode(byte[] b,int op,int index)throws IOException{
        ByteBuffer x=ByteBuffer.wrap(b);
        if(x.getInt()!=MAGIC||x.getInt()!=op||x.getInt()!=index)throw new IOException("Protocol mismatch, expected op="+op+" index="+index);
        return x;
    }
    static byte[] receive(Wire w)throws IOException{byte[] b=new byte[CONTROL];w.recv(b);return b;}
    static long expect(Wire w,int op,int index)throws IOException{return decode(receive(w),op,index).getLong();}
    static String safeName(String input)throws IOException{
        if(input==null||input.isEmpty()||input.equals(".")||input.equals("..")||input.indexOf('/')>=0||input.indexOf((char)92)>=0)throw new IOException("Unsafe filename");
        for(int i=0;i<input.length();i++)if(Character.isISOControl(input.charAt(i)))throw new IOException("Control character in filename");
        if(input.getBytes(StandardCharsets.UTF_8).length>768)throw new IOException("Filename too long");
        return input;
    }
    static byte[] metadata(int index,String name,long size)throws IOException{
        if(size<0||size>MAX_SIZE)throw new IOException("Unknown or unsupported file size");
        byte[] n=safeName(name).getBytes(StandardCharsets.UTF_8);
        byte[] b=new byte[META];ByteBuffer.wrap(b).putInt(MAGIC).putInt(FILE).putInt(index).putLong(size).putInt(n.length).put(n);return b;
    }
    static final class Meta {
        final String name;final long size;
        Meta(String n,long s){name=n;size=s;}
    }
    static Meta parse(byte[] b,int index)throws IOException{
        ByteBuffer x=decode(b,FILE,index);long size=x.getLong();int n=x.getInt();
        if(size<0||size>MAX_SIZE||n<1||n>768||n>x.remaining())throw new IOException("Invalid metadata");
        byte[] bytes=new byte[n];x.get(bytes);
        String name=new String(bytes,StandardCharsets.UTF_8);
        if(!Arrays.equals(bytes,name.getBytes(StandardCharsets.UTF_8)))throw new IOException("Invalid UTF-8 filename");
        return new Meta(safeName(name),size);
    }
    static MessageDigest sha()throws IOException{try{return MessageDigest.getInstance("SHA-256");}catch(Exception e){throw new IOException(e);}}
    static String hex(byte[] b){StringBuilder s=new StringBuilder();for(byte v:b)s.append(String.format(Locale.US,"%02x",v&255));return s.toString();}
    static byte[] digestFrom(Wire w,int op,int index,long size)throws IOException{
        ByteBuffer x=decode(receive(w),op,index);if(x.getLong()!=size)throw new IOException("Byte count mismatch");byte[] d=new byte[32];x.get(d);return d;
    }
    static void equal(byte[] a,byte[] b)throws IOException{if(!MessageDigest.isEqual(a,b))throw new IOException("SHA-256 mismatch");}
    static int negotiate(Wire w,boolean host,int mode)throws IOException{
        byte[] hello=control(HELLO,0,mode,null);
        if(host)w.send(hello);
        long remote=expect(w,HELLO,0);
        if(!host)w.send(hello);
        if(mode==BASELINE&&remote==BASELINE||mode==FAST&&remote==FAST||mode==SEND&&remote==RECEIVE||mode==RECEIVE&&remote==SEND)return mode;
        throw new IOException("Operation mismatch: choose Send/Receive or same benchmark on both devices");
    }
    static void readExactly(InputStream in,byte[] b,int n)throws IOException{
        int off=0;while(off<n){int r=in.read(b,off,n-off);if(r<=0)throw new EOFException("Source ended early");off+=r;}
    }
    static byte[] payload(Wire w,InputStream in,OutputStream out,long total,boolean tx,Monitor m,String name)throws IOException{
        byte[][] frames=new byte[DEPTH][FRAME];int[] sizes=new int[DEPTH];MessageDigest digest=sha();
        long done=0,start=System.nanoTime(),last=start;
        while(done<total){
            m.check();int count=0;long pending=done;
            while(count<DEPTH&&pending<total){int n=(int)Math.min(FRAME,total-pending);sizes[count]=n;
                if(tx){readExactly(in,frames[count],n);if(n<FRAME)Arrays.fill(frames[count],n,FRAME,(byte)0);digest.update(frames[count],0,n);}
                pending+=n;count++;
            }
            w.batch(frames,count,tx);
            if(!tx)for(int i=0;i<count;i++){out.write(frames[i],0,sizes[i]);digest.update(frames[i],0,sizes[i]);}
            done=pending;long now=System.nanoTime();
            if(done==total||now-last>=500000000L){m.progress(name,done,total,start);last=now;}
        }
        if(tx&&in.read()!=-1)throw new IOException("Source grew during transfer");
        if(out!=null)out.flush();
        m.progress(name,done,total,start);
        return digest.digest();
    }
    static void files(Wire w,int mode,Storage storage,Monitor m)throws IOException{
        if(mode==SEND){
            int count=storage.count();if(count<1||count>MAX_FILES)throw new IOException("Select 1–100 files");
            w.send(control(FILE,-1,count,null));
            if(expect(w,READY,-1)!=count)throw new IOException("Receiver declined batch");
            for(int i=0;i<count;i++){
                m.check();
                try(Source source=storage.open(i)){
                    long size=source.length();String name=source.name();
                    w.send(metadata(i,name,size));if(expect(w,READY,i)!=size)throw new IOException("Receiver not ready");
                    m.log("SEND "+name+" ("+size+" bytes)");
                    byte[] local=payload(w,source.stream(),null,size,true,m,name);
                    w.send(control(DIGEST,i,size,local));equal(local,digestFrom(w,VERIFIED,i,size));
                    m.log("VERIFIED "+name+" SHA256="+hex(local));
                }
            }
            w.send(control(DONE,-1,count,null));if(expect(w,DONE,-1)!=count)throw new IOException("Batch ACK mismatch");
        }else{
            long n=expect(w,FILE,-1);if(n<1||n>MAX_FILES)throw new IOException("Invalid batch size");int count=(int)n;
            w.send(control(READY,-1,count,null));
            for(int i=0;i<count;i++){
                m.check();byte[] b=new byte[META];w.recv(b);Meta meta=parse(b,i);
                Target target=storage.create(meta.name,meta.size);boolean committed=false;
                try{
                    w.send(control(READY,i,meta.size,null));m.log("RECEIVE "+meta.name+" ("+meta.size+" bytes)");
                    byte[] local=payload(w,null,target.stream(),meta.size,false,m,meta.name);
                    equal(local,digestFrom(w,DIGEST,i,meta.size));target.close();target.commit();committed=true;
                    w.send(control(VERIFIED,i,meta.size,local));m.log("SAVED "+meta.name+" SHA256="+hex(local));
                }finally{
                    if(!committed)target.abort();
                }
            }
            if(expect(w,DONE,-1)!=count)throw new IOException("Batch completion mismatch");w.send(control(DONE,-1,count,null));
        }
        m.log("PASS: file batch complete; end-to-end streaming SHA-256 verified");
    }
    static void fast(Wire w,boolean host,Monitor m)throws IOException{
        final int rounds=1024; // 4 x 16383 x 1024, about 64 MiB each way
        for(int phase=0;phase<2;phase++){
            boolean tx=host==(phase==0);byte[][] data=new byte[DEPTH][FRAME],pattern=new byte[DEPTH][FRAME];
            Random rng=new Random(0x555344L+phase);
            for(int i=0;i<DEPTH;i++){rng.nextBytes(pattern[i]);if(tx)System.arraycopy(pattern[i],0,data[i],0,FRAME);}
            MessageDigest digest=sha();long start=System.nanoTime(),last=start,total=(long)rounds*DEPTH*FRAME;
            for(int r=0;r<rounds;r++){
                m.check();w.batch(data,DEPTH,tx);
                for(int i=0;i<DEPTH;i++){if(!tx&&!Arrays.equals(data[i],pattern[i]))throw new IOException("Fast benchmark mismatch round "+r+" frame "+i);digest.update(data[i]);}
                long now=System.nanoTime();if(r==rounds-1||now-last>=500000000L){m.progress(tx?"Fast TX":"Fast RX",(long)(r+1)*DEPTH*FRAME,total,start);last=now;}
            }
            double seconds=(System.nanoTime()-start)/1e9;
            byte[] local=digest.digest();if(tx)equal(local,digestFrom(w,VERIFIED,phase,total));else w.send(control(VERIFIED,phase,total,local));
            m.log(String.format(Locale.US,"FAST %s %.2f MB/s (%d bytes) SHA256=%s",tx?"TX":"RX",total/1e6/seconds,total,hex(local)));
        }
        m.log("PASS: optimized 64 MiB-class bidirectional benchmark");
    }
}
