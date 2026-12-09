package com.usbdata.probe;
import android.content.Context;
import android.net.nsd.*;
import android.net.wifi.WifiManager;
import android.os.*;
import java.net.*;
import java.util.*;

final class LocalDiscovery implements AutoCloseable {
 static final String TYPE="_sharec._tcp.";
 interface Listener {
  void status(String text);
  void peer(String id,String name,InetAddress address,int port,android.net.Network network);
  void lost(String id);
 }
 final NsdManager nsd;final WifiManager wifi;final Handler main=new Handler(Looper.getMainLooper());final Listener listener;
 NsdManager.RegistrationListener registration;
 NsdManager.DiscoveryListener discovery;
 WifiManager.MulticastLock lock;
 final ArrayDeque<NsdServiceInfo> pending=new ArrayDeque<>();
 final HashSet<String> present=new HashSet<>();
 boolean resolving,closed;
 LocalDiscovery(Context c,Listener listener){
  nsd=(NsdManager)c.getSystemService(Context.NSD_SERVICE);wifi=(WifiManager)c.getApplicationContext().getSystemService(Context.WIFI_SERVICE);this.listener=listener;
 }
 void acquire(){
  if(wifi!=null&&lock==null)try{lock=wifi.createMulticastLock("ShareC-discovery");lock.setReferenceCounted(false);lock.acquire();}catch(Exception ignored){}
 }
 static String clean(String s){if(s==null)return "ShareC";String n=s.replaceAll("[\\p{Cntrl}\\p{Cf}]"," ").trim();return n.length()>80?n.substring(0,80):n;}
 void advertise(String name,int port){
  if(closed||nsd==null)return;acquire();
  NsdServiceInfo info=new NsdServiceInfo();info.setServiceName("ShareC-"+UUID.randomUUID().toString().substring(0,8));info.setServiceType(TYPE);info.setPort(port);
  info.setAttribute("name",clean(name).getBytes(java.nio.charset.StandardCharsets.UTF_8));info.setAttribute("v","1");
  registration=new NsdManager.RegistrationListener(){
   public void onServiceRegistered(NsdServiceInfo i){main.post(()->{if(!closed)listener.status("Terlihat oleh perangkat ShareC di jaringan lokal");else try{nsd.unregisterService(this);}catch(Exception ignored){}});}
   public void onRegistrationFailed(NsdServiceInfo i,int code){main.post(()->{if(!closed)listener.status("Iklan layanan gagal ("+code+"). Gunakan koneksi cadangan.");});}
   public void onServiceUnregistered(NsdServiceInfo i){}
   public void onUnregistrationFailed(NsdServiceInfo i,int code){}
  };
  try{nsd.registerService(info,NsdManager.PROTOCOL_DNS_SD,registration);}catch(Exception e){listener.status("Discovery tidak tersedia: "+e.getClass().getSimpleName());}
 }
 void search(){
  if(closed||nsd==null)return;acquire();
  discovery=new NsdManager.DiscoveryListener(){
   public void onDiscoveryStarted(String t){main.post(()->{if(!closed)listener.status("Mencari penerima ShareC…");else try{nsd.stopServiceDiscovery(this);}catch(Exception ignored){}});}
   public void onServiceFound(NsdServiceInfo i){main.post(()->{if(closed||!i.getServiceType().replaceAll("\\.$","").equals(TYPE.replaceAll("\\.$","")))return;if(present.add(i.getServiceName())){pending.add(i);resolveNext();}});}
   public void onServiceLost(NsdServiceInfo i){main.post(()->{if(!closed){present.remove(i.getServiceName());listener.lost(i.getServiceName());}});}
   public void onDiscoveryStopped(String t){}
   public void onStartDiscoveryFailed(String t,int code){main.post(()->{if(!closed)listener.status("Pencarian gagal ("+code+"). Coba jaringan lain.");});}
   public void onStopDiscoveryFailed(String t,int code){}
  };
  try{nsd.discoverServices(TYPE,NsdManager.PROTOCOL_DNS_SD,discovery);}catch(Exception e){listener.status("Discovery tidak tersedia: "+e.getClass().getSimpleName());}
 }
 void resolveNext(){
  if(closed||resolving)return;NsdServiceInfo next=pending.poll();if(next==null)return;resolving=true;
  try{nsd.resolveService(next,new NsdManager.ResolveListener(){
   public void onResolveFailed(NsdServiceInfo i,int code){main.post(()->{resolving=false;present.remove(next.getServiceName());resolveNext();});}
   public void onServiceResolved(NsdServiceInfo i){main.post(()->{
    resolving=false;if(!closed&&present.contains(next.getServiceName())){
     InetAddress addr=null;for(InetAddress candidate:Build.VERSION.SDK_INT>=34?i.getHostAddresses():Collections.singletonList(i.getHost()))if(candidate instanceof Inet4Address&&candidate.isSiteLocalAddress()){addr=candidate;break;}int port=i.getPort();byte[] version=i.getAttributes().get("v"),name=i.getAttributes().get("name");
     if(addr instanceof Inet4Address&&addr.isSiteLocalAddress()&&port>0&&port<=65535&&version!=null&&"1".equals(new String(version,java.nio.charset.StandardCharsets.UTF_8)))
       listener.peer(next.getServiceName(),clean(name==null?i.getServiceName():new String(name,java.nio.charset.StandardCharsets.UTF_8)),addr,port,Build.VERSION.SDK_INT>=34?i.getNetwork():null);
    }resolveNext();
   });}
  });}catch(Exception e){resolving=false;present.remove(next.getServiceName());resolveNext();}
 }
 public void close(){
  if(closed)return;closed=true;pending.clear();present.clear();
  if(discovery!=null)try{nsd.stopServiceDiscovery(discovery);}catch(Exception ignored){}
  if(registration!=null)try{nsd.unregisterService(registration);}catch(Exception ignored){}
  if(lock!=null)try{if(lock.isHeld())lock.release();}catch(Exception ignored){}
 }
}
