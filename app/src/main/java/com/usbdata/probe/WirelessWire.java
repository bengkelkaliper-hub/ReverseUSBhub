package com.usbdata.probe;

import java.io.*;
import java.net.*;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.security.*;
import java.security.spec.*;
import java.security.interfaces.ECPublicKey;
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
 private boolean fastCheckpoint;
 private final Cipher txCipher,rxCipher;
 private final byte[] txRecord=new byte[TransferEngine.FRAME+16],rxRecord=new byte[TransferEngine.FRAME+16];
 private WirelessWire(DataInputStream i,DataOutputStream o,byte[] tx,byte[] rx)throws IOException{
  in=i;out=o;txKey=new SecretKeySpec(Arrays.copyOf(tx,16),"AES");rxKey=new SecretKeySpec(Arrays.copyOf(rx,16),"AES");
  try{txCipher=Cipher.getInstance("AES/GCM/NoPadding");rxCipher=Cipher.getInstance("AES/GCM/NoPadding");}catch(GeneralSecurityException e){throw new IOException("AES-GCM unavailable",e);}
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
  socket.setTcpNoDelay(true);socket.setSendBufferSize(1024*1024);socket.setReceiveBufferSize(1024*1024);socket.setSoTimeout(15000);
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
 // New discovery pairing: ephemeral ECDH + commitment/reveal + user-confirmed SAS.
 // No pairing secret is published in mDNS. Names are untrusted until confirmed.
 interface Approval {boolean confirm(String peer,String fingerprint)throws IOException;}
 static byte[] digest(byte[]... pieces)throws IOException{
  MessageDigest md=TransferEngine.sha();for(byte[] p:pieces)md.update(p);return md.digest();
 }
 static byte[] hello(KeyPair kp,String name)throws IOException{
  byte[] pub=kp.getPublic().getEncoded(),label=name.getBytes(StandardCharsets.UTF_8);
  if(label.length>128)label=Arrays.copyOf(label,128);
  ByteArrayOutputStream b=new ByteArrayOutputStream();DataOutputStream d=new DataOutputStream(b);
  d.write(random(32));d.writeShort(pub.length);d.write(pub);d.writeShort(label.length);d.write(label);d.flush();return b.toByteArray();
 }
 static byte[] receiveHello(DataInputStream in)throws IOException{
  int n=in.readUnsignedShort();if(n<40||n>512)throw new IOException("Invalid pairing hello");return read(in,n);
 }
 static void sendHello(DataOutputStream out,byte[] b)throws IOException{out.writeShort(b.length);out.write(b);out.flush();}
 static WirelessWire auto(Socket socket,boolean client,String localName,Approval approval)throws IOException{
  final byte[] marker="ShareC-Auto-2".getBytes(StandardCharsets.US_ASCII);
  try{
   socket.setTcpNoDelay(true);socket.setSendBufferSize(1024*1024);socket.setReceiveBufferSize(1024*1024);socket.setSoTimeout(15000);
   DataInputStream in=new DataInputStream(new BufferedInputStream(socket.getInputStream(),256*1024));
   DataOutputStream out=new DataOutputStream(new BufferedOutputStream(socket.getOutputStream(),256*1024));
   KeyPairGenerator gen=KeyPairGenerator.getInstance("EC");gen.initialize(new ECGenParameterSpec("secp256r1"));
   KeyPair kp=gen.generateKeyPair();byte[] own=hello(kp,localName),peer,commit=digest(marker,own),other;
   if(client){
    out.write(marker);out.write(commit);out.flush();other=read(in,32);sendHello(out,own);peer=receiveHello(in);
   }else{
    TransferEngine.equal(marker,read(in,marker.length));other=read(in,32);out.write(commit);out.flush();peer=receiveHello(in);TransferEngine.equal(other,digest(marker,peer));sendHello(out,own);
   }
   TransferEngine.equal(other,digest(marker,peer));
   DataInputStream h=new DataInputStream(new ByteArrayInputStream(peer));read(h,32);int pubLen=h.readUnsignedShort();
   if(pubLen<1||pubLen>256)throw new IOException("Invalid public key");byte[] pub=read(h,pubLen);int labelLen=h.readUnsignedShort();
   if(labelLen>128||h.available()!=labelLen)throw new IOException("Invalid peer label");
   String name=new String(read(h,labelLen),StandardCharsets.UTF_8).replaceAll("[\\p{Cntrl}\\p{Cf}]"," ").trim();if(name.isEmpty())name="Perangkat ShareC";
   PublicKey key=KeyFactory.getInstance("EC").generatePublic(new X509EncodedKeySpec(pub));
   if(!(key instanceof ECPublicKey)||((ECPublicKey)key).getParams().getCurve().getField().getFieldSize()!=256)throw new IOException("Unsupported pairing key");
   KeyAgreement ka=KeyAgreement.getInstance("ECDH");ka.init(kp.getPrivate());ka.doPhase(key,true);byte[] shared=ka.generateSecret();
   byte[] transcript=digest(marker,client?own:peer,client?peer:own);
   byte[] seed=mac(shared,"auto-extract",transcript,marker);Arrays.fill(shared,(byte)0);
   byte[] a=mac(seed,"auto-client-key",transcript,marker),b=mac(seed,"auto-server-key",transcript,marker);
   byte[] sas=mac(seed,"auto-compare",transcript,marker);Arrays.fill(seed,(byte)0);
   String fingerprint=String.format(Locale.US,"%08d",Integer.toUnsignedLong(ByteBuffer.wrap(sas).getInt())%100000000L);
   WirelessWire wire=new WirelessWire(in,out,client?a:b,client?b:a);socket.setSoTimeout(120000);
   boolean approved=approval.confirm(name,fingerprint);
   wire.send(new byte[]{(byte)(approved?1:0)});if(!approved)throw new IOException("Transfer declined locally");
   byte[] accepted=new byte[1];wire.recv(accepted);if(accepted[0]!=1)throw new IOException("Transfer declined by peer");
   wire.fastCheckpoint=true;socket.setSoTimeout(600000);return wire;
  }catch(GeneralSecurityException e){throw new IOException("Automatic pairing failed",e);}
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
 private static int crypt(Cipher cipher,int mode,SecretKeySpec key,long seq,int length,byte[] input,int inputLength,byte[] output)throws IOException{
  if(seq<0||length<0||length>TransferEngine.FRAME)throw new IOException("Invalid record");
  try{
   cipher.init(mode,key,new GCMParameterSpec(128,ByteBuffer.allocate(12).putInt(0).putLong(seq).array()));
   cipher.updateAAD(ByteBuffer.allocate(12).putLong(seq).putInt(length).array());
   return cipher.doFinal(input,0,inputLength,output,0);
  }catch(GeneralSecurityException e){throw new IOException("Wireless authentication failed",e);}
 }
 private void writeRecord(byte[] b)throws IOException{
  int n=crypt(txCipher,Cipher.ENCRYPT_MODE,txKey,txSeq++,b.length,b,b.length,txRecord);
  if(n!=b.length+16)throw new IOException("Record size mismatch");out.write(txRecord,0,n);
 }
 public void send(byte[] b)throws IOException{writeRecord(b);out.flush();}
 public void recv(byte[] b)throws IOException{
  if(b.length>TransferEngine.FRAME)throw new IOException("Invalid record length");
  in.readFully(rxRecord,0,b.length+16);
  int n=crypt(rxCipher,Cipher.DECRYPT_MODE,rxKey,rxSeq++,b.length,rxRecord,b.length+16,b);
  if(n!=b.length)throw new IOException("Record size mismatch");
 }
 public int checkpointBytes(){return fastCheckpoint?ResumeEngine.FAST_CHUNK:ResumeEngine.CHUNK;}
 public int window(){return 32;}
 public void batch(byte[][] data,int count,boolean tx)throws IOException{
  if(tx){for(int i=0;i<count;i++)writeRecord(data[i]);out.flush();}
  else for(int i=0;i<count;i++)recv(data[i]);
 }
}
