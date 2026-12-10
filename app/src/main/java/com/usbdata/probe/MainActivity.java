package com.usbdata.probe;

import android.app.*;
import android.os.*;
import android.content.*;
import android.hardware.usb.*;
import android.net.Uri;
import android.provider.DocumentsContract;
import android.provider.MediaStore;
import android.webkit.MimeTypeMap;
import android.content.pm.PackageManager;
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
import java.net.InetAddress;
import java.net.Inet4Address;
import java.net.InetSocketAddress;
import java.net.NetworkInterface;
import java.net.ServerSocket;
import java.net.Socket;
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
  private LinearLayout transferCard,queuePanel,homeScreen,connectScreen,monitorScreen;
  private ScrollView pageScroll;
  private TextView screenTitle,connectStatus,queueSummary;
  private Button addMore,reconnect,homeResume,openReceivedFolder;
  private final Map<Integer,String> receivedLocators=new HashMap<>();
  private int currentScreen=0;
  private boolean negotiated;
  private boolean sessionFailed;
  private double activeRate;
  private static final int HOME=0,CONNECT=1,MONITOR=2;
  private UUID queueId=UUID.randomUUID(),shownBatch;
  private final ConcurrentHashMap<Integer,Long> queueActions=new ConcurrentHashMap<>();
  private final Map<Integer,QueueRow> queueRows=new LinkedHashMap<>();
  private final Set<Integer> completedRows=new HashSet<>();
  private final class QueueRow {TextView name,detail,speed;ProgressBar progress;Button pause,remove,open,openOther;long done,total=-1;double rate;String state="Antrean";}
  private final Runnable linkPoll=new Runnable(){public void run(){if(!destroyed){refreshLink();mainHandler.postDelayed(this,1500);}}};
  private Spinner performance,transport;
  private LinearLayout usbOptions,wirelessOptions;
  private TextView pairingDisplay,wirelessHelp;
  private EditText pairingInput;
  private Button copyPairing,networkSettings,stopWaiting;
  private String visiblePairing="";
  private LocalDiscovery discovery;
  private LocalNetwork localNetwork;
  private LinearLayout peerList,manualOptions;
  private TextView discoverStatus,radar,hotspotInfo;
  private Button hotspotButton,joinButton,directButton,manualButton;
  private boolean manualMode,discovering,directMode;
  private boolean scanningQr;
  private volatile boolean lanTimedOut;
  private HotspotCode hotspotQr,pendingQr;
  private ImageView hotspotQrView;
  private Button scanQr;
  private final Runnable fallbackTimer=()->smartFallback();
  private int radarPhase;
  private final Map<String,View> peerButtons=new LinkedHashMap<>();
  private final Runnable radarTick=new Runnable(){public void run(){if(destroyed||!discovering)return;radar.setText(new String[]{"◉  ·  ·","·  ◉  ·","·  ·  ◉"}[radarPhase++%3]);mainHandler.postDelayed(this,450);}};
  private final java.util.concurrent.atomic.AtomicReference<CompletableFuture<Boolean>> pendingApproval=new java.util.concurrent.atomic.AtomicReference<>();
  private AlertDialog approvalDialog;
  private boolean autoStarted;
  private int sessionPerformance;
  private int adaptiveDepth=4, tuneWindows=0, bestDepth=4;
  private double bestRate=0, trialRate=0;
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
    buildUi();restoreQueue();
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
    if(send){startActivityForResult(new Intent(this,PickerActivity.class),102);return;}
    uiMode=TransferEngine.RECEIVE;clearQueueViews();updateSelection();showScreen(CONNECT);
  }
  private void showScreen(int screen){
    currentScreen=screen;
    if(screen!=CONNECT){closeDiscovery();autoStarted=false;}
    homeScreen.setVisibility(screen==HOME?View.VISIBLE:View.GONE);
    connectScreen.setVisibility(screen==CONNECT?View.VISIBLE:View.GONE);
    monitorScreen.setVisibility(screen==MONITOR?View.VISIBLE:View.GONE);
    screenTitle.setText(screen==HOME?"ShareC":screen==CONNECT?"Sambungkan perangkat":uiMode==TransferEngine.SEND?"Mengirim file":uiMode==TransferEngine.RECEIVE?"Menerima file":"Uji kecepatan");
    homeResume.setVisibility(chosenFiles.isEmpty()?View.GONE:View.VISIBLE);
    addMore.setVisibility(uiMode==TransferEngine.SEND?View.VISIBLE:View.GONE);
    openReceivedFolder.setVisibility(uiMode==TransferEngine.RECEIVE?View.VISIBLE:View.GONE);
    queuePanel.setVisibility(uiMode==TransferEngine.SEND||uiMode==TransferEngine.RECEIVE?View.VISIBLE:View.GONE);
    reconnect.setVisibility(!busy.get()?View.VISIBLE:View.GONE);
    if(screen==CONNECT){updateConnectionUi();mainHandler.post(()->maybeAutoDiscover());}
    pageScroll.post(()->pageScroll.scrollTo(0,0));
  }
  @Override public void onBackPressed(){
    if(busy.get()){new AlertDialog.Builder(this).setTitle("Transfer masih berjalan").setMessage("Tetap di monitoring atau hentikan sesi. Checkpoint yang sudah diakui tetap tersimpan.").setPositiveButton("Tetap",null).setNegativeButton("Hentikan",(d,w)->stop()).show();return;}
    if(currentScreen==MONITOR){showScreen(CONNECT);return;}if(currentScreen==CONNECT){closeLocalNetwork();manualMode=false;showScreen(HOME);return;}super.onBackPressed();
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
    LinearLayout top=row();top.setBackgroundColor(BLUE);pad(top,12);
    Button back=action("‹",0xff3579e9,WHITE,44);back.setContentDescription("Kembali");back.setOnClickListener(v->onBackPressed());top.addView(back,new LinearLayout.LayoutParams(dp(44),dp(44)));
    screenTitle=txt("ShareC",22,WHITE,true);screenTitle.setPadding(dp(12),0,0,0);top.addView(screenTitle,new LinearLayout.LayoutParams(0,-2,1));
    toolsButton=action("⚙",0xff3579e9,WHITE,44);toolsButton.setContentDescription("Pengaturan dan diagnostik");toolsButton.setOnClickListener(v->showTools());top.addView(toolsButton,new LinearLayout.LayoutParams(dp(44),dp(44)));add(root,top,0);
    pageScroll=new ScrollView(this);pageScroll.setFillViewport(true);pageScroll.setVerticalScrollBarEnabled(false);root.addView(pageScroll,new LinearLayout.LayoutParams(-1,0,1));
    LinearLayout content=column();pageScroll.addView(content,new ScrollView.LayoutParams(-1,-2));
    homeScreen=column();pad(homeScreen,18);add(content,homeScreen,0);
    LinearLayout hero=column();hero.setGravity(Gravity.CENTER);hero.setBackground(gradient(0xff1249bf,0xff2688ff,22));pad(hero,24);
    ImageView logo=new ImageView(this);logo.setImageResource(R.drawable.sharec_icon);hero.addView(logo,new LinearLayout.LayoutParams(dp(92),dp(92)));
    add(hero,txt("Berbagi tanpa internet",23,WHITE,true),12);add(hero,txt("Transfer file melalui Wi-Fi atau USB",14,0xffd6e7ff,false),6);add(homeScreen,hero,0);
    LinearLayout actions=row();
    pickFiles=action("↑\nKirim",BLUE,WHITE,120);pickFiles.setTextSize(23);pickFiles.setOnClickListener(v->pick(true));weight(actions,pickFiles,0);
    pickFolder=action("↓\nTerima",GREEN,WHITE,120);pickFolder.setTextSize(23);pickFolder.setOnClickListener(v->pick(false));weight(actions,pickFolder,10);add(homeScreen,actions,18);
    homeResume=action("Lanjutkan antrean tersimpan",PALE,BLUE,52);homeResume.setOnClickListener(v->{uiMode=TransferEngine.SEND;showChosenQueue();updateSelection();showScreen(CONNECT);});add(homeScreen,homeResume,12);
    Button history=action("Riwayat transfer",PALE,BLUE,48);history.setOnClickListener(v->showHistory());add(homeScreen,history,10);
    add(homeScreen,txt("ShareC 0.7.0  •  Offline  •  SHA-256",12,MUTED,false),18);

    connectScreen=column();pad(connectScreen,16);add(content,connectScreen,0);
    LinearLayout connection=panel(connectScreen,0);
    modeTitle=txt("Kirim file",21,DARK,true);add(connection,modeTitle,0);
    selection=txt("",14,MUTED,false);add(connection,selection,6);
    linkTitle=txt("Mencari perangkat",18,BLUE,true);add(connection,linkTitle,18);
    linkDetail=txt("Sambungkan kabel USB.",13,MUTED,false);add(connection,linkDetail,6);
    connectStatus=txt("Hubungkan kabel data lalu tekan tombol di bawah.",13,DARK,false);add(connection,connectStatus,12);
    primary=action("Hubungkan",BLUE,WHITE,52);primary.setOnClickListener(v->autoStart());add(connection,primary,16);
    add(connection,txt("Jenis koneksi",15,DARK,true),14);
    transport=new Spinner(this);ArrayAdapter<String> transports=new ArrayAdapter<>(this,android.R.layout.simple_spinner_item,new String[]{"Kabel USB","Wireless • Wi-Fi / hotspot"});transports.setDropDownViewResource(android.R.layout.simple_spinner_dropdown_item);transport.setAdapter(transports);transport.setSelection(1);add(connection,transport,6);
    usbOptions=column();add(connection,usbOptions,0);
    LinearLayout roles=row();host=action("HOST",PALE,BLUE,44);host.setOnClickListener(v->scanHost());weight(roles,host,0);receiver=action("ACCESSORY",PALE,BLUE,44);receiver.setOnClickListener(v->scanAccessory());weight(roles,receiver,8);add(usbOptions,roles,8);
    add(usbOptions,txt("Opsi manual jika deteksi otomatis belum berhasil.",12,MUTED,false),6);
    LinearLayout extras=panel(usbOptions,14);add(extras,txt("Mode kecepatan",18,DARK,true),0);
    performance=new Spinner(this);ArrayAdapter<String> modes=new ArrayAdapter<>(this,android.R.layout.simple_spinner_item,new String[]{"Stable • kompatibilitas","Turbo • antrean 4","HyperTurbo • adaptif 4/8/16"});modes.setDropDownViewResource(android.R.layout.simple_spinner_dropdown_item);performance.setAdapter(modes);add(extras,performance,8);
    add(extras,txt("Mode performa berlaku pada HOST. Stable adalah default. Turbo/HyperTurbo eksperimental.",12,MUTED,false),4);
    benchmarkButton=action("Uji kecepatan (opsional) ›",PALE,BLUE,46);benchmarkButton.setOnClickListener(v->showBenchmark());add(extras,benchmarkButton,12);
    Button diag=action("Diagnostik",PALE,BLUE,44);diag.setOnClickListener(v->showLogs());add(extras,diag,8);
    wirelessOptions=panel(connectScreen,14);add(wirelessOptions,txt("Perangkat sekitar",18,DARK,true),0);
    radar=txt("◉  ·  ·",38,BLUE,true);radar.setGravity(Gravity.CENTER);add(wirelessOptions,radar,8);
    discoverStatus=txt("Siap mencari perangkat",13,MUTED,false);add(wirelessOptions,discoverStatus,4);
    peerList=column();add(wirelessOptions,peerList,6);
    wirelessHelp=txt("",14,MUTED,false);add(wirelessOptions,wirelessHelp,8);
    networkSettings=action("Pengaturan Wi-Fi",PALE,BLUE,44);networkSettings.setOnClickListener(v->{try{startActivity(new Intent(android.provider.Settings.ACTION_WIFI_SETTINGS));}catch(Exception e){Toast.makeText(this,"Buka pengaturan Wi-Fi secara manual",Toast.LENGTH_LONG).show();}});add(wirelessOptions,networkSettings,10);
    hotspotButton=action("Buat hotspot lokal",PALE,BLUE,44);hotspotButton.setOnClickListener(v->networkAction(1));add(wirelessOptions,hotspotButton,8);
    hotspotInfo=txt("",13,DARK,false);hotspotInfo.setTextIsSelectable(true);add(wirelessOptions,hotspotInfo,4);
    hotspotQrView=new ImageView(this);hotspotQrView.setContentDescription("QR hotspot lokal ShareC");hotspotQrView.setScaleType(ImageView.ScaleType.FIT_CENTER);hotspotQrView.setVisibility(View.GONE);wirelessOptions.addView(hotspotQrView,new LinearLayout.LayoutParams(-1,dp(220)));
    scanQr=action("Pindai QR hotspot",PALE,BLUE,48);scanQr.setOnClickListener(v->{if(!busy.get()){closeDiscovery();autoStarted=true;scanningQr=true;new com.google.zxing.integration.android.IntentIntegrator(this).setDesiredBarcodeFormats(com.google.zxing.integration.android.IntentIntegrator.QR_CODE_TYPES).setPrompt("Pindai QR hotspot dari ShareC").setBeepEnabled(false).setOrientationLocked(false).initiateScan();}});add(wirelessOptions,scanQr,8);
    joinButton=action("Gabung hotspot ShareC",PALE,BLUE,44);joinButton.setOnClickListener(v->networkAction(2));add(wirelessOptions,joinButton,8);
    directButton=action("Wi-Fi Direct (eksperimental)",PALE,BLUE,44);directButton.setOnClickListener(v->networkAction(3));add(wirelessOptions,directButton,8);
    manualButton=action("Pairing manual (cadangan)",PALE,MUTED,44);manualButton.setOnClickListener(v->{if(busy.get()){Toast.makeText(this,"Batalkan menunggu dulu",0).show();return;}manualMode=!manualMode;closeDiscovery();updateConnectionUi();if(!manualMode)maybeAutoDiscover();});add(wirelessOptions,manualButton,8);
    manualOptions=column();add(wirelessOptions,manualOptions,0);
    pairingInput=new EditText(this);pairingInput.setSingleLine(true);pairingInput.setInputType(android.text.InputType.TYPE_CLASS_TEXT|android.text.InputType.TYPE_TEXT_VARIATION_VISIBLE_PASSWORD);pairingInput.setHint("IP:kode pairing dari penerima");pairingInput.setTextSize(14);add(manualOptions,pairingInput,10);
    pairingDisplay=txt("Tekan Siap menerima untuk membuat kode.",15,BLUE,true);pairingDisplay.setTextIsSelectable(true);add(manualOptions,pairingDisplay,10);
    copyPairing=action("Salin kode pairing",PALE,BLUE,44);copyPairing.setEnabled(false);copyPairing.setOnClickListener(v->{if(!visiblePairing.isEmpty()){android.content.ClipboardManager cm=(android.content.ClipboardManager)getSystemService(CLIPBOARD_SERVICE);cm.setPrimaryClip(ClipData.newPlainText("ShareC pairing",visiblePairing));Toast.makeText(this,"Kode disalin. Bagikan hanya ke pengirim yang dipercaya.",Toast.LENGTH_LONG).show();}});add(manualOptions,copyPairing,8);
    stopWaiting=action("Batalkan menunggu",0xffffe9e9,0xffa62129,44);stopWaiting.setOnClickListener(v->stop());stopWaiting.setVisibility(View.GONE);add(wirelessOptions,stopWaiting,8);
    transport.setOnItemSelectedListener(new android.widget.AdapterView.OnItemSelectedListener(){public void onItemSelected(AdapterView<?> p,View v,int pos,long id){if(!busy.get()){closeDiscovery();autoStarted=false;if(!isWireless())closeLocalNetwork();updateConnectionUi();if(currentScreen==CONNECT)maybeAutoDiscover();}}public void onNothingSelected(AdapterView<?> p){}});
    monitorScreen=column();pad(monitorScreen,16);add(content,monitorScreen,0);
    transferCard=panel(monitorScreen,0);
    progress=txt("Siap",15,DARK,true);add(transferCard,progress,0);
    speedLine=txt("0.00 MB/s",34,BLUE,true);add(transferCard,speedLine,8);
    bar=new ProgressBar(this,null,android.R.attr.progressBarStyleHorizontal);bar.setMax(1000);bar.setProgressTintList(ColorStateList.valueOf(BLUE));bar.setProgressBackgroundTintList(ColorStateList.valueOf(0xffdce7f7));add(transferCard,bar,8);
    amountLine=txt("Menunggu manifest",13,MUTED,false);add(transferCard,amountLine,6);
    queueSummary=txt("",12,MUTED,false);add(transferCard,queueSummary,6);
    addMore=action("+ Tambah file",BLUE,WHITE,48);addMore.setOnClickListener(v->{if(uiMode==TransferEngine.SEND)startActivityForResult(new Intent(this,PickerActivity.class),104);});add(monitorScreen,addMore,12);
    queuePanel=panel(monitorScreen,12);add(queuePanel,txt("Antrean file",18,DARK,true),0);
    openReceivedFolder=action("Buka folder ShareC",PALE,BLUE,48);openReceivedFolder.setOnClickListener(v->ReceivedActions.browse(this));add(monitorScreen,openReceivedFolder,12);
    reconnect=action("Hubungkan / lanjutkan antrean",BLUE,WHITE,50);reconnect.setOnClickListener(v->{connectStatus.setText("Hubungkan kedua perangkat untuk melanjutkan antrean.");showScreen(CONNECT);});add(monitorScreen,reconnect,12);
    Button cancel=action("Hentikan sesi",0xffffe9e9,0xffa62129,44);cancel.setOnClickListener(v->stop());add(monitorScreen,cancel,8);
    log=new TextView(this);log.setTextIsSelectable(true);setContentView(root);root.requestApplyInsets();updateSelection();updateConnectionUi();showScreen(HOME);
  }
  private void summarizeQueue(){
    long done=0,total=0;int complete=0,removed=0,known=0;double rate=0;boolean publishing=false;
    for(QueueRow r:queueRows.values()){
      if("Dibatalkan".equals(r.state)){removed++;continue;}
      if(r.total>=0){known++;total+=r.total;done+=Math.min(r.done,r.total);}
      if("Selesai".equals(r.state))complete++;
      if("Mengirim".equals(r.state)||"Menerima".equals(r.state))rate=Math.max(rate,r.rate);
      if("Menyimpan".equals(r.state))publishing=true;
    }
    speedLine.setText(String.format(Locale.US,"%.2f MB/s",busy.get()?rate:0));
    int included=queueRows.size()-removed;double pct=total>0?Math.min(100,done*100.0/total):included>0&&complete==included?100:0;
    bar.setProgress((int)(pct*10));amountLine.setText(amount(done)+" / "+(known<included?"≥ ":"")+amount(total)+"  •  "+String.format(Locale.US,"%.1f%%",pct)+(known<included?" (ukuran diketahui)":""));
    queueSummary.setText(complete+" selesai · "+removed+" dibatalkan · "+(included-complete)+" tersisa"+(rate>0&&total>done?" · ETA "+Math.round((total-done)/1e6/rate)+" dtk":""));
    if(publishing)progress.setText("Memverifikasi dan menyimpan file");
    else if(rate>0&&busy.get())progress.setText(uiMode==TransferEngine.SEND?"Pengiriman berlangsung":"Penerimaan berlangsung");
  }
  private void saveQueue(){
    try{
      org.json.JSONArray rows=new org.json.JSONArray();
      for(int i=0;i<chosenFiles.size();i++){
        Uri u=chosenFiles.get(i);org.json.JSONObject item=new org.json.JSONObject();
        item.put("uri",u.toString());item.put("name",chosenNames.get(u));item.put("action",queueActions.getOrDefault(i,ResumeEngine.GO));item.put("completed",completedRows.contains(i));rows.put(item);
      }
      getPreferences(MODE_PRIVATE).edit().putString("queueId",queueId.toString()).putString("queueRows",rows.toString()).apply();
    }catch(Exception e){note("Queue persistence failed: "+e);}
  }
  private void restoreQueue(){
    try{
      android.content.SharedPreferences pref=getPreferences(MODE_PRIVATE);String json=pref.getString("queueRows",null);if(json==null)return;
      org.json.JSONArray rows=new org.json.JSONArray(json);if(rows.length()>TransferEngine.MAX_FILES)return;
      queueId=UUID.fromString(pref.getString("queueId",""));
      for(int i=0;i<rows.length();i++){
        org.json.JSONObject item=rows.getJSONObject(i);Uri u=Uri.parse(item.getString("uri"));
        if(!"content".equals(u.getScheme())&&!"file".equals(u.getScheme()))throw new IOException("Invalid saved source");
        chosenFiles.add(u);if(item.has("name"))chosenNames.put(u,item.getString("name"));queueActions.put(i,item.optLong("action",ResumeEngine.GO));if(item.optBoolean("completed"))completedRows.add(i);
      }
      if(!chosenFiles.isEmpty()){showChosenQueue();updateSelection();note("Saved transfer queue restored; reconnect to verify receiver checkpoints.");}
    }catch(Exception e){chosenFiles.clear();chosenNames.clear();resetQueue();updateSelection();note("Saved queue could not be restored.");}
  }
  private void resetQueue(){queueId=UUID.randomUUID();shownBatch=null;queueActions.clear();completedRows.clear();clearQueueViews();}
  private void clearQueueViews(){queueRows.clear();receivedLocators.clear();if(queuePanel!=null&&queuePanel.getChildCount()>1)queuePanel.removeViews(1,queuePanel.getChildCount()-1);}
  private void showChosenQueue(){
    clearQueueViews();shownBatch=queueId;
    for(int i=0;i<chosenFiles.size();i++){Uri u=chosenFiles.get(i);String n=chosenNames.get(u);if(n==null)n=u.getLastPathSegment();updateQueueRow(i,n==null?"File "+(i+1):n,0,-1,0,completedRows.contains(i)?"Selesai":queueActions.getOrDefault(i,ResumeEngine.GO)==ResumeEngine.PAUSE?"Dijeda":queueActions.getOrDefault(i,ResumeEngine.GO)==ResumeEngine.REMOVE?"Dibatalkan":"Antrean",true);}
  }
  private void updateQueueRow(int i,String name,long done,long total,double rate,String state,boolean sender){
    if(destroyed)return;
    QueueRow r=queueRows.get(i);
    if(r==null){
      r=new QueueRow();LinearLayout card=column();card.setBackground(rounded(PALE,14));pad(card,12);add(queuePanel,card,8);
      r.name=txt(name,15,DARK,true);r.name.setMaxLines(2);r.name.setEllipsize(TextUtils.TruncateAt.END);add(card,r.name,0);
      r.detail=txt("",12,MUTED,false);add(card,r.detail,4);
      r.progress=new ProgressBar(this,null,android.R.attr.progressBarStyleHorizontal);r.progress.setMax(1000);r.progress.setProgressTintList(ColorStateList.valueOf(BLUE));add(card,r.progress,6);
      r.speed=txt("",13,BLUE,true);add(card,r.speed,5);
      if(sender){
        LinearLayout buttons=row();r.pause=action("Jeda",WHITE,BLUE,42);r.remove=action("Hapus",0xffffe9e9,0xffa62129,42);
        final QueueRow captured=r;
        r.pause.setOnClickListener(v->{long a=queueActions.getOrDefault(i,ResumeEngine.GO);if(a==ResumeEngine.REMOVE||completedRows.contains(i))return;
          queueActions.put(i,a==ResumeEngine.PAUSE?ResumeEngine.GO:ResumeEngine.PAUSE);saveQueue();
          captured.pause.setText(a==ResumeEngine.PAUSE?"Jeda":"Lanjut");
          captured.speed.setText(a==ResumeEngine.PAUSE?(busy.get()?"Lanjut pada giliran berikutnya":"Siap dilanjutkan • tekan Mulai"):(busy.get()?"Menunggu checkpoint untuk jeda":"Dijeda"));
        });
        r.remove.setOnClickListener(v->{if(completedRows.contains(i))return;new AlertDialog.Builder(this).setTitle("Batalkan pengiriman file?").setMessage("File asli tidak dihapus. Bagian sementara di penerima dibersihkan saat sesi mencapai file ini.").setPositiveButton("Batalkan file",(d,w)->{queueActions.put(i,ResumeEngine.REMOVE);saveQueue();captured.speed.setText("Pembatalan diminta");captured.pause.setEnabled(false);captured.remove.setEnabled(false);}).setNegativeButton("Kembali",null).show();});
        weight(buttons,r.pause,0);weight(buttons,r.remove,8);add(card,buttons,8);
      }
      if(!sender){
        final QueueRow received=r;
        r.open=action("Buka dengan",WHITE,BLUE,44);r.open.setVisibility(View.GONE);
        r.open.setOnClickListener(v->{String loc=receivedLocators.get(i);if(loc==null||loc.isEmpty()){ReceivedActions.browse(this);return;}ReceivedActions.open(this,Uri.parse(loc),received.name.getText().toString(),false);});add(card,r.open,8);
        r.openOther=action("Pilih aplikasi lain",WHITE,MUTED,42);r.openOther.setVisibility(View.GONE);
        r.openOther.setOnClickListener(v->{String loc=receivedLocators.get(i);if(loc==null||loc.isEmpty()){ReceivedActions.browse(this);return;}ReceivedActions.open(this,Uri.parse(loc),received.name.getText().toString(),true);});add(card,r.openOther,4);
      }
      queueRows.put(i,r);
    }
    if(r.pause!=null&&!sender){r.pause.setVisibility(View.GONE);r.remove.setVisibility(View.GONE);}
    r.name.setText(name);if(done>=0)r.done=done;if(total>=0)r.total=total;r.state=state;r.rate=rate;
    if(sender&&state.equals("Selesai")&&completedRows.add(i))saveQueue();
    if("Selesai".equals(state))recordHistory(sender,name,total,sender?"":receivedLocators.get(i));
    long action=sender?queueActions.getOrDefault(i,ResumeEngine.GO):ResumeEngine.GO;
    if(sender&&completedRows.contains(i)&&!state.equals("Selesai")&&done<0){r.state="Selesai";r.rate=0;summarizeQueue();return;}
    r.detail.setText(amount(r.done)+" / "+(r.total<0?"—":amount(r.total)));
    double pct=r.total>0?Math.min(100,r.done*100.0/r.total):state.equals("Selesai")?100:0;
    r.progress.setProgress((int)(pct*10));String displayed=state;
    if(action==ResumeEngine.PAUSE&&!state.equals("Selesai")&&!state.equals("Dijeda"))displayed="Jeda diminta";
    if(action==ResumeEngine.REMOVE&&!state.equals("Dibatalkan")&&!state.equals("Selesai"))displayed="Pembatalan diminta";
    r.speed.setText(String.format(Locale.US,"%s • %.2f MB/s • %.1f%%",displayed,rate,pct));
    if(r.pause!=null){boolean active=!completedRows.contains(i)&&action!=ResumeEngine.REMOVE;r.pause.setEnabled(active);r.remove.setEnabled(active);r.pause.setText(action==ResumeEngine.PAUSE?"Lanjut":"Jeda");}
    if(!sender&&r.open!=null){boolean finished="Selesai".equals(state);String loc=receivedLocators.get(i);boolean exact=loc!=null&&!loc.isEmpty();r.open.setVisibility(finished?View.VISIBLE:View.GONE);r.open.setText(exact?ReceivedActions.label(name):"Cari di folder ShareC");r.openOther.setVisibility(finished&&exact&&!name.toLowerCase(Locale.ROOT).endsWith(".apk")?View.VISIBLE:View.GONE);}
    summarizeQueue();
  }
  private void updateSelection(){
    if(uiMode==TransferEngine.SEND){modeTitle.setText("Kirim file");selection.setText(chosenFiles.isEmpty()?"Pilih file untuk dikirim.":chosenFiles.size()+" file dipilih • siap dikirim");}
    else if(uiMode==TransferEngine.RECEIVE){modeTitle.setText("Terima file");selection.setText("Otomatis disimpan ke Download/ShareC");}
    else{modeTitle.setText(uiMode==TransferEngine.FAST?"Fast benchmark":"Baseline benchmark");selection.setText("Pilih jenis benchmark yang sama di kedua perangkat.");}
    primary.setText(uiMode==TransferEngine.SEND?"Hubungkan & kirim":uiMode==TransferEngine.RECEIVE?"Hubungkan & terima":"Mulai benchmark");
    homeResume.setVisibility(chosenFiles.isEmpty()?View.GONE:View.VISIBLE);
  }
  private boolean ownAccessory(){
    UsbAccessory[] list=usb.getAccessoryList();if(list!=null)for(UsbAccessory p:list)if("USBData".equals(p.getManufacturer())&&"PhoneBridge".equals(p.getModel()))return true;return false;
  }
  private int hostCandidates(){int n=0;for(UsbDevice d:usb.getDeviceList().values())if(aoa(d)||phoneCandidate(d))n++;return n;}
  private boolean isWireless(){return transport!=null&&transport.getSelectedItemPosition()==1;}
  private void updateConnectionUi(){
    if(transport==null||wirelessOptions==null||usbOptions==null||pairingInput==null)return;
    boolean wireless=isWireless(),receiving=uiMode==TransferEngine.RECEIVE;
    usbOptions.setVisibility(wireless?View.GONE:View.VISIBLE);wirelessOptions.setVisibility(wireless?View.VISIBLE:View.GONE);
    manualOptions.setVisibility(manualMode?View.VISIBLE:View.GONE);
    pairingInput.setVisibility(wireless&&!receiving?View.VISIBLE:View.GONE);
    pairingDisplay.setVisibility(wireless&&receiving?View.VISIBLE:View.GONE);copyPairing.setVisibility(wireless&&receiving?View.VISIBLE:View.GONE);
    if(wireless){
      wirelessHelp.setText(manualMode?"Cadangan: gunakan kode IP/token dari penerima.":receiving?"Perangkat akan terlihat di jaringan lokal. Setujui permintaan hanya dari pengirim yang dipercaya.":"Pilih nama penerima yang ditemukan. Jika belum satu jaringan, buat atau gabung hotspot pada salah satu perangkat.");
      primary.setText(manualMode?(receiving?"Siap menerima":"Hubungkan & kirim"):receiving?"Aktifkan penerimaan":"Cari perangkat");
      if(!busy.get())connectStatus.setText("Tidak perlu internet. Gunakan jaringan lokal yang dipercaya.");
    }else if(!busy.get()){connectStatus.setText("Hubungkan kabel data lalu tekan Hubungkan.");updateSelection();}
    refreshLink();
  }
  private String deviceName(){return Build.MANUFACTURER+" "+Build.MODEL;}
  private void closeDiscovery(){
    if(discovery!=null){discovery.close();discovery=null;}
    discovering=false;mainHandler.removeCallbacks(radarTick);mainHandler.removeCallbacks(fallbackTimer);
    if(peerList!=null){peerList.removeAllViews();peerButtons.clear();}
  }
  private void closeLocalNetwork(){
    closeDiscovery();if(localNetwork!=null){localNetwork.close();localNetwork=null;}
    directMode=false;hotspotQr=null;if(hotspotInfo!=null)hotspotInfo.setText("");if(hotspotQrView!=null){hotspotQrView.setImageDrawable(null);hotspotQrView.setVisibility(View.GONE);}
  }
  private void beginRadar(){discovering=true;mainHandler.removeCallbacks(radarTick);mainHandler.post(radarTick);}
  private void maybeAutoDiscover(){
    if(destroyed||scanningQr||busy.get()||currentScreen!=CONNECT||!isWireless()||manualMode||autoStarted||(uiMode!=TransferEngine.SEND&&uiMode!=TransferEngine.RECEIVE))return;
    autoStarted=true;startAutoDiscovery();
  }
  private void startAutoDiscovery(){
    if(busy.get()||currentScreen!=CONNECT||!isWireless()||manualMode)return;
    if(directMode)closeLocalNetwork();
    if(uiMode!=TransferEngine.SEND&&uiMode!=TransferEngine.RECEIVE)return;
    closeDiscovery();autoStarted=true;
    if(uiMode==TransferEngine.RECEIVE){if(!prepare())return;listenAuto();return;}
    beginRadar();discoverStatus.setText("Mencari penerima ShareC…");
    discovery=new LocalDiscovery(this,new LocalDiscovery.Listener(){
      public void status(String msg){discoverStatus.setText(msg);}
      public void peer(String id,String name,InetAddress addr,int port,android.net.Network network){if(!busy.get()&&currentScreen==CONNECT&&!manualMode){
        View old=peerButtons.remove(id);if(old!=null)peerList.removeView(old);
        Button p=action(name+"  ›",PALE,BLUE,54);p.setOnClickListener(v->connectAuto(addr,port,network));add(peerList,p,6);peerButtons.put(id,p);discoverStatus.setText(peerButtons.size()+" perangkat ShareC ditemukan");
      }}
      public void lost(String id){View p=peerButtons.remove(id);if(p!=null)peerList.removeView(p);discoverStatus.setText(peerButtons.isEmpty()?"Mencari penerima ShareC…":peerButtons.size()+" perangkat ditemukan");}
    });discovery.search();
    if(localNetwork==null)mainHandler.postDelayed(fallbackTimer,18000);
  }
  private void smartFallback(){
    if(destroyed||busy.get()||currentScreen!=CONNECT||!isWireless()||manualMode||directMode||localNetwork!=null||!peerButtons.isEmpty())return;
    if(!getPackageManager().hasSystemFeature(PackageManager.FEATURE_WIFI_DIRECT)){discoverStatus.setText("Wi-Fi Direct tidak didukung. Buat hotspot atau pindai QR.");return;}
    discoverStatus.setText("Belum menemukan pasangan LAN. Mencoba Wi-Fi Direct…");networkAction(3);
  }
  private void listenAuto(){
    try{if(localAddresses().isEmpty()){discoverStatus.setText("Belum ada jaringan lokal. Mencoba Wi-Fi Direct…");smartFallback();return;}}
    catch(IOException e){discoverStatus.setText("Tidak dapat membaca jaringan.");return;}
    final boolean tryFallback=localNetwork==null&&getPackageManager().hasSystemFeature(PackageManager.FEATURE_WIFI_DIRECT);
    lanTimedOut=false;
    start("wireless",()->{
      try(ServerSocket server=new ServerSocket()){
        active=server;if(cancelled)throw new IOException("Cancelled");server.bind(new InetSocketAddress(0),1);server.setSoTimeout(tryFallback?25000:120000);
        runOnUiThread(()->{if(!destroyed&&!cancelled&&busy.get()){
          beginRadar();discoverStatus.setText("Menunggu permintaan transfer…");
          discovery=new LocalDiscovery(this,new LocalDiscovery.Listener(){
            public void status(String msg){discoverStatus.setText(msg);}public void peer(String id,String n,InetAddress a,int p,android.net.Network network){}public void lost(String id){}
          });discovery.advertise(deviceName(),server.getLocalPort());connectStatus.setText(tryFallback?"Menunggu pengirim di LAN, lalu Wi-Fi Direct bila belum ditemukan.":"Penerima terlihat selama 2 menit. Tunggu permintaan.");
        }});
        Socket accepted;try{accepted=server.accept();}catch(java.net.SocketTimeoutException timeout){if(tryFallback&&!cancelled){lanTimedOut=true;return;}throw timeout;}
        try(Socket socket=accepted){
          active=socket;server.close();if(cancelled)throw new IOException("Cancelled");
          if(!socket.getInetAddress().isSiteLocalAddress()||!localAddresses().contains(socket.getLocalAddress().getHostAddress()))throw new IOException("Non-local network refused");
          runOnUiThread(()->{closeDiscovery();connectStatus.setText("Memverifikasi perangkat…");});
          WirelessWire wire=WirelessWire.auto(socket,false,deviceName(),this::confirmPeer);
          if(cancelled)throw new IOException("Cancelled");runProtocol(false,wire);
        }
      }
    });
  }
  private void connectAuto(InetAddress addr,int port,android.net.Network resolvedNetwork){
    if(busy.get()||!prepare())return;closeDiscovery();
    start("wireless",()->{
      android.net.Network n=resolvedNetwork!=null?resolvedNetwork:localNetwork==null?null:localNetwork.network;
      try(Socket socket=n==null?new Socket():n.getSocketFactory().createSocket()){
        active=socket;if(cancelled)throw new IOException("Cancelled");socket.connect(new InetSocketAddress(addr,port),12000);
        WirelessWire wire=WirelessWire.auto(socket,true,deviceName(),this::confirmPeer);
        if(cancelled)throw new IOException("Cancelled");runProtocol(true,wire);
      }
    });
  }
  // Wi-Fi Direct network ownership is independent of file sender/receiver.
  // The group owner listens; its partner dials the IP supplied by Android.
  private static final int DIRECT_PORT=48372;
  private void startDirectTransport(boolean owner,InetAddress address){
    if(busy.get()||!prepare())return;
    if(!(address instanceof Inet4Address)||!address.isSiteLocalAddress()){discoverStatus.setText("Alamat grup Wi-Fi Direct tidak tersedia. Coba Wi-Fi lokal.");return;}
    closeDiscovery();discoverStatus.setText(owner?"Wi-Fi Direct • group owner":"Wi-Fi Direct • client");
    start("wireless",()->{
      if(owner){
        try(ServerSocket server=new ServerSocket()){
          active=server;if(cancelled)throw new IOException("Cancelled");server.setReuseAddress(true);server.bind(new InetSocketAddress(address,DIRECT_PORT),1);server.setSoTimeout(120000);
          try(Socket socket=server.accept()){
            active=socket;server.close();if(cancelled||!socket.getInetAddress().isSiteLocalAddress())throw new IOException("Peer unavailable");
            WirelessWire wire=WirelessWire.auto(socket,false,deviceName(),this::confirmPeer);
            if(cancelled)throw new IOException("Cancelled");runProtocol(false,wire);
          }
        }
      }else{
        Socket connected=null;IOException failure=null;
        for(int attempt=0;attempt<6&&!cancelled;attempt++){
          Socket candidate=new Socket();active=candidate;
          try{candidate.connect(new InetSocketAddress(address,DIRECT_PORT),3500);connected=candidate;break;}
          catch(IOException e){failure=e;try{candidate.close();}catch(IOException ignored){}if(!cancelled)Thread.sleep(700);}
        }
        if(connected==null)throw new IOException("Wi-Fi Direct peer did not start",failure);
        try(Socket socket=connected){
          active=socket;if(cancelled)throw new IOException("Cancelled");
          WirelessWire wire=WirelessWire.auto(socket,true,deviceName(),this::confirmPeer);
          if(cancelled)throw new IOException("Cancelled");runProtocol(true,wire);
        }
      }
    });
  }
  private boolean confirmPeer(String peer,String fingerprint)throws IOException{
    CompletableFuture<Boolean> answer=new CompletableFuture<>();pendingApproval.set(answer);
    runOnUiThread(()->{
      if(destroyed||cancelled||isFinishing()){answer.complete(false);return;}
      approvalDialog=new AlertDialog.Builder(this).setTitle(sessionMode==TransferEngine.RECEIVE?"Permintaan transfer":"Konfirmasi penerima")
        .setMessage(peer+"\n\nKode keamanan: "+fingerprint+"\n\nPastikan kode pada kedua layar SAMA. Jangan setujui perangkat asing. Tidak perlu mengetik kode.")
        .setPositiveButton("Kode sama • Setujui",(d,w)->answer.complete(true))
        .setNegativeButton("Tolak",(d,w)->answer.complete(false)).setOnCancelListener(d->answer.complete(false)).create();approvalDialog.show();
    });
    try{return answer.get(90,TimeUnit.SECONDS)&&!cancelled;}
    catch(Exception e){return false;}
    finally{pendingApproval.compareAndSet(answer,null);runOnUiThread(()->{if(approvalDialog!=null){approvalDialog.dismiss();approvalDialog=null;}});}
  }
  private LocalNetwork ensureLocalNetwork(){
    if(localNetwork==null)localNetwork=new LocalNetwork(this,new LocalNetwork.Events(){
      public void status(String msg){discoverStatus.setText(msg);}
      public void hotspot(String ssid,String pass,boolean wpa3){hotspotInfo.setText("SSID: "+ssid+"\nPindai QR di perangkat lain. Jangan bagikan QR ke orang asing.");try{hotspotQr=new HotspotCode(ssid,pass,wpa3);renderHotspotQr(hotspotQr);}catch(Exception e){hotspotInfo.setText("SSID: "+ssid+"\nQR tidak tersedia. Gunakan pengaturan Wi-Fi.");}mainHandler.postDelayed(()->{if(!busy.get()&&currentScreen==CONNECT&&!manualMode&&isWireless()){autoStarted=false;maybeAutoDiscover();}},1500);}
      public void connected(){if(!busy.get()&&currentScreen==CONNECT&&isWireless()&&!manualMode){directMode=false;startAutoDiscovery();}}
      public void directConnected(boolean owner,InetAddress address){if(directMode&&!busy.get()&&currentScreen==CONNECT&&isWireless()&&!manualMode){directMode=false;startDirectTransport(owner,address);}}
      public void directPeer(String name,String addr){if(directMode&&!busy.get()&&!peerButtons.containsKey(addr)){Button p=action(name+" • Direct ›",PALE,BLUE,52);p.setOnClickListener(v->{if(localNetwork!=null)localNetwork.connectDirect(addr);});add(peerList,p,6);peerButtons.put(addr,p);}}
    });return localNetwork;
  }
  private void renderHotspotQr(HotspotCode code)throws Exception{
    com.google.zxing.common.BitMatrix matrix=new com.google.zxing.qrcode.QRCodeWriter().encode(code.encode(),com.google.zxing.BarcodeFormat.QR_CODE,512,512);
    int w=matrix.getWidth(),h=matrix.getHeight();int[] pixels=new int[w*h];
    for(int y=0;y<h;y++)for(int x=0;x<w;x++)pixels[y*w+x]=matrix.get(x,y)?Color.BLACK:Color.WHITE;
    android.graphics.Bitmap bitmap=android.graphics.Bitmap.createBitmap(pixels,w,h,android.graphics.Bitmap.Config.ARGB_8888);
    hotspotQrView.setImageBitmap(bitmap);hotspotQrView.setVisibility(View.VISIBLE);
  }
  private int pendingNetworkAction;
  private void networkAction(int action){
    if(busy.get()){Toast.makeText(this,"Batalkan sesi menunggu terlebih dahulu.",0).show();return;}
    if((action==2||action==4)&&Build.VERSION.SDK_INT<29){networkSettings.performClick();return;}
    String permission=Build.VERSION.SDK_INT>=33?"android.permission.NEARBY_WIFI_DEVICES":android.Manifest.permission.ACCESS_FINE_LOCATION;
    if(checkSelfPermission(permission)!=PackageManager.PERMISSION_GRANTED){pendingNetworkAction=action;requestPermissions(new String[]{permission},106);return;}
    if(action==4){HotspotCode code=pendingQr;pendingQr=null;if(code!=null){closeLocalNetwork();ensureLocalNetwork().join(code.ssid,code.password,code.wpa3);}return;}
    if(action==1){closeLocalNetwork();ensureLocalNetwork().createHotspot();}
    else if(action==2){
      LinearLayout fields=column();pad(fields,16);EditText ssid=new EditText(this),pass=new EditText(this);ssid.setHint("SSID hotspot");ssid.setSingleLine(true);pass.setHint("Sandi Wi-Fi");pass.setSingleLine(true);pass.setInputType(android.text.InputType.TYPE_CLASS_TEXT|android.text.InputType.TYPE_TEXT_VARIATION_PASSWORD);add(fields,ssid,0);add(fields,pass,8);
      new AlertDialog.Builder(this).setTitle("Gabung hotspot lokal").setView(fields).setPositiveButton("Hubungkan",(d,w)->{closeLocalNetwork();ensureLocalNetwork().join(ssid.getText().toString().trim(),pass.getText().toString());}).setNegativeButton("Batal",null).show();
    }else if(action==3){closeLocalNetwork();directMode=true;beginRadar();ensureLocalNetwork().direct(uiMode==TransferEngine.RECEIVE,deviceName());}
  }
  @Override public void onRequestPermissionsResult(int request,String[] permissions,int[] results){
    super.onRequestPermissionsResult(request,permissions,results);
    if(request==106){int a=pendingNetworkAction;pendingNetworkAction=0;if(results.length>0&&results[0]==PackageManager.PERMISSION_GRANTED)networkAction(a);else{pendingQr=null;discoverStatus.setText("Izin jaringan sekitar ditolak. Gunakan Wi-Fi biasa.");}}
    else if(request==103&&results.length>0&&results[0]==PackageManager.PERMISSION_GRANTED){autoStarted=false;maybeAutoDiscover();}
  }
  private final Set<String> historyRecorded=new HashSet<>();
  private void recordHistory(boolean sender,String name,long size,String locator){
    String key=(sender?"Kirim:"+queueId:"Terima")+":"+name+":"+size+":"+String.valueOf(locator);
    if(!historyRecorded.add(key))return;
    try{
      org.json.JSONArray old=new org.json.JSONArray(getPreferences(MODE_PRIVATE).getString("history","[]")),items=new org.json.JSONArray();
      org.json.JSONObject item=new org.json.JSONObject();item.put("direction",sender?"Kirim":"Terima");item.put("name",name);item.put("size",size);item.put("time",System.currentTimeMillis());item.put("uri",locator==null?"":locator);items.put(item);
      for(int j=0;j<Math.min(99,old.length());j++)items.put(old.get(j));getPreferences(MODE_PRIVATE).edit().putString("history",items.toString()).apply();
    }catch(Exception ignored){}
  }
  private void showHistory(){
    LinearLayout entries=column();pad(entries,14);ScrollView list=new ScrollView(this);list.addView(entries);
    try{org.json.JSONArray rows=new org.json.JSONArray(getPreferences(MODE_PRIVATE).getString("history","[]"));
      if(rows.length()==0)add(entries,txt("Belum ada transfer selesai.",14,MUTED,false),4);
      for(int j=0;j<rows.length();j++){org.json.JSONObject item=rows.getJSONObject(j);String name=item.optString("name"),loc=item.optString("uri");
        LinearLayout p=panel(entries,6);add(p,txt(name,15,DARK,true),0);add(p,txt(item.optString("direction")+" • "+amount(item.optLong("size"))+" • "+java.text.DateFormat.getDateTimeInstance().format(new Date(item.optLong("time"))),12,MUTED,false),4);
        if(!loc.isEmpty()){Button open=action(ReceivedActions.label(name),PALE,BLUE,42);open.setOnClickListener(v->ReceivedActions.open(this,Uri.parse(loc),name,false));add(p,open,6);}
      }
    }catch(Exception ignored){}
    new AlertDialog.Builder(this).setTitle("Riwayat transfer (100 terakhir)").setView(list).setPositiveButton("Tutup",null).show();
  }
  private List<String> localAddresses()throws IOException{
    TreeSet<String> ips=new TreeSet<>();
    Enumeration<NetworkInterface> nets=NetworkInterface.getNetworkInterfaces();
    if(nets!=null)while(nets.hasMoreElements()){
      NetworkInterface net=nets.nextElement();if(!net.isUp()||net.isLoopback())continue;
      // Skip common mobile, VPN and virtual tunnel interfaces; choose real local interfaces.
      String n=net.getName().toLowerCase(Locale.ROOT);
      if(!(n.startsWith("wlan")||n.startsWith("ap")||n.startsWith("swlan")||n.startsWith("p2p")||n.startsWith("wifi")||n.startsWith("softap")||n.startsWith("eth")))continue;
      Enumeration<InetAddress> addrs=net.getInetAddresses();
      while(addrs.hasMoreElements()){InetAddress addr=addrs.nextElement();if(addr instanceof Inet4Address&&addr.isSiteLocalAddress())ips.add(addr.getHostAddress());}
    }
    return new ArrayList<>(ips);
  }
  private void startWireless(){
    if(busy.get())return;
    if(uiMode!=TransferEngine.SEND&&uiMode!=TransferEngine.RECEIVE){Toast.makeText(this,"Uji benchmark tersedia pada mode USB. Pilih Kirim/Terima untuk wireless.",Toast.LENGTH_LONG).show();return;}
    if(!prepare())return;
    if(uiMode==TransferEngine.RECEIVE){
      try{
        List<String> ips=localAddresses();
        if(ips.isEmpty()){connectStatus.setText("Belum menemukan IPv4 lokal. Nyalakan hotspot atau hubungkan Wi-Fi.");return;}
        if(ips.size()==1)listenWireless(ips.get(0));
        else new AlertDialog.Builder(this).setTitle("Pilih alamat jaringan lokal").setItems(ips.toArray(new String[0]),(d,w)->listenWireless(ips.get(w))).setNegativeButton("Batal",null).show();
      }catch(IOException e){connectStatus.setText("Tidak dapat membaca jaringan lokal.");}
    }else{
      String code=pairingInput.getText().toString().trim();int cut=code.indexOf(':');
      if(cut<1||cut!=code.lastIndexOf(':')){connectStatus.setText("Masukkan kode lengkap IP:kode dari penerima.");return;}
      try{
        Inet4Address addr=WirelessWire.localAddress(code.substring(0,cut));String token=code.substring(cut+1);WirelessWire.decodeToken(token);
        start("wireless",()->{
          try(Socket socket=new Socket()){
            active=socket;if(cancelled)throw new IOException("Cancelled");
            socket.connect(new InetSocketAddress(addr,WirelessWire.PORT),12000);
            WirelessWire wire=WirelessWire.connect(socket,token,true);
            if(cancelled)throw new IOException("Cancelled");note("Wireless pairing verified (client)");runProtocol(true,wire);
          }
        });
      }catch(IOException e){connectStatus.setText("Kode pairing tidak valid. Salin ulang dari penerima.");}
    }
  }
  private void listenWireless(String ip){
    if(busy.get()||!isWireless()||uiMode!=TransferEngine.RECEIVE)return;
    final String token=WirelessWire.token();
    start("wireless",()->{
      try(ServerSocket server=new ServerSocket()){
        active=server;if(cancelled)throw new IOException("Cancelled");
        server.setReuseAddress(true);server.bind(new InetSocketAddress(WirelessWire.localAddress(ip),WirelessWire.PORT),1);server.setSoTimeout(120000);
        runOnUiThread(()->{if(!destroyed&&busy.get()&&!cancelled){visiblePairing=ip+":"+token;pairingDisplay.setText(visiblePairing);copyPairing.setEnabled(true);connectStatus.setText("Menunggu pengirim • kode berlaku untuk sesi ini (2 menit).");}});
        try(Socket socket=server.accept()){
          active=socket;if(cancelled)throw new IOException("Cancelled");
          if(!socket.getInetAddress().isSiteLocalAddress())throw new IOException("Non-local peer refused");
          server.close();WirelessWire wire=WirelessWire.connect(socket,token,false);
          if(cancelled)throw new IOException("Cancelled");runOnUiThread(()->{visiblePairing="";copyPairing.setEnabled(false);pairingDisplay.setText("Kode sudah digunakan.");});
          note("Wireless pairing verified (server)");runProtocol(false,wire);
        }
      }
    });
  }
  private void refreshLink(){
    if(isWireless()){linkTitle.setText("Wi-Fi / hotspot lokal");linkDetail.setText("Tanpa internet • discovery otomatis");return;}
    try{
      if(ownAccessory()){linkTitle.setText("● USB accessory tersedia");linkDetail.setText("Peran ACCESSORY • USBData PhoneBridge");}
      else{int n=hostCandidates();linkTitle.setText(n==1?"● Perangkat USB ditemukan":n>1?"Beberapa perangkat USB ditemukan":"○ Belum ada pasangan USBData");
        linkDetail.setText(n==1?"Peran HOST • siap negosiasi":n>1?"Sambungkan hanya satu HP target.":"Sambungkan kabel; pada HOST mulai handshake.");}
    }catch(Exception e){linkTitle.setText("Status USB tidak tersedia");linkDetail.setText("Gunakan tombol peran manual.");}
  }
  private void autoStart(){
    if(busy.get())return;
    if(uiMode==TransferEngine.SEND&&chosenFiles.isEmpty()){pick(true);return;}
    if(isWireless()){if(manualMode)startWireless();else startAutoDiscovery();return;}
    if(ownAccessory()){scanAccessory();return;}
    if(hostCandidates()==1){scanHost();return;}
    new AlertDialog.Builder(this).setTitle("Pilih peran USB").setMessage("Belum ada satu pasangan terdeteksi. HOST memulai handshake; ACCESSORY menunggu setelah handshake.")
      .setPositiveButton("HOST",(d,w)->scanHost()).setNegativeButton("ACCESSORY",(d,w)->scanAccessory()).setNeutralButton("Batal",null).show();
  }
  private void showBenchmark(){
    if(busy.get())return;
    new AlertDialog.Builder(this).setTitle("Uji kecepatan USB").setItems(new String[]{"Baseline • 8 MiB","Fast • 64 MiB"},(d,w)->{uiMode=w==0?TransferEngine.BASELINE:TransferEngine.FAST;updateSelection();showScreen(CONNECT);}).setNegativeButton("Batal",null).show();
  }
  private void showTools(){
    new AlertDialog.Builder(this).setTitle("ShareC 0.7.0").setItems(new String[]{"Aktivitas & diagnostik","Panduan koneksi"},(d,w)->{
      if(w==0)showLogs();else new AlertDialog.Builder(this).setTitle("Panduan koneksi").setMessage("1. Pilih Kirim dan file pada pengirim.\n2. Pilih Terima; file masuk ke Download/ShareC.\nWireless: hubungkan kedua HP ke Wi-Fi/hotspot yang sama. Penerima membuat kode pairing, pengirim memasukkan kode lalu Hubungkan.\nUSB:\n3. Mulai pada HOST untuk handshake.\n4. Mulai pada ACCESSORY, lalu mulai kembali pada HOST.\nHOST adalah perangkat yang mengendalikan kabel; ACCESSORY perangkat pasangannya. Arah kirim bebas. Setelah koneksi terputus, pilih kembali Mulai pada kedua perangkat dengan antrean yang sama.").setPositiveButton("OK",null).show();
    }).setNegativeButton("Tutup",null).show();
  }
  private void showLogs(){
    ScrollView sc=new ScrollView(this);TextView t=txt(log.getText().toString(),12,DARK,false);pad(t,14);t.setTextIsSelectable(true);t.setTypeface(Typeface.MONOSPACE);sc.addView(t);diagnosticView=t;
    AlertDialog dialog=new AlertDialog.Builder(this).setTitle("Aktivitas & diagnostik").setView(sc)
      .setPositiveButton("Salin log",(d,w)->{android.content.ClipboardManager cm=(android.content.ClipboardManager)getSystemService(CLIPBOARD_SERVICE);cm.setPrimaryClip(ClipData.newPlainText("ShareC",log.getText()));Toast.makeText(this,"Log disalin",Toast.LENGTH_SHORT).show();})
      .setNegativeButton("Tutup",null).create();dialog.setOnDismissListener(d->diagnosticView=null);dialog.show();
  }
  private String amount(long n){
    if(n>=1000000000L)return String.format(Locale.US,"%.2f GB",n/1e9);
    if(n>=1000000L)return String.format(Locale.US,"%.2f MB",n/1e6);
    return n+" B";
  }
  @Override protected void onActivityResult(int request,int result,Intent data){
    super.onActivityResult(request,result,data);
    com.google.zxing.integration.android.IntentResult qr=com.google.zxing.integration.android.IntentIntegrator.parseActivityResult(request,result,data);
    if(qr!=null){scanningQr=false;if(qr.getContents()!=null&&!busy.get()&&currentScreen==CONNECT&&isWireless()){try{HotspotCode code=HotspotCode.parse(qr.getContents());new AlertDialog.Builder(this).setTitle("Gabung hotspot ShareC?").setMessage("Jaringan: "+code.ssid+"\nAndroid akan meminta persetujuan koneksi.").setPositiveButton("Hubungkan",(d,w)->{pendingQr=code;networkAction(4);}).setNegativeButton("Batal",(d,w)->{autoStarted=false;maybeAutoDiscover();}).show();}catch(IOException e){Toast.makeText(this,"QR hotspot ShareC tidak valid",Toast.LENGTH_LONG).show();autoStarted=false;maybeAutoDiscover();}}else{autoStarted=false;maybeAutoDiscover();}return;}
    if(request==105){if(result==RESULT_OK&&data!=null&&data.getData()!=null){Uri selected=data.getData();String name=selected.getLastPathSegment();try(Cursor c=getContentResolver().query(selected,new String[]{OpenableColumns.DISPLAY_NAME},null,null,null)){if(c!=null&&c.moveToFirst())name=c.getString(0);}catch(Exception ignored){}ReceivedActions.open(this,selected,name==null?"File":name,false);}return;}
    if(result!=RESULT_OK||data==null||(busy.get()&&request!=104))return;
    if(request==104){
      ArrayList<String> sources=data.getStringArrayListExtra("sources"),names=data.getStringArrayListExtra("names");if(sources==null||names==null||sources.size()!=names.size())return;
      int added=0;for(int j=0;j<sources.size()&&chosenFiles.size()<TransferEngine.MAX_FILES;j++){Uri u=Uri.parse(sources.get(j));if(chosenFiles.contains(u)||(!"content".equals(u.getScheme())&&!"file".equals(u.getScheme())))continue;int index=chosenFiles.size();chosenFiles.add(u);chosenNames.put(u,names.get(j));updateQueueRow(index,names.get(j),0,-1,0,busy.get()?"Antrean sesi berikutnya":"Antrean",true);added++;}
      saveQueue();updateSelection();Toast.makeText(this,added+" file ditambahkan; dikirim pada sesi berikutnya",Toast.LENGTH_LONG).show();return;
    }else if(request==102){
      ArrayList<String> sources=data.getStringArrayListExtra("sources"),names=data.getStringArrayListExtra("names");
      if(sources==null||names==null||sources.size()!=names.size()||sources.isEmpty()||sources.size()>TransferEngine.MAX_FILES)return;
      chosenFiles.clear();chosenNames.clear();resetQueue();
      for(int j=0;j<sources.size();j++){Uri u=Uri.parse(sources.get(j));if(!"content".equals(u.getScheme())&&!"file".equals(u.getScheme()))continue;chosenFiles.add(u);chosenNames.put(u,names.get(j));}
      uiMode=TransferEngine.SEND;showChosenQueue();saveQueue();showScreen(CONNECT);
    }else if(request==100){
      LinkedHashSet<Uri> list=new LinkedHashSet<>();
      if(data.getClipData()!=null)for(int i=0;i<data.getClipData().getItemCount();i++)list.add(data.getClipData().getItemAt(i).getUri());
      else if(data.getData()!=null)list.add(data.getData());
      if(list.size()>TransferEngine.MAX_FILES){note("Select at most 100 files");return;}
      chosenFiles.clear();chosenNames.clear();resetQueue();chosenFiles.addAll(list);uiMode=TransferEngine.SEND;showChosenQueue();
    }else if(request==101&&data.getData()!=null){folder=data.getData();uiMode=TransferEngine.RECEIVE;}
    updateSelection();
  }
  private boolean prepare(){
    sessionMode=uiMode;sessionPerformance=isWireless()||sessionMode==TransferEngine.BASELINE?0:performance.getSelectedItemPosition();sessionTurbo=sessionPerformance>0;adaptiveDepth=4;tuneWindows=0;bestDepth=4;bestRate=0;trialRate=0;
    sessionFiles=new ArrayList<>(chosenFiles);sessionNames=new HashMap<>(chosenNames);sessionFolder=folder;
    if(sessionMode==TransferEngine.SEND&&sessionFiles.isEmpty()){note("Select files first");return false;}
    if(sessionMode==TransferEngine.RECEIVE&&Build.VERSION.SDK_INT<29&&checkSelfPermission(android.Manifest.permission.WRITE_EXTERNAL_STORAGE)!=PackageManager.PERMISSION_GRANTED){requestPermissions(new String[]{android.Manifest.permission.WRITE_EXTERNAL_STORAGE},103);note("Grant storage permission then tap start again");return false;}
    return true;
  }
  private void controls(boolean enabled){
    host.setEnabled(enabled);receiver.setEnabled(enabled);primary.setEnabled(enabled);benchmarkButton.setEnabled(enabled);performance.setEnabled(enabled);pickFiles.setEnabled(enabled);pickFolder.setEnabled(enabled);transport.setEnabled(enabled);pairingInput.setEnabled(enabled);networkSettings.setEnabled(enabled);hotspotButton.setEnabled(enabled);joinButton.setEnabled(enabled);directButton.setEnabled(enabled);manualButton.setEnabled(enabled);scanQr.setEnabled(enabled);stopWaiting.setVisibility(!enabled&&isWireless()?View.VISIBLE:View.GONE);if(enabled){closeDiscovery();autoStarted=false;visiblePairing="";copyPairing.setEnabled(false);pairingDisplay.setText("Tekan Siap menerima untuk membuat kode baru.");}
  }
  private void touch(){lastIo=SystemClock.elapsedRealtime();}
  private void runProtocol(boolean isHost,TransferEngine.Wire pipe)throws Exception{
    touch();final int selected=TransferEngine.negotiate(pipe,isHost,sessionMode);negotiated=true;
    if(selected==TransferEngine.RECEIVE)runOnUiThread(()->{clearQueueViews();});
    else if(selected==TransferEngine.SEND)runOnUiThread(()->{if(queueRows.isEmpty()||queueRows.values().iterator().next().pause==null)showChosenQueue();});
    runOnUiThread(()->{showScreen(MONITOR);progress.setText("Terhubung • sesi berlangsung");});
    note("Protocol 4 negotiation OK; mode="+selected+"; transport="+("wireless".equals(mode)?"Wi-Fi encrypted TCP":"USB")+"; turbo="+(isHost&&sessionTurbo));
    ResumeEngine.Monitor monitor=new ResumeEngine.Monitor(){
      public long action(int i){return queueActions.getOrDefault(i,ResumeEngine.GO);}
      public void published(int i,String name,String locator){runOnUiThread(()->receivedLocators.put(i,locator==null?"":locator));}
      public void row(int i,String name,long done,long total,double rate,String state){runOnUiThread(()->updateQueueRow(i,name,done,total,rate,state,selected==TransferEngine.SEND));}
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
    else if(selected==TransferEngine.SEND)ResumeEngine.send(pipe,new AndroidStorage(),queueId,monitor);
    else{File root=getExternalFilesDir("ShareC-resume");if(root==null)root=new File(getFilesDir(),"ShareC-resume");ResumeEngine.receive(pipe,new AndroidStorage(),root,monitor);}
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
      TransferEngine.safeName(name);
      if(Build.VERSION.SDK_INT<29)return legacyTarget(name,size);
      ContentValues values=new ContentValues();
      values.put(MediaStore.MediaColumns.DISPLAY_NAME,name);
      values.put(MediaStore.MediaColumns.MIME_TYPE,ReceivedActions.mime(name));
      values.put(MediaStore.MediaColumns.RELATIVE_PATH,Environment.DIRECTORY_DOWNLOADS+"/ShareC/");
      values.put(MediaStore.MediaColumns.IS_PENDING,1);
      Uri doc=getContentResolver().insert(MediaStore.Downloads.EXTERNAL_CONTENT_URI,values);
      if(doc==null)throw new IOException("Cannot create Download/ShareC file");
      try{
        OutputStream raw=getContentResolver().openOutputStream(doc,"w");if(raw==null)throw new IOException("Cannot open destination");
        OutputStream out=new BufferedOutputStream(raw,256*1024);
        return new TransferEngine.Target(){
          private boolean closed;
          public OutputStream stream(){return out;}
          public void close()throws IOException{if(!closed){closed=true;out.close();}}
          public void commit()throws IOException{
            ContentValues publish=new ContentValues();publish.put(MediaStore.MediaColumns.IS_PENDING,0);
            if(getContentResolver().update(doc,publish,null,null)!=1)throw new IOException("Cannot publish verified file");
            note("Saved: Download/ShareC/"+name+" (system may rename duplicates)");
          }
          public String locator(){return doc.toString();}
          public void abort(){try{close();}catch(Exception ignored){}try{getContentResolver().delete(doc,null,null);}catch(Exception e){note("Pending file cleanup failed");}}
        };
      }catch(Exception e){try{getContentResolver().delete(doc,null,null);}catch(Exception ignored){}throw new IOException("Destination open failed",e);}
    }
    private TransferEngine.Target legacyTarget(String name,long size)throws IOException{
      File dir=new File(Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_DOWNLOADS),"ShareC");
      if(!dir.isDirectory()&&!dir.mkdirs())throw new IOException("Cannot create ShareC directory");
      if(dir.getUsableSpace()<size)throw new IOException("Insufficient storage");
      File tmp=File.createTempFile("sharec-",".part",dir);
      final OutputStream out;
      try{out=new BufferedOutputStream(new FileOutputStream(tmp),256*1024);}catch(IOException e){tmp.delete();throw e;}
      return new TransferEngine.Target(){
        private boolean closed;
        private Uri savedUri;
        public String locator(){return savedUri==null?"":savedUri.toString();}
        public OutputStream stream(){return out;}
        public void close()throws IOException{if(!closed){closed=true;out.close();}}
        public void commit()throws IOException{
          for(int i=0;i<10000;i++){
            File dest=new File(dir,i==0?name:i+"-"+name);
            try{java.nio.file.Files.move(tmp.toPath(),dest.toPath());savedUri=LegacyReceivedProvider.uri(MainActivity.this,dest);note("Saved: "+dest.getAbsolutePath());return;}
            catch(java.nio.file.FileAlreadyExistsException exists){}
          }
          throw new IOException("Too many duplicate names");
        }
        public void abort(){try{close();}catch(Exception ignored){}if(!tmp.delete())note("Partial file cleanup failed");}
      };
    }
  }

  private void note(String s){runOnUiThread(()->{
    log.append(s+"\n");if(log.length()>160000)log.setText(log.getText().subSequence(log.length()-120000,log.length()));
    if(diagnosticView!=null)diagnosticView.setText(log.getText());
    if(s.startsWith("AOA START result="))connectStatus.setText("Handshake berhasil. Mulai ACCESSORY, lalu tekan Hubungkan lagi di HOST.");
    else if(s.startsWith("Accessory ready"))connectStatus.setText("Menunggu HOST memulai sesi");
    else if(s.startsWith("Protocol 4 negotiation OK"))progress.setText("Terhubung • sesi berlangsung");
    else if(s.startsWith("QUEUE END:")){progress.setText("Sesi antrean selesai • lihat status setiap file");speedLine.setText("0.00 MB/s");}
    else if(s.startsWith("PASS:")){progress.setText("Selesai • SHA-256 terverifikasi");bar.setProgress(1000);if(sessionMode==TransferEngine.BASELINE)amountLine.setText("Benchmark dua arah selesai");}
    else if(s.startsWith("ERROR:")||s.startsWith("Cancelled:")||s.startsWith("Cancel requested")){progress.setText(s.startsWith("ERROR:")?"Terputus • sambungkan lagi untuk lanjut":"Sesi dihentikan • checkpoint disimpan");connectStatus.setText("Koneksi berhenti. Lihat diagnostik, lalu hubungkan kembali.");speedLine.setText("0.00 MB/s");}
    else if(s.startsWith("No host-visible")||s.startsWith("No unique AOA")||s.startsWith("Expected exactly one")||s.startsWith("USB permission callback"))connectStatus.setText(s);
  });}
  private PendingIntent permission(){return PendingIntent.getBroadcast(this,0,new Intent(PERM).setPackage(getPackageName()),(Build.VERSION.SDK_INT>=31?PendingIntent.FLAG_MUTABLE:0));}
  private void stop(){cancelled=true;CompletableFuture<Boolean> waiting=pendingApproval.get();if(waiting!=null)waiting.complete(false);closeDiscovery();if(approvalDialog!=null)approvalDialog.dismiss();Closeable c=active;if(c!=null)new Thread(()->{try{c.close();}catch(Exception ignored){}}).start();note("Cancel requested");}
  private void start(String name,Task t){
    if(!busy.compareAndSet(false,true)){note("Session already active");return;}cancelled=false;negotiated=false;mode=name;touch();
    runOnUiThread(()->{controls(false);connectStatus.setText("Menghubungkan…");reconnect.setVisibility(View.GONE);speedLine.setText("0.00 MB/s");});
    worker.execute(()->{try{t.run();}catch(Exception e){note((cancelled?"Cancelled: ":"ERROR: ")+e);note("Reconnect both devices and start the SAME queue to resume verified checkpoints.");}finally{Closeable c=active;active=null;if(c!=null)try{c.close();}catch(Exception ignored){}busy.set(false);runOnUiThread(()->{if(!destroyed){controls(true);if(lanTimedOut&&!cancelled){lanTimedOut=false;mainHandler.post(()->smartFallback());}reconnect.setVisibility(View.VISIBLE);speedLine.setText("0.00 MB/s");if(negotiated){for(QueueRow r:queueRows.values()){r.rate=0;if("Mengirim".equals(r.state)||"Menerima".equals(r.state)||"Melanjutkan".equals(r.state)){r.state="Terhenti";r.speed.setText("Terhenti • lanjutkan antrean");}}summarizeQueue();}}});}});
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
    return !storage&&mtp;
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
        public int window(){return sessionPerformance==2?32:4;}
        public void batch(byte[][] b,int count,boolean tx)throws IOException{
          if(!sessionTurbo){TransferEngine.Wire.super.batch(b,count,tx);return;}
          asyncBatch(conn,tx?fo:fi,b,count,tx);
        }
      });}finally{closePool();conn.releaseInterface(chosen);}
    });
  }
  private void bulk(UsbDeviceConnection c,UsbEndpoint ep,byte[] b)throws IOException{
    int offset=0,zeros=0;
    long deadline=SystemClock.elapsedRealtime()+((sessionMode==TransferEngine.SEND||sessionMode==TransferEngine.RECEIVE)&&b.length==TransferEngine.CONTROL?600000:15000);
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
  private void queueSlot(int slot,int frame,byte[][] data,boolean tx)throws IOException{
    if(cancelled)throw new IOException("Cancelled");
    ByteBuffer b=asyncBuffers[slot];b.clear();if(tx){b.put(data[frame]);b.flip();}
    if(!asyncPool[slot].queue(b))throw new IOException("USB queue failed");
  }
  private void asyncBatch(UsbDeviceConnection conn,UsbEndpoint ep,byte[][] data,int count,boolean tx)throws IOException{
    int depth=sessionPerformance==1?4:adaptiveDepth;
    if(asyncPool==null||asyncEndpoint!=ep||asyncPool.length!=depth){
      boolean newDirection=asyncEndpoint!=ep;
      closePool();
      if(newDirection&&sessionPerformance==2){adaptiveDepth=4;tuneWindows=0;bestDepth=4;bestRate=0;trialRate=0;depth=4;}
      asyncEndpoint=ep;asyncPool=new UsbRequest[depth];asyncBuffers=new ByteBuffer[depth];
      for(int i=0;i<depth;i++){asyncPool[i]=new UsbRequest();if(!asyncPool[i].initialize(conn,ep))throw new IOException("USB queue initialize failed");asyncBuffers[i]=ByteBuffer.allocateDirect(TransferEngine.FRAME);}
    }
    int[] frames=new int[depth];Arrays.fill(frames,-1);int submitted=0,finished=0;
    long start=System.nanoTime();
    try{
      for(int slot=0;slot<depth&&submitted<count;slot++){frames[slot]=submitted;queueSlot(slot,submitted++,data,tx);}
      while(finished<count){
        if(cancelled)throw new IOException("Cancelled");
        UsbRequest r=conn.requestWait(15000);int slot=-1;
        for(int j=0;j<depth;j++)if(asyncPool[j]==r){slot=j;break;}
        if(slot<0||frames[slot]<0)throw new IOException("Unexpected USB completion");
        ByteBuffer b=asyncBuffers[slot];if(b.position()!=TransferEngine.FRAME)throw new IOException("Short/zero USB completion "+b.position()+"; reset and use Stable");
        if(!tx){b.flip();b.get(data[frames[slot]]);}finished++;touch();frames[slot]=-1;
        if(submitted<count){frames[slot]=submitted;queueSlot(slot,submitted++,data,tx);}
      }
      if(sessionPerformance==2&&count>=32&&tuneWindows<12){
        double rate=count*(double)TransferEngine.FRAME/Math.max(1,System.nanoTime()-start)*1000;
        trialRate+=rate;tuneWindows++;
        if(tuneWindows%4==0){double avg=trialRate/4;note(String.format(Locale.US,"HyperTurbo depth=%d USB-window %.2f MB/s",depth,avg));
          if(avg>bestRate){bestRate=avg;bestDepth=depth;}trialRate=0;
          adaptiveDepth=tuneWindows==4?8:tuneWindows==8?16:bestDepth;
          if(tuneWindows==12)note("HyperTurbo selected depth="+bestDepth+" for "+(tx?"TX":"RX"));
        }
      }
    }catch(Exception e){for(UsbRequest r:asyncPool)if(r!=null)try{r.cancel();}catch(Exception ignored){}throw new IOException("Async session aborted; no automatic replay: "+e,e);}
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
        if(SystemClock.elapsedRealtime()-lastIo>((sessionMode==TransferEngine.SEND||sessionMode==TransferEngine.RECEIVE)?600000:120000)){note("Accessory idle watchdog");stop();}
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
  @Override protected void onStop(){super.onStop();if(!busy.get()&&currentScreen==CONNECT&&!directMode&&!scanningQr){closeDiscovery();autoStarted=false;}}
  @Override protected void onResume(){super.onResume();if(currentScreen==CONNECT&&!directMode)mainHandler.post(()->maybeAutoDiscover());}
  @Override protected void onDestroy(){destroyed=true;mainHandler.removeCallbacks(linkPoll);stop();closeLocalNetwork();unregisterReceiver(events);worker.shutdownNow();super.onDestroy();}
}
