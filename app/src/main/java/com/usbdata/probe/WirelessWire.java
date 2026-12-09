package com.usbdata.probe;

import java.io.*;
import java.net.*;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.security.*;
import java.util.*;
import javax.crypto.*;
import javax.crypto.spec.*;

/** Local-only TCP transport. Random out-of-band 128-bit pairing token,
 * mutually authenticated fresh handshake and directional AES-GCM records.
 * Experimental protocol, not a substitute for an independently audited TLS implementation. */
final class WirelessWire implements TransferEngine.Wire {
 static final int PORT=48371;
 private static final byte[] DOMAIN="ShareC-WiFi-1".getBytes(StandardCharsets.US_ASCII);
 private static final SecureRandom RNG=new SecureRandom();
 private final DataInputStream in;
 private final DataOutputStream out;
 private final SecretKeySpec txKey,rxKey;
 private long txSeq,rxSeq;
 private WirelessWire(DataInputStream i,DataOutputStream o,byte[] tx,byte[] rx){
  in=i;out=o;txKey=new SecretKeySpec(Arrays.copyOf(tx,16),"AES");rxKey=new SecretKeySpec(Arrays.copyOf(rx,16),"AES");
 }
 static byte[] random(int n){byte[] b=new byte[n];RNG.nextBytes(b);return b;}
 static String token(){return Base64.getUrlEncoder().withoutPadding().encodeToString(random(16));}
 static byte[] decodeToken(String s)throws IOException{
  try{byte[] b=Base64.getUrlDecoder().decode(s);if(b.length!=16||!Base64.getUrlEncoder().withoutPadding().encodeToString(b).equals(s))throw new IOException("Invalid pairing token");return b;}
  catch(IllegalArgumentException e){throw new IOException("Invalid pairing token",e);}
 }
 static byte[] mac(byte[] key,String label,byte[] c,byte[] s)throws IOException{
  try{Mac m=Mac.getInstance("HmacSHA256");m.init(new SecretKeySpec(key,"HmacSHA256"));m.update(DOMAIN);m.update((byte)0);m.update(label.getBytes(StandardCharsets.US_ASCII));m.update((byte)0);m.update(c);return m.doFinal(s);}
  catch(GeneralSecurityException e){throw new IOException("Pairing crypto error",e);}
 }
 static byte[] read(DataInputStream in,int n)throws IOException{byte[] b=new byte[n];in.readFully(b);return b;}
 static WirelessWire connect(Socket socket,String token,boolean client)throws IOException{
  byte[] secret=decodeToken(token);
  socket.setTcpNoDelay(true);socket.setSendBufferSize(512*1024);socket.setReceiveBufferSize(512*1024);socket.setSoTimeout(15000);
  DataInputStream in=new DataInputStream(new BufferedInputStream(socket.getInputStream(),256*1024));
  DataOutputStream out=new DataOutputStream(new BufferedOutputStream(socket.getOutputStream(),256*1024));
  byte[] c,s;
  if(client){
   c=random(32);out.write(DOMAIN);out.write(c);out.flush();
   s=read(in,32);TransferEngine.equal(mac(secret,"server-proof",c,s),read(in,32));
   out.write(mac(secret,"client-proof",c,s));out.flush();
  }else{
   TransferEngine.equal(DOMAIN,read(in,DOMAIN.length));c=read(in,32);s=random(32);
   out.write(s);out.write(mac(secret,"server-proof",c,s));out.flush();
   TransferEngine.equal(mac(secret,"client-proof",c,s),read(in,32));
  }
  byte[] a=mac(secret,"client-to-server-key",c,s),b=mac(secret,"server-to-client-key",c,s);
  Arrays.fill(secret,(byte)0);socket.setSoTimeout(600000);
  return new WirelessWire(in,out,client?a:b,client?b:a);
 }
 static Inet4Address localAddress(String ip)throws IOException{
  String[] p=ip.split("\\.",-1);if(p.length!=4)throw new IOException("Gunakan alamat IPv4 lokal");
  byte[] b=new byte[4];for(int i=0;i<4;i++){
   if(!p[i].matches("[0-9]{1,3}"))throw new IOException("Invalid IPv4");
   int n=Integer.parseInt(p[i]);if(n>255)throw new IOException("Invalid IPv4");b[i]=(byte)n;
  }
  InetAddress a=InetAddress.getByAddress(b);
  if(!(a instanceof Inet4Address)||!a.isSiteLocalAddress())throw new IOException("Hanya IPv4 privat LAN/hotspot yang didukung");
  return (Inet4Address)a;
 }
 private static byte[] crypt(int mode,SecretKeySpec key,long seq,int length,byte[] data)throws IOException{
  if(seq<0)throw new IOException("Record counter exhausted");
  try{
   Cipher c=Cipher.getInstance("AES/GCM/NoPadding");
   c.init(mode,key,new GCMParameterSpec(128,ByteBuffer.allocate(12).putInt(0).putLong(seq).array()));
   c.updateAAD(ByteBuffer.allocate(12).putLong(seq).putInt(length).array());return c.doFinal(data);
  }catch(GeneralSecurityException e){throw new IOException("Wireless authentication failed",e);}
 }
 private void writeRecord(byte[] b)throws IOException{out.write(crypt(Cipher.ENCRYPT_MODE,txKey,txSeq++,b.length,b));}
 public void send(byte[] b)throws IOException{writeRecord(b);out.flush();}
 public void recv(byte[] b)throws IOException{
  byte[] plain=crypt(Cipher.DECRYPT_MODE,rxKey,rxSeq++,b.length,read(in,b.length+16));
  if(plain.length!=b.length)throw new IOException("Record size mismatch");System.arraycopy(plain,0,b,0,b.length);
 }
 public int window(){return 32;}
 public void batch(byte[][] data,int count,boolean tx)throws IOException{
  if(tx){for(int i=0;i<count;i++)writeRecord(data[i]);out.flush();}
  else for(int i=0;i<count;i++)recv(data[i]);
 }
}
