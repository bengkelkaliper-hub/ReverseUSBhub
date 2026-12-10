package com.usbdata.probe;
import android.app.Activity;
import android.content.*;
import android.net.*;
import android.net.wifi.*;
import android.net.wifi.p2p.*;
import android.net.wifi.p2p.nsd.*;
import android.os.*;
import java.util.*;
import java.net.InetAddress;

final class LocalNetwork implements AutoCloseable {
 interface Events {
  void status(String message);
  void hotspot(String ssid,String password,boolean wpa3);
  void connected();
  void directConnected(boolean owner,InetAddress ownerAddress);
  void directPeer(String name,String address);
 }
 final Activity a;final Events events;final Handler main=new Handler(Looper.getMainLooper());
 final WifiManager wifi;final ConnectivityManager cm;final WifiP2pManager p2p;
 WifiManager.LocalOnlyHotspotReservation reservation;
 ConnectivityManager.NetworkCallback callback;
 volatile Network network;
 WifiP2pManager.Channel channel;
 BroadcastReceiver receiver;
 boolean hotspotRequested,closed,directStarted,groupRequested,groupNotified;
 int generation;
 LocalNetwork(Activity a,Events e){this.a=a;events=e;wifi=(WifiManager)a.getApplicationContext().getSystemService(Context.WIFI_SERVICE);cm=(ConnectivityManager)a.getSystemService(Context.CONNECTIVITY_SERVICE);p2p=(WifiP2pManager)a.getSystemService(Context.WIFI_P2P_SERVICE);}
 void createHotspot(){
  if(closed||wifi==null||hotspotRequested)return;hotspotRequested=true;int g=++generation;
  events.status("Meminta hotspot lokal Android…");
  try{wifi.startLocalOnlyHotspot(new WifiManager.LocalOnlyHotspotCallback(){
   @Override public void onStarted(WifiManager.LocalOnlyHotspotReservation r){
    if(closed||g!=generation){r.close();return;}reservation=r;
    String ssid,pass;boolean wpa3=false;
    if(Build.VERSION.SDK_INT>=30){SoftApConfiguration c=r.getSoftApConfiguration();ssid=c.getSsid();pass=c.getPassphrase();wpa3=c.getSecurityType()==SoftApConfiguration.SECURITY_TYPE_WPA3_SAE;}
    else{WifiConfiguration c=r.getWifiConfiguration();ssid=c.SSID;pass=c.preSharedKey;}
    if(ssid==null||pass==null){r.close();reservation=null;hotspotRequested=false;events.status("Hotspot tidak memberikan konfigurasi WPA. Gunakan pengaturan Wi-Fi.");return;}
    events.hotspot(ssid,pass,wpa3);events.status("Hotspot lokal aktif. Sambungkan perangkat lain, lalu cari ShareC.");
   }
   @Override public void onStopped(){if(!closed&&g==generation){reservation=null;hotspotRequested=false;events.status("Hotspot lokal berhenti.");}}
   @Override public void onFailed(int reason){if(!closed&&g==generation){hotspotRequested=false;events.status("Hotspot lokal gagal ("+reason+"). Gunakan hotspot sistem.");}}
  },main);}catch(Exception e){hotspotRequested=false;events.status("Hotspot tidak tersedia: "+e.getClass().getSimpleName());}
 }
 void join(String ssid,String pass){join(ssid,pass,false);}
 void join(String ssid,String pass,boolean wpa3){
  if(closed||Build.VERSION.SDK_INT<29||cm==null){events.status("Gunakan pengaturan Wi-Fi Android.");return;}
  if(callback!=null){events.status("Permintaan jaringan sudah aktif.");return;}
  try{
   WifiNetworkSpecifier.Builder builder=new WifiNetworkSpecifier.Builder().setSsid(ssid);if(wpa3)builder.setWpa3Passphrase(pass);else builder.setWpa2Passphrase(pass);WifiNetworkSpecifier spec=builder.build();
   NetworkRequest req=new NetworkRequest.Builder().addTransportType(NetworkCapabilities.TRANSPORT_WIFI).removeCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET).setNetworkSpecifier(spec).build();
   callback=new ConnectivityManager.NetworkCallback(){
    @Override public void onAvailable(Network n){main.post(()->{if(!closed&&callback==this){network=n;events.status("Jaringan lokal tersambung.");events.connected();}});}
    @Override public void onLost(Network n){main.post(()->{if(!closed&&callback==this&&n.equals(network)){network=null;events.status("Jaringan lokal terputus.");}});}
    @Override public void onUnavailable(){main.post(()->{if(!closed&&callback==this){callback=null;network=null;events.status("Koneksi ditolak/tidak tersedia. Coba pengaturan Wi-Fi.");}});}
   };
   cm.requestNetwork(req,callback,60000);events.status("Setujui permintaan koneksi pada dialog Android.");
  }catch(Exception e){callback=null;events.status("Permintaan Wi-Fi gagal: "+e.getClass().getSimpleName());}
 }
 void direct(boolean receiving,String name){
  if(closed||directStarted)return;
  if(p2p==null){events.status("Wi-Fi Direct tidak didukung.");return;}
  directStarted=true;
  try{
   channel=p2p.initialize(a,a.getMainLooper(),()->events.status("Wi-Fi Direct terputus."));
   if(channel==null)throw new IllegalStateException("No channel");
   receiver=new BroadcastReceiver(){public void onReceive(Context c,Intent i){
    if(WifiP2pManager.WIFI_P2P_CONNECTION_CHANGED_ACTION.equals(i.getAction())&&!closed&&channel!=null){
     try{p2p.requestConnectionInfo(channel,info->{if(!closed&&info.groupFormed&&groupRequested&&!groupNotified){groupNotified=true;events.status("Grup Wi-Fi Direct terbentuk. Menyiapkan transfer…");events.directConnected(info.isGroupOwner,info.groupOwnerAddress);}});}catch(Exception ignored){}
    }
   }};
   IntentFilter f=new IntentFilter(WifiP2pManager.WIFI_P2P_CONNECTION_CHANGED_ACTION);
   if(Build.VERSION.SDK_INT>=33)a.registerReceiver(receiver,f,Context.RECEIVER_EXPORTED);else a.registerReceiver(receiver,f);
   p2p.requestGroupInfo(channel,existing->{if(closed||channel==null)return;if(existing!=null){events.status("Sudah ada grup Wi-Fi Direct. Putuskan grup lama melalui pengaturan sebelum mencoba.");closeDirect();return;}
   try{if(receiving){
    groupRequested=true;
    Map<String,String> record=new HashMap<>();record.put("name",name);record.put("v","2");
    WifiP2pDnsSdServiceInfo info=WifiP2pDnsSdServiceInfo.newInstance("ShareC","_sharec._tcp",record);
    p2p.addLocalService(channel,info,action("Menunggu pengirim Wi-Fi Direct…",()->p2p.discoverPeers(channel,action("Wi-Fi Direct siap ditemukan",null))));
   }else{
    p2p.setDnsSdResponseListeners(channel,(instance,type,dev)->{},(domain,record,dev)->{
     if(!closed&&domain.toLowerCase(Locale.ROOT).startsWith("sharec._sharec._tcp")&&"2".equals(record.get("v")))events.directPeer(LocalDiscovery.clean(record.get("name")),dev.deviceAddress);
    });
    WifiP2pDnsSdServiceRequest req=WifiP2pDnsSdServiceRequest.newInstance("_sharec._tcp");
    p2p.addServiceRequest(channel,req,action("Mencari penerima Wi-Fi Direct…",()->p2p.discoverServices(channel,action("Pencarian Wi-Fi Direct aktif",null))));
   }}catch(Exception e){events.status("Wi-Fi Direct discovery gagal.");closeDirect();}});
  }catch(Exception e){events.status("Wi-Fi Direct gagal: "+e.getClass().getSimpleName());closeDirect();}
 }
 WifiP2pManager.ActionListener action(String ok,Runnable next){return new WifiP2pManager.ActionListener(){
  public void onSuccess(){if(!closed){events.status(ok);if(next!=null)try{next.run();}catch(Exception e){events.status("Wi-Fi Direct tidak tersedia.");}}}
  public void onFailure(int reason){if(!closed)events.status("Wi-Fi Direct gagal ("+reason+"). Gunakan Wi-Fi/hotspot.");}
 };}
 void connectDirect(String address){
  if(closed||channel==null)return;
  try{WifiP2pConfig config=new WifiP2pConfig();config.deviceAddress=address;config.groupOwnerIntent=7;config.wps.setup=WpsInfo.PBC;groupRequested=true;
   p2p.stopPeerDiscovery(channel,null);p2p.connect(channel,config,action("Setujui koneksi Wi-Fi Direct di Android.",null));
  }catch(Exception e){events.status("Koneksi Wi-Fi Direct gagal.");}
 }
 void closeDirect(){
  if(receiver!=null){try{a.unregisterReceiver(receiver);}catch(Exception ignored){}receiver=null;}
  if(channel!=null){try{p2p.clearLocalServices(channel,null);p2p.clearServiceRequests(channel,null);p2p.stopPeerDiscovery(channel,null);if(groupRequested){p2p.cancelConnect(channel,null);p2p.removeGroup(channel,null);}}catch(Exception ignored){}try{if(Build.VERSION.SDK_INT>=27)channel.close();}catch(Exception ignored){}channel=null;}
  directStarted=false;groupRequested=false;groupNotified=false;
 }
 public void close(){
  if(closed)return;closed=true;generation++;closeDirect();
  if(reservation!=null){reservation.close();reservation=null;}
  if(callback!=null){try{cm.unregisterNetworkCallback(callback);}catch(Exception ignored){}callback=null;}network=null;
 }
}
