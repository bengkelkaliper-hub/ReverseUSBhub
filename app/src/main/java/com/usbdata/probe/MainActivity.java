package com.usbdata.probe;

import android.app.*;
import android.os.*;
import android.content.*;
import android.hardware.usb.*;
import android.graphics.Color;
import android.view.*;
import android.widget.*;
import java.io.*;
import java.nio.*;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.*;
import java.util.concurrent.*;
import java.util.concurrent.atomic.AtomicBoolean;

public class MainActivity extends Activity {
  private static final String PERM="com.usbdata.probe.PERMISSION";
  private static final int BLOCK=16383, COUNT=512, MAGIC=0x55534432, CONTROL=63;
  private final ExecutorService worker=Executors.newSingleThreadExecutor();
  private final AtomicBoolean busy=new AtomicBoolean();
  private volatile boolean cancelled;
  private volatile Closeable active;
  private UsbManager usb;
  private TextView log;
  private ScrollView scroll;
  private Button host,receiver;
  private volatile String mode="";
  private final BroadcastReceiver events=new BroadcastReceiver(){
    @Override public void onReceive(Context c,Intent i){
      if(PERM.equals(i.getAction())){
        if(!i.getBooleanExtra(UsbManager.EXTRA_PERMISSION_GRANTED,false)){note("USB permission callback denied or missing grant; tap again only after granting.");return;}
        if("host".equals(mode)) scanHost(); else if("accessory".equals(mode)) scanAccessory();
      } else if(UsbManager.ACTION_USB_ACCESSORY_DETACHED.equals(i.getAction()) && "accessory".equals(mode)) {
        stop(); note("Accessory disconnected");
      }
    }
  };
  @Override public void onCreate(Bundle state){
    super.onCreate(state); usb=(UsbManager)getSystemService(USB_SERVICE);
    LinearLayout root=new LinearLayout(this); root.setOrientation(1); root.setPadding(24,48,24,24); root.setBackgroundColor(0xff101722);
    TextView title=new TextView(this); title.setText("USBData  /  0.1.2"); title.setTextSize(26); title.setTextColor(0xff55e6a0); root.addView(title);
    TextView info=new TextView(this); info.setText("AOA cable probe • ~8 MiB each direction\nRedmi Pad 2 = HOST; Xiaomi 13T = ACCESSORY in tested topology. Hub storage is ignored. Start receiver after handshake. Keep screens awake."); info.setTextColor(Color.WHITE); root.addView(info);
    host=new Button(this);host.setText("HOST — Connect / benchmark");root.addView(host);host.setOnClickListener(v->scanHost());
    receiver=new Button(this);receiver.setText("ACCESSORY — Receive / benchmark");root.addView(receiver);receiver.setOnClickListener(v->scanAccessory());
    Button cancel=new Button(this);cancel.setText("Cancel / disconnect session");root.addView(cancel);cancel.setOnClickListener(v->stop());
    Button copy=new Button(this);copy.setText("Copy diagnostic log");root.addView(copy);copy.setOnClickListener(v->{android.content.ClipboardManager cm=(android.content.ClipboardManager)getSystemService(CLIPBOARD_SERVICE);cm.setPrimaryClip(ClipData.newPlainText("USBData",log.getText()));Toast.makeText(this,"Copied",Toast.LENGTH_SHORT).show();});
    scroll=new ScrollView(this);log=new TextView(this);log.setTextColor(0xffd6e4ef);log.setTextIsSelectable(true);scroll.addView(log);root.addView(scroll,new LinearLayout.LayoutParams(-1,0,1));setContentView(root);
    getWindow().addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
    IntentFilter filter=new IntentFilter(PERM);filter.addAction(UsbManager.ACTION_USB_ACCESSORY_DETACHED);
    if(Build.VERSION.SDK_INT>=33)registerReceiver(events,filter,Context.RECEIVER_NOT_EXPORTED);else registerReceiver(events,filter);
    note(Build.MANUFACTURER+" "+Build.MODEL+" / Android "+Build.VERSION.RELEASE);
    note("Host feature="+getPackageManager().hasSystemFeature("android.hardware.usb.host")+"; accessory feature="+getPackageManager().hasSystemFeature("android.hardware.usb.accessory"));
  }
  private void note(String s){runOnUiThread(()->{log.append(s+"\n");scroll.post(()->scroll.fullScroll(View.FOCUS_DOWN));});}
  private PendingIntent permission(){return PendingIntent.getBroadcast(this,0,new Intent(PERM).setPackage(getPackageName()),(Build.VERSION.SDK_INT>=31?PendingIntent.FLAG_MUTABLE:0));}
  private void stop(){cancelled=true;Closeable c=active;if(c!=null)new Thread(()->{try{c.close();}catch(Exception ignored){}}).start();note("Cancel requested");}
  private void start(String name,Task t){
    if(!busy.compareAndSet(false,true)){note("Session already active");return;}cancelled=false;mode=name;
    runOnUiThread(()->{host.setEnabled(false);receiver.setEnabled(false);});
    worker.execute(()->{try{t.run();}catch(Exception e){note((cancelled?"Cancelled: ":"ERROR: ")+e);note("Reset both sessions: unplug cable, reconnect, repeat handshake before retry.");}finally{Closeable c=active;active=null;if(c!=null)try{c.close();}catch(Exception ignored){}busy.set(false);runOnUiThread(()->{host.setEnabled(true);receiver.setEnabled(true);});}});
  }
  interface Task {void run() throws Exception;}
  private boolean aoa(UsbDevice d){return d.getVendorId()==0x18d1&&(d.getProductId()==0x2d00||d.getProductId()==0x2d01);}
  private boolean phoneCandidate(UsbDevice d){
    boolean mtp=false,adb=false,storage=false;
    for(int j=0;j<d.getInterfaceCount();j++){
      UsbInterface u=d.getInterface(j);
      int cl=u.getInterfaceClass(),sub=u.getInterfaceSubclass(),pr=u.getInterfaceProtocol();
      if(cl==8)storage=true;
      if(cl==6&&sub==1&&pr==1)mtp=true;
      if(cl==255&&sub==66&&pr==1)adb=true;
    }
    return !storage&&(mtp&&adb || (d.getVendorId()==0x2717&&mtp));
  }
  private void scanHost(){
    if(busy.get())return;mode="host";
    Collection<UsbDevice> ds=usb.getDeviceList().values();note("USB devices="+ds.size());
    List<UsbDevice> ready=new ArrayList<>(), peers=new ArrayList<>();
    for(UsbDevice candidate:ds){
      boolean accessoryMode=aoa(candidate), phone=phoneCandidate(candidate);
      note(String.format(Locale.US,"VID=%04x PID=%04x %s / %s [%s]",candidate.getVendorId(),candidate.getProductId(),candidate.getManufacturerName(),candidate.getProductName(),accessoryMode?"AOA":phone?"phone candidate":"ignored peripheral"));
      for(int j=0;j<candidate.getInterfaceCount();j++){
        UsbInterface u=candidate.getInterface(j);
        note(String.format(Locale.US,"  iface %d class=%02x subclass=%02x protocol=%02x endpoints=%d",u.getId(),u.getInterfaceClass(),u.getInterfaceSubclass(),u.getInterfaceProtocol(),u.getEndpointCount()));
      }
      if(accessoryMode)ready.add(candidate);else if(phone)peers.add(candidate);
    }
    if(ds.isEmpty()){note("No host-visible devices. If this phone is charging from the other, press HOST on the other device; this phone is DEVICE.");return;}
    if(ready.size()+peers.size()!=1){note("Expected exactly one PHONE candidate, not one total USB device. Candidates="+(ready.size()+peers.size())+". Disconnect additional phones, leave hub/storage attached.");return;}
    UsbDevice d=ready.isEmpty()?peers.get(0):ready.get(0);
    note(String.format(Locale.US,"SELECTED VID=%04x PID=%04x (%s)",d.getVendorId(),d.getProductId(),d.getProductName()));
    if(!usb.hasPermission(d)){usb.requestPermission(d,permission());return;}
    start("host",()->{
      UsbDeviceConnection conn=usb.openDevice(d);if(conn==null)throw new IOException("openDevice failed");active=conn::close;
      if(!aoa(d)){
        byte[] proto=new byte[2];int n=conn.controlTransfer(0xc0,51,0,0,proto,2,2000);
        if(n!=2)throw new IOException("AOA GET_PROTOCOL failed: "+n);
        int version=(proto[0]&255)|((proto[1]&255)<<8);note("AOA protocol="+version);if(version<1)throw new IOException("AOA unsupported");
        String[] ids={"USBData","PhoneBridge","USBData cable benchmark","0.1","https://example.invalid/usbdata","USBDataProbe"};
        for(int i=0;i<ids.length;i++){byte[] b=(ids[i]+"\0").getBytes(StandardCharsets.UTF_8);if(conn.controlTransfer(0x40,52,0,i,b,b.length,2000)!=b.length)throw new IOException("AOA string "+i+" failed");}
        int result=conn.controlTransfer(0x40,53,0,0,null,0,2000);
        if(result<0)throw new IOException("AOA START failed: "+result);note("AOA START result="+result+"; wait for re-enumeration. On the other phone tap ACCESSORY, then tap HOST here again.");return;
      }
      UsbInterface chosen=null;UsbEndpoint in=null,out=null;
      for(int j=0;j<d.getInterfaceCount();j++){UsbInterface u=d.getInterface(j);UsbEndpoint a=null,b=null;
        for(int k=0;k<u.getEndpointCount();k++){UsbEndpoint ep=u.getEndpoint(k);if(ep.getType()!=UsbConstants.USB_ENDPOINT_XFER_BULK)continue;if(ep.getDirection()==UsbConstants.USB_DIR_IN)a=ep;else b=ep;}
        if(a!=null&&b!=null&&u.getInterfaceClass()==255&&u.getInterfaceSubclass()==255){chosen=u;in=a;out=b;break;}
      }
      if(chosen==null||!conn.claimInterface(chosen,true))throw new IOException("Cannot claim AOA bulk interface");
      note("Bulk endpoints: IN="+in.getAddress()+" OUT="+out.getAddress()+" packet="+out.getMaxPacketSize());
      final UsbEndpoint fi=in,fo=out;
      try{benchmark(true,new Pipe(){public void send(byte[] b)throws IOException{bulk(conn,fo,b);}public void recv(byte[] b)throws IOException{bulk(conn,fi,b);}});}finally{conn.releaseInterface(chosen);}
    });
  }
  private void bulk(UsbDeviceConnection c,UsbEndpoint ep,byte[] b)throws IOException{
    int offset=0,zeros=0;
    long deadline=SystemClock.elapsedRealtime()+15000;
    while(offset<b.length){
      if(cancelled)throw new IOException("cancelled");
      int remaining=(int)(deadline-SystemClock.elapsedRealtime());
      if(remaining<=0)throw new IOException("bulk deadline ep="+ep.getAddress()+" offset="+offset+"/"+b.length);
      int n=c.bulkTransfer(ep,b,offset,b.length-offset,remaining);
      if(n<0)throw new IOException("bulk ep="+ep.getAddress()+" result="+n+" offset="+offset+"/"+b.length);
      if(n==0){
        if(ep.getDirection()!=UsbConstants.USB_DIR_IN||++zeros>32)throw new IOException("bulk no progress ep="+ep.getAddress()+" offset="+offset);
        if(zeros==1)note("USB IN zero-length completion skipped");
        continue;
      }
      if(n>b.length-offset)throw new IOException("Invalid USB completion length "+n);
      offset+=n;
    }
  }
  private void scanAccessory(){
    if(busy.get())return;mode="accessory";UsbAccessory[] a=usb.getAccessoryList();
    if(a==null||a.length!=1){note("No unique AOA accessory yet. Start HOST handshake first.");return;}
    UsbAccessory p=a[0];note("Accessory: "+p.getManufacturer()+" / "+p.getModel());
    if(!"USBData".equals(p.getManufacturer())||!"PhoneBridge".equals(p.getModel())){note("Not a USBData peer");return;}
    if(!usb.hasPermission(p)){usb.requestPermission(p,permission());return;}
    start("accessory",()->{
      ParcelFileDescriptor fd=usb.openAccessory(p);if(fd==null)throw new IOException("openAccessory failed");active=fd;
      FileInputStream in=new FileInputStream(fd.getFileDescriptor());FileOutputStream out=new FileOutputStream(fd.getFileDescriptor());
      note("Accessory ready — waiting for HOST benchmark");
      final Runnable timeout=()->{note("Accessory watchdog: cancel after 120 seconds");stop();};
      Handler h=new Handler(Looper.getMainLooper());h.postDelayed(timeout,120000);
      try{benchmark(false,new Pipe(){
        private final byte[] scratch=new byte[16384];
        private int pos=0,limit=0;
        public void send(byte[] b)throws IOException{if(cancelled)throw new IOException("cancelled");out.write(b);}
        public void recv(byte[] b)throws IOException{
          int o=0;
          while(o<b.length){
            if(cancelled)throw new IOException("cancelled");
            if(pos==limit){int n=in.read(scratch);if(n<0)throw new EOFException("Accessory read ended at "+o+"/"+b.length);if(n==0)throw new IOException("Accessory read made no progress");pos=0;limit=n;}
            int take=Math.min(limit-pos,b.length-o);System.arraycopy(scratch,pos,b,o,take);pos+=take;o+=take;
          }
        }
      });}finally{h.removeCallbacks(timeout);}
    });
  }
  interface Pipe{void send(byte[] b)throws IOException;void recv(byte[] b)throws IOException;}
  private void benchmark(boolean isHost,Pipe p)throws Exception{
    note("Session protocol 2: data frame="+BLOCK+" control="+CONTROL+" bytes; "+(isHost?"HOST":"ACCESSORY"));
    byte[] header=new byte[CONTROL];ByteBuffer.wrap(header).putInt(MAGIC).putInt(COUNT);
    if(isHost){p.send(header);p.recv(header);}else{p.recv(header);}
    ByteBuffer hb=ByteBuffer.wrap(header);
    if(hb.getInt()!=MAGIC||hb.getInt()!=COUNT)throw new IOException("Invalid protocol header");
    if(!isHost)p.send(header);
    note("Session header verified");
    byte[] block=new byte[BLOCK],expected=new byte[BLOCK];
    for(int phase=0;phase<2;phase++){
      boolean sending=isHost==(phase==0);note("Phase "+phase+" "+(sending?"TX":"RX")+" started");Random rng=new Random(12345L+phase);MessageDigest md=MessageDigest.getInstance("SHA-256");long start=System.nanoTime();
      for(int i=0;i<COUNT;i++){if(cancelled)throw new IOException("cancelled");rng.nextBytes(expected);
        if(sending){p.send(expected);md.update(expected);}else{p.recv(block);if(!Arrays.equals(block,expected))throw new IOException("Mismatch at phase "+phase+" block "+i);md.update(block);}
      }
      double sec=(System.nanoTime()-start)/1e9;byte[] digest=md.digest();StringBuilder hash=new StringBuilder();for(byte b:digest)hash.append(String.format(Locale.US,"%02x",b&255));
      note(String.format(Locale.US,"%s %.2f MB/s (%d bytes, %.2fs) SHA256=%s",sending?"TX":"RX",COUNT*(double)BLOCK/1e6/sec,COUNT*BLOCK,sec,hash));
      byte[] ack=new byte[CONTROL];
      if(sending){
        note("Phase "+phase+" awaiting receiver digest ACK");p.recv(ack);
        ByteBuffer a=ByteBuffer.wrap(ack);byte[] remote=new byte[32];
        if(a.getInt()!=MAGIC||a.getInt()!=phase)throw new IOException("Invalid ACK for phase "+phase);
        a.get(remote);if(!MessageDigest.isEqual(digest,remote))throw new IOException("Remote digest mismatch phase "+phase);
        note("Phase "+phase+" VERIFIED: remote SHA-256 matches");
      }else{
        ByteBuffer.wrap(ack).putInt(MAGIC).putInt(phase).put(digest);
        note("Phase "+phase+" sending digest ACK");p.send(ack);note("Phase "+phase+" digest ACK sent");
      }
    }
    note("PASS: bidirectional "+(BLOCK*COUNT)+" bytes per direction; deterministic payload and receiver SHA-256 ACK. Not a file-transfer test.");
  }
  @Override protected void onDestroy(){stop();unregisterReceiver(events);worker.shutdownNow();super.onDestroy();}
}
