package com.usbdata.probe;

import android.app.*;
import android.os.*;
import android.content.*;
import android.hardware.usb.*;
import android.net.Uri;
import android.provider.DocumentsContract;
import android.provider.OpenableColumns;
import android.database.Cursor;
import android.graphics.Color;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.graphics.drawable.RippleDrawable;
import android.content.res.ColorStateList;
import android.text.TextUtils;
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
  private Button host,receiver,pickFiles,pickFolder;
  private int uiMode=TransferEngine.SEND;
  private Button primary,benchmarkButton,toolsButton;
  private TextView linkTitle,linkDetail,modeTitle,speedLine,amountLine,diagnosticView;
  private LinearLayout transferCard;
  private final Runnable linkPoll=new Runnable(){public void run(){if(!destroyed){refreshLink();mainHandler.postDelayed(this,1500);}}};
  private CheckBox turbo;
  private TextView selection,progress;
  private ProgressBar bar;
  private final ArrayList<Uri> chosenFiles=new ArrayList<>();
  private final HashMap<Uri,String> chosenNames=new HashMap<>();
  private Map<Uri,String> sessionNames=Collections.emptyMap();
  private Uri folder;
  private int sessionMode=TransferEngine.BASELINE;
  private boolean sessionTurbo;
  private List<Uri> sessionFiles=Collections.emptyList();
  private Uri sessionFolder;
  private volatile long lastIo;
  private volatile boolean destroyed;
  private final Handler mainHandler=new Handler(Looper.getMainLooper());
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
    buildUi();
    refreshLink();mainHandler.postDelayed(linkPoll,1500);
    getWindow().addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
    IntentFilter filter=new IntentFilter(PERM);filter.addAction(UsbManager.ACTION_USB_ACCESSORY_DETACHED);
    if(Build.VERSION.SDK_INT>=33)registerReceiver(events,filter,Context.RECEIVER_NOT_EXPORTED);else registerReceiver(events,filter);
    note(Build.MANUFACTURER+" "+Build.MODEL+" / Android "+Build.VERSION.RELEASE);
    note("Host feature="+getPackageManager().hasSystemFeature("android.hardware.usb.host")+"; accessory feature="+getPackageManager().hasSystemFeature("android.hardware.usb.accessory"));
  }
  // UI only: no dependency, animation loop, or change to USB framing.
  private static final int BLUE=0xff1764ed, DARK=0xff10254b, MUTED=0xff62748d,
      BG=0xfff1f5fb, WHITE=0xffffffff, GREEN=0xff087f66, PALE=0xffe9f1ff;
  private int dp(float v){return Math.round(v*getResources().getDisplayMetrics().density);}
  private GradientDrawable rounded(int color,int radius){
    GradientDrawable d=new GradientDrawable();d.setColor(color);d.setCornerRadius(dp(radius));return d;
  }
  private GradientDrawable gradient(int from,int to,int radius){
    GradientDrawable d=new GradientDrawable(GradientDrawable.Orientation.TL_BR,new int[]{from,to});d.setCornerRadius(dp(radius));return d;
  }
  private TextView txt(String value,int sp,int color,boolean strong){
    TextView t=new TextView(this);t.setText(value);t.setTextSize(sp);t.setTextColor(color);
    if(strong)t.setTypeface(Typeface.create("sans-serif-medium",Typeface.NORMAL));return t;
  }
  private LinearLayout column(){LinearLayout l=new LinearLayout(this);l.setOrientation(LinearLayout.VERTICAL);return l;}
  private LinearLayout row(){LinearLayout l=new LinearLayout(this);l.setOrientation(LinearLayout.HORIZONTAL);l.setGravity(Gravity.CENTER_VERTICAL);return l;}
  private void add(LinearLayout parent,View v,int top){
    LinearLayout.LayoutParams p=new LinearLayout.LayoutParams(-1,-2);p.topMargin=dp(top);parent.addView(v,p);
  }
  private void weight(LinearLayout parent,View v,int gap){
    LinearLayout.LayoutParams p=new LinearLayout.LayoutParams(0,-2,1);p.leftMargin=dp(gap);parent.addView(v,p);
  }
  private void pad(View v,int p){v.setPadding(dp(p),dp(p),dp(p),dp(p));}
  private LinearLayout panel(LinearLayout parent,int top){
    LinearLayout l=column();l.setBackground(rounded(WHITE,22));pad(l,18);add(parent,l,top);return l;
  }
  private Button action(String label,int bg,int fg,int minHeight){
    Button b=new Button(this);b.setText(label);b.setTextSize(15);b.setTextColor(fg);b.setAllCaps(false);
    b.setTypeface(Typeface.create("sans-serif-medium",Typeface.NORMAL));b.setMinHeight(dp(minHeight));b.setMinimumHeight(dp(minHeight));b.setPadding(dp(12),dp(10),dp(12),dp(10));
    b.setBackground(new RippleDrawable(ColorStateList.valueOf(0x22000000),rounded(bg,16),null));
    b.setStateListAnimator(null);return b;
  }
  private void pick(boolean send){
    if(busy.get())return;
    Intent i;
    if(send){startActivityForResult(new Intent(this,PickerActivity.class),102);return;}
    else{i=new Intent(Intent.ACTION_OPEN_DOCUMENT_TREE);i.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION|Intent.FLAG_GRANT_WRITE_URI_PERMISSION);}
    startActivityForResult(i,send?100:101);
  }
  private void buildUi(){
    getWindow().setStatusBarColor(0xff1249bf);getWindow().setNavigationBarColor(BG);
    getWindow().getDecorView().setSystemUiVisibility(View.SYSTEM_UI_FLAG_LIGHT_NAVIGATION_BAR);
    LinearLayout root=column();root.setBackgroundColor(BG);
    root.setOnApplyWindowInsetsListener((v,insets)->{
      if(Build.VERSION.SDK_INT>=30){android.graphics.Insets i=insets.getInsets(WindowInsets.Type.systemBars()|WindowInsets.Type.displayCutout());v.setPadding(i.left,i.top,i.right,i.bottom);}
      else v.setPadding(insets.getSystemWindowInsetLeft(),insets.getSystemWindowInsetTop(),insets.getSystemWindowInsetRight(),insets.getSystemWindowInsetBottom());
      return insets;
    });
    ScrollView page=new ScrollView(this);page.setFillViewport(true);page.setClipToPadding(false);page.setVerticalScrollBarEnabled(false);
    root.addView(page,new LinearLayout.LayoutParams(-1,-1));
    LinearLayout content=column();page.addView(content,new ScrollView.LayoutParams(-1,-2));
    LinearLayout hero=column();hero.setBackground(gradient(0xff1249bf,0xff2688ff,0));hero.setPadding(dp(22),dp(22),dp(22),dp(26));add(content,hero,0);
    LinearLayout top=row();
    LinearLayout brand=column();add(brand,txt("USBData",29,WHITE,true),0);add(brand,txt("Berbagi file lewat kabel",13,0xffd6e7ff,false),3);
    top.addView(brand,new LinearLayout.LayoutParams(0,-2,1));
    toolsButton=action("⚙",0xff3579e9,WHITE,48);toolsButton.setContentDescription("Pengaturan dan diagnostik");toolsButton.setOnClickListener(v->showTools());top.addView(toolsButton,new LinearLayout.LayoutParams(dp(48),dp(48)));add(hero,top,0);
    LinearLayout connection=column();connection.setBackground(rounded(0xff0d45b5,18));pad(connection,16);
    linkTitle=txt("Mencari perangkat",17,WHITE,true);linkDetail=txt("Sambungkan kabel USB ke perangkat lain.",12,0xffd6e7ff,false);add(connection,linkTitle,0);add(connection,linkDetail,6);add(hero,connection,20);
    LinearLayout body=column();body.setPadding(dp(16),dp(16),dp(16),dp(20));add(content,body,0);
    add(body,txt("Bagikan sekarang",19,DARK,true),0);
    LinearLayout actions=row();
    pickFiles=action("↑\nKirim",BLUE,WHITE,108);pickFiles.setTextSize(23);pickFiles.setContentDescription("Kirim file, buka pemilih file");pickFiles.setOnClickListener(v->pick(true));weight(actions,pickFiles,0);
    pickFolder=action("↓\nTerima",GREEN,WHITE,108);pickFolder.setTextSize(23);pickFolder.setContentDescription("Terima file, pilih folder tujuan");pickFolder.setOnClickListener(v->pick(false));weight(actions,pickFolder,10);add(body,actions,12);
    LinearLayout setup=panel(body,14);
    modeTitle=txt("Kirim file",19,DARK,true);add(setup,modeTitle,0);
    selection=txt("Pilih satu atau beberapa file untuk dikirim.",14,MUTED,false);add(setup,selection,8);
    primary=action("Hubungkan & mulai",BLUE,WHITE,52);primary.setOnClickListener(v->autoStart());add(setup,primary,14);
    LinearLayout roles=row();
    host=action("HOST",PALE,BLUE,42);host.setOnClickListener(v->scanHost());weight(roles,host,0);
    receiver=action("ACCESSORY",PALE,BLUE,42);receiver.setOnClickListener(v->scanAccessory());weight(roles,receiver,8);
    add(setup,roles,8);add(setup,txt("Pilih peran manual jika koneksi otomatis belum terdeteksi.",11,MUTED,false),8);
    transferCard=panel(body,14);add(transferCard,txt("Transfer",18,DARK,true),0);
    progress=txt("Siap",14,MUTED,false);progress.setMaxLines(3);progress.setEllipsize(TextUtils.TruncateAt.END);add(transferCard,progress,8);
    speedLine=txt("— MB/s",30,BLUE,true);add(transferCard,speedLine,10);
    bar=new ProgressBar(this,null,android.R.attr.progressBarStyleHorizontal);bar.setMax(1000);bar.setProgressTintList(ColorStateList.valueOf(BLUE));bar.setProgressBackgroundTintList(ColorStateList.valueOf(0xffdce7f7));add(transferCard,bar,10);
    amountLine=txt("Belum ada transfer",12,MUTED,false);add(transferCard,amountLine,6);
    Button cancel=action("Batalkan sesi",0xffffe9e9,0xffa62129,44);cancel.setOnClickListener(v->stop());add(transferCard,cancel,12);
    LinearLayout extras=panel(body,14);add(extras,txt("Performa",18,DARK,true),0);
    turbo=new CheckBox(this);turbo.setText("Turbo USB (HOST)");turbo.setTextColor(DARK);turbo.setTextSize(15);turbo.setButtonTintList(ColorStateList.valueOf(BLUE));add(extras,turbo,5);
    add(extras,txt("Antrean asinkron eksperimental. Matikan jika transfer gagal.",12,MUTED,false),0);
    benchmarkButton=action("Uji kecepatan  ›",PALE,BLUE,46);benchmarkButton.setOnClickListener(v->showBenchmark());add(extras,benchmarkButton,12);
    Button diagnostics=action("Aktivitas & log  ›",PALE,BLUE,46);diagnostics.setOnClickListener(v->showLogs());add(extras,diagnostics,8);
    TextView foot=txt("USBData 0.2.2   •   Offline   •   SHA-256",12,MUTED,false);foot.setGravity(Gravity.CENTER);add(body,foot,18);
    log=new TextView(this);log.setTextIsSelectable(true);setContentView(root);root.requestApplyInsets();
    updateSelection();
  }
  private void updateSelection(){
    if(uiMode==TransferEngine.SEND){modeTitle.setText("Kirim file");selection.setText(chosenFiles.isEmpty()?"Pilih file untuk dikirim.":chosenFiles.size()+" file dipilih • siap dikirim");}
    else if(uiMode==TransferEngine.RECEIVE){modeTitle.setText("Terima file");selection.setText(folder==null?"Pilih folder penyimpanan.":"Folder tujuan dipilih • siap menerima");}
    else{modeTitle.setText(uiMode==TransferEngine.FAST?"Fast benchmark":"Baseline benchmark");selection.setText("Pilih jenis benchmark yang sama di kedua perangkat.");}
    primary.setText(uiMode==TransferEngine.SEND?"Mulai kirim":uiMode==TransferEngine.RECEIVE?"Siap menerima":"Mulai benchmark");
  }
  private boolean ownAccessory(){
    UsbAccessory[] list=usb.getAccessoryList();if(list!=null)for(UsbAccessory p:list)if("USBData".equals(p.getManufacturer())&&"PhoneBridge".equals(p.getModel()))return true;return false;
  }
  private int hostCandidates(){int n=0;for(UsbDevice d:usb.getDeviceList().values())if(aoa(d)||phoneCandidate(d))n++;return n;}
  private void refreshLink(){
    try{
      if(ownAccessory()){linkTitle.setText("● USB accessory tersedia");linkDetail.setText("Peran ACCESSORY • USBData PhoneBridge");}
      else{int n=hostCandidates();linkTitle.setText(n==1?"● Perangkat USB ditemukan":n>1?"Beberapa perangkat USB ditemukan":"○ Belum ada pasangan USBData");
        linkDetail.setText(n==1?"Peran HOST • siap negosiasi":n>1?"Sambungkan hanya satu HP target.":"Sambungkan kabel; pada HOST mulai handshake.");}
    }catch(Exception e){linkTitle.setText("Status USB tidak tersedia");linkDetail.setText("Gunakan tombol peran manual.");}
  }
  private void autoStart(){
    if(busy.get())return;
    if(uiMode==TransferEngine.SEND&&chosenFiles.isEmpty()){pick(true);return;}
    if(uiMode==TransferEngine.RECEIVE&&folder==null){pick(false);return;}
    if(ownAccessory()){scanAccessory();return;}
    if(hostCandidates()==1){scanHost();return;}
    new AlertDialog.Builder(this).setTitle("Pilih peran USB").setMessage("Belum ada satu pasangan terdeteksi. HOST memulai handshake; ACCESSORY menunggu setelah handshake.")
      .setPositiveButton("HOST",(d,w)->scanHost()).setNegativeButton("ACCESSORY",(d,w)->scanAccessory()).setNeutralButton("Batal",null).show();
  }
  private void showBenchmark(){
    if(busy.get())return;
    new AlertDialog.Builder(this).setTitle("Uji kecepatan USB").setItems(new String[]{"Baseline • 8 MiB","Fast • 64 MiB"},(d,w)->{uiMode=w==0?TransferEngine.BASELINE:TransferEngine.FAST;updateSelection();}).setNegativeButton("Batal",null).show();
  }
  private void showTools(){
    new AlertDialog.Builder(this).setTitle("USBData 0.2.2").setItems(new String[]{"Aktivitas & diagnostik","Panduan koneksi"},(d,w)->{
      if(w==0)showLogs();else new AlertDialog.Builder(this).setTitle("Panduan koneksi").setMessage("1. Pilih Kirim dan file pada pengirim.\n2. Pilih Terima dan folder pada penerima.\n3. Mulai pada HOST untuk handshake.\n4. Mulai pada ACCESSORY, lalu mulai kembali pada HOST.\nUntuk konfigurasi Goobox: tablet HOST, HP ACCESSORY. Arah kirim tidak bergantung pada peran USB.").setPositiveButton("OK",null).show();
    }).setNegativeButton("Tutup",null).show();
  }
  private void showLogs(){
    ScrollView sc=new ScrollView(this);TextView t=txt(log.getText().toString(),12,DARK,false);pad(t,14);t.setTextIsSelectable(true);t.setTypeface(Typeface.MONOSPACE);sc.addView(t);diagnosticView=t;
    AlertDialog dialog=new AlertDialog.Builder(this).setTitle("Aktivitas & diagnostik").setView(sc)
      .setPositiveButton("Salin log",(d,w)->{android.content.ClipboardManager cm=(android.content.ClipboardManager)getSystemService(CLIPBOARD_SERVICE);cm.setPrimaryClip(ClipData.newPlainText("USBData",log.getText()));Toast.makeText(this,"Log disalin",Toast.LENGTH_SHORT).show();})
      .setNegativeButton("Tutup",null).create();dialog.setOnDismissListener(d->diagnosticView=null);dialog.show();
  }
  private String amount(long n){
    if(n>=1000000000L)return String.format(Locale.US,"%.2f GB",n/1e9);
    if(n>=1000000L)return String.format(Locale.US,"%.2f MB",n/1e6);
    return n+" B";
  }
  @Override protected void onActivityResult(int request,int result,Intent data){
    super.onActivityResult(request,result,data);
    if(result!=RESULT_OK||data==null||busy.get())return;
    if(request==102){
      ArrayList<String> sources=data.getStringArrayListExtra("sources"),names=data.getStringArrayListExtra("names");
      if(sources==null||names==null||sources.size()!=names.size()||sources.isEmpty()||sources.size()>TransferEngine.MAX_FILES)return;
      chosenFiles.clear();chosenNames.clear();
      for(int j=0;j<sources.size();j++){Uri u=Uri.parse(sources.get(j));if(!"content".equals(u.getScheme())&&!"file".equals(u.getScheme()))continue;chosenFiles.add(u);chosenNames.put(u,names.get(j));}
      uiMode=TransferEngine.SEND;
    }else if(request==100){
      LinkedHashSet<Uri> list=new LinkedHashSet<>();
      if(data.getClipData()!=null)for(int i=0;i<data.getClipData().getItemCount();i++)list.add(data.getClipData().getItemAt(i).getUri());
      else if(data.getData()!=null)list.add(data.getData());
      if(list.size()>TransferEngine.MAX_FILES){note("Select at most 100 files");return;}
      chosenFiles.clear();chosenNames.clear();chosenFiles.addAll(list);uiMode=TransferEngine.SEND;
    }else if(request==101&&data.getData()!=null){folder=data.getData();uiMode=TransferEngine.RECEIVE;}
    updateSelection();
  }
  private boolean prepare(){
    sessionMode=uiMode;sessionTurbo=turbo.isChecked()&&sessionMode!=TransferEngine.BASELINE;
    sessionFiles=new ArrayList<>(chosenFiles);sessionNames=new HashMap<>(chosenNames);sessionFolder=folder;
    if(sessionMode==TransferEngine.SEND&&sessionFiles.isEmpty()){note("Select files first");return false;}
    if(sessionMode==TransferEngine.RECEIVE&&sessionFolder==null){note("Select a receive folder first");return false;}
    return true;
  }
  private void controls(boolean enabled){
    host.setEnabled(enabled);receiver.setEnabled(enabled);primary.setEnabled(enabled);benchmarkButton.setEnabled(enabled);turbo.setEnabled(enabled);pickFiles.setEnabled(enabled);pickFolder.setEnabled(enabled);
  }
  private void touch(){lastIo=SystemClock.elapsedRealtime();}
  private void runProtocol(boolean isHost,TransferEngine.Wire pipe)throws Exception{
    touch();final int selected=TransferEngine.negotiate(pipe,isHost,sessionMode);
    note("Protocol 3 negotiation OK; mode="+selected+"; turbo="+(isHost&&sessionTurbo));
    TransferEngine.Monitor monitor=new TransferEngine.Monitor(){
      public void log(String s){note(s);}
      public void check()throws IOException{if(cancelled||destroyed)throw new IOException("Cancelled");}
      public void progress(String name,long done,long total,long start){
        double sec=Math.max(.001,(System.nanoTime()-start)/1e9),rate=done/1e6/sec;
        double eta=rate>0?(total-done)/1e6/rate:0;
        runOnUiThread(()->{bar.setProgress(total==0?1000:(int)(done*1000.0/total));progress.setText(name+"  •  "+String.format(Locale.US,"%.1f%%",total==0?100:done*100.0/total));speedLine.setText(String.format(Locale.US,"%.2f MB/s",rate));amountLine.setText(amount(done)+" / "+amount(total)+"  •  ETA "+Math.round(eta)+" dtk");});
      }
    };
    if(selected==TransferEngine.BASELINE)benchmark(isHost,pipe);
    else if(selected==TransferEngine.FAST)TransferEngine.fast(pipe,isHost,monitor);
    else TransferEngine.files(pipe,selected,new AndroidStorage(),monitor);
  }
  private final class AndroidStorage implements TransferEngine.Storage{
    public int count(){return sessionFiles.size();}
    public TransferEngine.Source open(int index)throws IOException{
      Uri u=sessionFiles.get(index);String name=null;long size=-1;
      boolean apk="file".equals(u.getScheme());
      File local=apk?new File(u.getPath()):null;
      if(apk){if(!local.isFile()||!local.canRead()||!local.getName().endsWith(".apk"))throw new IOException("APK no longer accessible");name=sessionNames.get(u);size=local.length();}
      else try(Cursor c=getContentResolver().query(u,new String[]{OpenableColumns.DISPLAY_NAME,OpenableColumns.SIZE},null,null,null)){
        if(c!=null&&c.moveToFirst()){name=c.getString(0);if(!c.isNull(1))size=c.getLong(1);}
      }
      TransferEngine.safeName(name);
      if(size<0||size>TransferEngine.MAX_SIZE)throw new IOException("File provider must expose a valid size");
      InputStream raw=apk?new FileInputStream(local):getContentResolver().openInputStream(u);if(raw==null)throw new IOException("Cannot open source");
      final String fileName=name;final long length=size;final InputStream in=new BufferedInputStream(raw,256*1024);
      return new TransferEngine.Source(){public String name(){return fileName;}public long length(){return length;}public InputStream stream(){return in;}public void close()throws IOException{in.close();}};
    }
    public TransferEngine.Target create(String name,long size)throws IOException{
      Uri parent=DocumentsContract.buildDocumentUriUsingTree(sessionFolder,DocumentsContract.getTreeDocumentId(sessionFolder));
      Uri doc=DocumentsContract.createDocument(getContentResolver(),parent,"application/octet-stream",name+".usbdata-part-"+UUID.randomUUID().toString().substring(0,8));
      if(doc==null)throw new IOException("Cannot create destination");
      try{
        OutputStream raw=getContentResolver().openOutputStream(doc,"w");if(raw==null)throw new IOException("Cannot open destination");
        OutputStream out=new BufferedOutputStream(raw,256*1024);
        return new TransferEngine.Target(){
          private boolean closed=false;
          public OutputStream stream(){return out;}
          public void close()throws IOException{if(!closed){closed=true;out.close();}}
          public void commit()throws IOException{
            Uri renamed=DocumentsContract.renameDocument(getContentResolver(),doc,name);
            if(renamed==null)throw new IOException("Folder provider cannot rename temporary file");
            note("Saved in selected folder: "+renamed.getLastPathSegment());
          }
          public void abort(){try{close();}catch(Exception ignored){}try{if(!DocumentsContract.deleteDocument(getContentResolver(),doc))note("Cleanup failed: remove .usbdata-part manually");}catch(Exception e){note("Cleanup failed: remove .usbdata-part manually");}}
        };
      }catch(Exception e){try{DocumentsContract.deleteDocument(getContentResolver(),doc);}catch(Exception ignored){}throw new IOException("Destination open failed",e);}
    }
  }
  private void note(String s){runOnUiThread(()->{
    log.append(s+"\n");if(log.length()>160000)log.setText(log.getText().subSequence(log.length()-120000,log.length()));
    if(diagnosticView!=null)diagnosticView.setText(log.getText());
    if(s.startsWith("AOA START result="))progress.setText("Handshake berhasil. Mulai ACCESSORY, lalu HOST lagi.");
    else if(s.startsWith("Accessory ready"))progress.setText("Menunggu HOST memulai sesi");
    else if(s.startsWith("Protocol 3 negotiation OK"))progress.setText("Terhubung • sesi berlangsung");
    else if(s.startsWith("PASS:")){progress.setText("Selesai • SHA-256 terverifikasi");bar.setProgress(1000);if(sessionMode==TransferEngine.BASELINE)amountLine.setText("Benchmark dua arah selesai");}
    else if(s.startsWith("ERROR:")||s.startsWith("Cancelled:")||s.startsWith("Cancel requested"))progress.setText(s.startsWith("ERROR:")?"Transfer gagal • buka log":"Sesi dibatalkan");
    else if(s.startsWith("No host-visible")||s.startsWith("No unique AOA")||s.startsWith("Expected exactly one")||s.startsWith("USB permission callback"))progress.setText(s);
  });}
  private PendingIntent permission(){return PendingIntent.getBroadcast(this,0,new Intent(PERM).setPackage(getPackageName()),(Build.VERSION.SDK_INT>=31?PendingIntent.FLAG_MUTABLE:0));}
  private void stop(){cancelled=true;Closeable c=active;if(c!=null)new Thread(()->{try{c.close();}catch(Exception ignored){}}).start();note("Cancel requested");}
  private void start(String name,Task t){
    if(!busy.compareAndSet(false,true)){note("Session already active");return;}cancelled=false;mode=name;touch();
    runOnUiThread(()->{controls(false);bar.setProgress(0);progress.setText("Menghubungkan…");speedLine.setText("— MB/s");amountLine.setText("Menyiapkan sesi");});
    worker.execute(()->{try{t.run();}catch(Exception e){note((cancelled?"Cancelled: ":"ERROR: ")+e);note("Reset both sessions: unplug cable, reconnect, repeat handshake before retry.");}finally{Closeable c=active;active=null;if(c!=null)try{c.close();}catch(Exception ignored){}busy.set(false);runOnUiThread(()->{if(!destroyed)controls(true);});}});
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
    if(busy.get()||!prepare())return;mode="host";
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
      try{runProtocol(true,new TransferEngine.Wire(){
        public void send(byte[] b)throws IOException{bulk(conn,fo,b);}
        public void recv(byte[] b)throws IOException{bulk(conn,fi,b);}
        public void batch(byte[][] b,int count,boolean tx)throws IOException{
          if(!sessionTurbo){TransferEngine.Wire.super.batch(b,count,tx);return;}
          asyncBatch(conn,tx?fo:fi,b,count,tx);
        }
      });}finally{closePool();conn.releaseInterface(chosen);}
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
      offset+=n;touch();
    }
  }
  private void asyncBatch(UsbDeviceConnection conn,UsbEndpoint ep,byte[][] data,int count,boolean tx)throws IOException{
    // Direct buffers and requests are reused for the whole session via a lazily created pool.
    if(asyncPool==null||asyncEndpoint!=ep){
      closePool();asyncEndpoint=ep;asyncPool=new UsbRequest[TransferEngine.DEPTH];asyncBuffers=new ByteBuffer[TransferEngine.DEPTH];
      for(int i=0;i<asyncPool.length;i++){
        asyncPool[i]=new UsbRequest();if(!asyncPool[i].initialize(conn,ep))throw new IOException("Turbo initialize failed");
        asyncBuffers[i]=ByteBuffer.allocateDirect(TransferEngine.FRAME);
      }
    }
    boolean[] completed=new boolean[count];
    try{
      for(int i=0;i<count;i++){
        if(cancelled)throw new IOException("Cancelled");
        ByteBuffer b=asyncBuffers[i];b.clear();if(tx){b.put(data[i]);b.flip();}
        if(!asyncPool[i].queue(b))throw new IOException("Turbo queue failed");
      }
      long deadline=SystemClock.elapsedRealtime()+15000;
      for(int i=0;i<count;i++){
        long timeout=deadline-SystemClock.elapsedRealtime();if(timeout<=0)throw new IOException("Turbo deadline");
        UsbRequest r=conn.requestWait(timeout);int slot=-1;
        for(int j=0;j<count;j++)if(asyncPool[j]==r){slot=j;break;}
        if(slot<0||completed[slot])throw new IOException("Unexpected Turbo completion");
        ByteBuffer b=asyncBuffers[slot];
        if(b.position()!=TransferEngine.FRAME)throw new IOException("Turbo short/zero completion: "+b.position()+"; reset session and use Stable");
        completed[slot]=true;if(!tx){b.flip();b.get(data[slot]);}touch();
      }
    }catch(Exception e){
      for(UsbRequest r:asyncPool)if(r!=null)try{r.cancel();}catch(Exception ignored){}
      throw new IOException("Turbo batch aborted; no automatic replay: "+e,e);
    }
  }
  private UsbRequest[] asyncPool;
  private ByteBuffer[] asyncBuffers;
  private UsbEndpoint asyncEndpoint;
  private void closePool(){
    if(asyncPool!=null)for(UsbRequest r:asyncPool)if(r!=null)try{r.close();}catch(Exception ignored){}
    asyncPool=null;asyncBuffers=null;asyncEndpoint=null;
  }
  private void scanAccessory(){
    if(busy.get()||!prepare())return;mode="accessory";UsbAccessory[] a=usb.getAccessoryList();
    if(a==null||a.length!=1){note("No unique AOA accessory yet. Start HOST handshake first.");return;}
    UsbAccessory p=a[0];note("Accessory: "+p.getManufacturer()+" / "+p.getModel());
    if(!"USBData".equals(p.getManufacturer())||!"PhoneBridge".equals(p.getModel())){note("Not a USBData peer");return;}
    if(!usb.hasPermission(p)){usb.requestPermission(p,permission());return;}
    start("accessory",()->{
      ParcelFileDescriptor fd=usb.openAccessory(p);if(fd==null)throw new IOException("openAccessory failed");active=fd;
      FileInputStream in=new FileInputStream(fd.getFileDescriptor());FileOutputStream out=new FileOutputStream(fd.getFileDescriptor());
      note("Accessory ready — waiting for HOST benchmark");
      final Runnable timeout=new Runnable(){public void run(){
        if(!busy.get()||cancelled)return;
        if(SystemClock.elapsedRealtime()-lastIo>120000){note("Accessory idle watchdog: 120 seconds");stop();}
        else mainHandler.postDelayed(this,5000);
      }};mainHandler.postDelayed(timeout,5000);
      try{runProtocol(false,new TransferEngine.Wire(){
        private final byte[] scratch=new byte[16384];
        private int pos=0,limit=0;
        public void send(byte[] b)throws IOException{if(cancelled)throw new IOException("cancelled");out.write(b);touch();}
        public void recv(byte[] b)throws IOException{
          int o=0;
          while(o<b.length){
            if(cancelled)throw new IOException("cancelled");
            if(pos==limit){int n=in.read(scratch);if(n<0)throw new EOFException("Accessory read ended at "+o+"/"+b.length);if(n==0)throw new IOException("Accessory read made no progress");pos=0;limit=n;touch();}
            int take=Math.min(limit-pos,b.length-o);System.arraycopy(scratch,pos,b,o,take);pos+=take;o+=take;
          }
        }
      });}finally{mainHandler.removeCallbacks(timeout);}
    });
  }
  private void benchmark(boolean isHost,TransferEngine.Wire p)throws Exception{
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
  @Override protected void onDestroy(){destroyed=true;mainHandler.removeCallbacks(linkPoll);stop();unregisterReceiver(events);worker.shutdownNow();super.onDestroy();}
}
