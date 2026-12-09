package com.usbdata.probe;
import android.Manifest;
import android.app.*;
import android.os.*;
import android.content.*;
import android.content.pm.*;
import android.database.Cursor;
import android.graphics.Color;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.net.Uri;
import android.provider.MediaStore;
import android.provider.OpenableColumns;
import android.text.*;
import android.view.*;
import android.widget.*;
import java.io.File;
import java.util.*;
import java.util.concurrent.*;

public class PickerActivity extends Activity {
 static final int BLUE=0xff1764ed,DARK=0xff10254b,MUTED=0xff62748d,BG=0xfff1f5fb;
 static final String[] TABS={"Aplikasi","Musik","Video","Gambar","File"};
 static final String[] SYMBOLS={"APK","♫","▶","▧","DOC"};
 static class Part {
  final String uri,name;final long size;
  Part(String u,String n,long s){uri=u;name=n;size=s;}
 }
 static class Entry {
  final String key,title,detail,pkg;final int kind;final List<Part> parts;
  Entry(String k,String t,String d,String p,int i,List<Part> a){key=k;title=t;detail=d;pkg=p;kind=i;parts=a;}
  long size(){long n=0;for(Part p:parts)n+=p.size;return n;}
 }
 final ExecutorService worker=Executors.newSingleThreadExecutor();
 final LinkedHashMap<String,Entry> selected=new LinkedHashMap<>(),extra=new LinkedHashMap<>();
 final ArrayList<Entry> items=new ArrayList<>(),visible=new ArrayList<>();
 final Button[] tabs=new Button[5];
 int category,generation;boolean dead,requesting;
 TextView status,summary;EditText search;Button browse,permit,next;BaseAdapter adapter;
 int dp(int n){return Math.round(n*getResources().getDisplayMetrics().density);}
 GradientDrawable bg(int c,int r){GradientDrawable d=new GradientDrawable();d.setColor(c);d.setCornerRadius(dp(r));return d;}
 TextView label(String s,int z,int c){TextView t=new TextView(this);t.setText(s);t.setTextSize(z);t.setTextColor(c);return t;}
 Button button(String s,int c,int fg){Button b=new Button(this);b.setText(s);b.setAllCaps(false);b.setTextColor(fg);b.setTextSize(14);b.setBackground(bg(c,12));b.setMinHeight(dp(44));b.setPadding(dp(10),dp(6),dp(10),dp(6));b.setStateListAnimator(null);return b;}
 LinearLayout col(){LinearLayout x=new LinearLayout(this);x.setOrientation(1);return x;}
 LinearLayout row(){LinearLayout x=new LinearLayout(this);x.setGravity(Gravity.CENTER_VERTICAL);return x;}
 void add(LinearLayout x,View v){x.addView(v,new LinearLayout.LayoutParams(-1,-2));}
 String amount(long n){return n>=1000000000?String.format(Locale.US,"%.2f GB",n/1e9):n>=1000000?String.format(Locale.US,"%.2f MB",n/1e6):n>=1000?String.format(Locale.US,"%.1f KB",n/1e3):n+" B";}
 @Override public void onCreate(Bundle b){
  super.onCreate(b);getWindow().setStatusBarColor(BLUE);getWindow().setNavigationBarColor(BG);
  LinearLayout root=col();root.setBackgroundColor(BG);
  root.setOnApplyWindowInsetsListener((v,i)->{if(Build.VERSION.SDK_INT>=30){android.graphics.Insets x=i.getInsets(WindowInsets.Type.systemBars()|WindowInsets.Type.displayCutout()|WindowInsets.Type.ime());v.setPadding(x.left,x.top,x.right,x.bottom);}else v.setPadding(i.getSystemWindowInsetLeft(),i.getSystemWindowInsetTop(),i.getSystemWindowInsetRight(),i.getSystemWindowInsetBottom());return i;});
  LinearLayout top=row();top.setBackgroundColor(BLUE);top.setPadding(dp(12),dp(10),dp(12),dp(10));
  Button back=button("‹",0xff3579e9,Color.WHITE);back.setContentDescription("Kembali");back.setOnClickListener(v->finish());top.addView(back,new LinearLayout.LayoutParams(dp(48),dp(48)));
  TextView title=label("Pilih file",24,Color.WHITE);title.setTypeface(Typeface.DEFAULT_BOLD);title.setPadding(dp(14),0,0,0);top.addView(title);add(root,top);
  HorizontalScrollView hs=new HorizontalScrollView(this);hs.setHorizontalScrollBarEnabled(false);LinearLayout strip=row();strip.setPadding(dp(8),dp(8),dp(8),dp(8));hs.addView(strip);
  for(int i=0;i<5;i++){final int k=i;tabs[i]=button(TABS[i],Color.WHITE,MUTED);LinearLayout.LayoutParams p=new LinearLayout.LayoutParams(-2,dp(44));p.rightMargin=dp(6);strip.addView(tabs[i],p);tabs[i].setOnClickListener(v->tab(k));}add(root,hs);
  search=new EditText(this);search.setSingleLine(true);search.setTextSize(15);search.setHint("Cari file atau aplikasi");search.setPadding(dp(12),0,dp(12),0);search.setBackground(bg(Color.WHITE,12));LinearLayout.LayoutParams sp=new LinearLayout.LayoutParams(-1,dp(48));sp.setMargins(dp(12),0,dp(12),dp(8));root.addView(search,sp);
  search.addTextChangedListener(new TextWatcher(){public void beforeTextChanged(CharSequence s,int a,int c,int f){}public void onTextChanged(CharSequence s,int a,int b,int c){filter();}public void afterTextChanged(Editable e){}});
  status=label("",12,MUTED);status.setPadding(dp(14),dp(4),dp(14),dp(6));add(root,status);
  LinearLayout tools=row();tools.setPadding(dp(12),0,dp(12),dp(8));permit=button("Izinkan media",0xffe0ebff,BLUE);permit.setOnClickListener(v->request(true));tools.addView(permit,new LinearLayout.LayoutParams(0,-2,1));
  browse=button("Jelajahi file",0xffe0ebff,BLUE);browse.setOnClickListener(v->browse());LinearLayout.LayoutParams bp=new LinearLayout.LayoutParams(0,-2,1);bp.leftMargin=dp(8);tools.addView(browse,bp);add(root,tools);
  ListView list=new ListView(this);list.setBackgroundColor(Color.WHITE);
  adapter=new BaseAdapter(){
   public int getCount(){return visible.size();}public Object getItem(int i){return visible.get(i);}public long getItemId(int i){return i;}
   public View getView(int i,View old,ViewGroup parent){
    Entry e=visible.get(i);LinearLayout r=row();r.setPadding(dp(12),dp(10),dp(8),dp(10));r.setMinimumHeight(dp(68));
    ImageView icon=new ImageView(PickerActivity.this);TextView glyph=label(SYMBOLS[e.kind],15,BLUE);glyph.setGravity(Gravity.CENTER);glyph.setBackground(bg(0xffe9f1ff,12));FrameLayout tile=new FrameLayout(PickerActivity.this);tile.addView(glyph,new FrameLayout.LayoutParams(-1,-1));tile.addView(icon,new FrameLayout.LayoutParams(-1,-1));r.addView(tile,new LinearLayout.LayoutParams(dp(46),dp(46)));
    if(e.pkg!=null)try{icon.setImageDrawable(getPackageManager().getApplicationIcon(e.pkg));glyph.setVisibility(View.INVISIBLE);}catch(Exception ignored){}
    LinearLayout info=col();info.setPadding(dp(12),0,dp(8),0);TextView name=label(e.title,15,DARK);name.setMaxLines(2);name.setEllipsize(TextUtils.TruncateAt.END);name.setTypeface(Typeface.DEFAULT_BOLD);add(info,name);TextView detail=label(e.detail+" • "+amount(e.size()),12,MUTED);detail.setMaxLines(2);add(info,detail);r.addView(info,new LinearLayout.LayoutParams(0,-2,1));
    CheckBox check=new CheckBox(PickerActivity.this);check.setChecked(selected.containsKey(e.key));check.setClickable(false);check.setFocusable(false);r.addView(check,new LinearLayout.LayoutParams(dp(44),-2));r.setBackgroundColor(selected.containsKey(e.key)?0xffedf4ff:Color.WHITE);return r;
   }
  };list.setAdapter(adapter);list.setOnItemClickListener((p,v,i,id)->toggle(visible.get(i)));root.addView(list,new LinearLayout.LayoutParams(-1,0,1));
  LinearLayout foot=row();foot.setBackgroundColor(Color.WHITE);foot.setPadding(dp(14),dp(10),dp(14),dp(10));summary=label("",14,DARK);foot.addView(summary,new LinearLayout.LayoutParams(0,-2,1));next=button("Lanjut ›",BLUE,Color.WHITE);next.setOnClickListener(v->complete());foot.addView(next,new LinearLayout.LayoutParams(dp(116),dp(48)));add(root,foot);
  setContentView(root);root.requestApplyInsets();update();tab(0);
 }
 void tab(int k){category=k;search.setText("");for(int i=0;i<5;i++){tabs[i].setBackground(bg(i==k?BLUE:Color.WHITE,12));tabs[i].setTextColor(i==k?Color.WHITE:MUTED);}permit.setVisibility(k>0&&k<4?View.VISIBLE:View.GONE);browse.setVisibility(k==0?View.GONE:View.VISIBLE);load();if(k>0&&k<4&&!allowed(k))request(false);}
 String[] permissions(int k){if(Build.VERSION.SDK_INT<33)return new String[]{Manifest.permission.READ_EXTERNAL_STORAGE};if(k==1)return new String[]{Manifest.permission.READ_MEDIA_AUDIO};if(Build.VERSION.SDK_INT>=34)return new String[]{Manifest.permission.READ_MEDIA_IMAGES,Manifest.permission.READ_MEDIA_VIDEO,Manifest.permission.READ_MEDIA_VISUAL_USER_SELECTED};return new String[]{k==2?Manifest.permission.READ_MEDIA_VIDEO:Manifest.permission.READ_MEDIA_IMAGES};}
 boolean allowed(int k){if(k==0||k==4)return true;String p=Build.VERSION.SDK_INT<33?Manifest.permission.READ_EXTERNAL_STORAGE:k==1?Manifest.permission.READ_MEDIA_AUDIO:k==2?Manifest.permission.READ_MEDIA_VIDEO:Manifest.permission.READ_MEDIA_IMAGES;return checkSelfPermission(p)==PackageManager.PERMISSION_GRANTED||(k>=2&&Build.VERSION.SDK_INT>=34&&checkSelfPermission(Manifest.permission.READ_MEDIA_VISUAL_USER_SELECTED)==PackageManager.PERMISSION_GRANTED);}
 void request(boolean explicit){if(category<1||category>3||requesting||(!explicit&&allowed(category)))return;requesting=true;requestPermissions(permissions(category),71);}
 @Override public void onRequestPermissionsResult(int r,String[] p,int[] g){super.onRequestPermissionsResult(r,p,g);if(r==71){requesting=false;load();}}
 void load(){
  final int k=category,token=++generation;items.clear();filter();status.setText("Memuat "+TABS[k]+"…");
  if(!allowed(k)){status.setText("Izin belum tersedia. Jelajahi file atau berikan izin.");return;}
  final ArrayList<Entry> extras=new ArrayList<>(extra.values());
  worker.execute(()->{ArrayList<Entry> result=new ArrayList<>();String msg;
   try{if(k==0){apps(result);msg="APK asli • tanpa data aplikasi";}else if(k==4){if(Build.VERSION.SDK_INT>=29)media(result,MediaStore.Downloads.EXTERNAL_CONTENT_URI,k);msg="Unduhan yang dapat diakses • jelajahi folder lain";}else{media(result,k==1?MediaStore.Audio.Media.EXTERNAL_CONTENT_URI:k==2?MediaStore.Video.Media.EXTERNAL_CONTENT_URI:MediaStore.Images.Media.EXTERNAL_CONTENT_URI,k);msg="Media yang diizinkan Android";}}
   catch(Exception e){msg="Akses terbatas • gunakan jelajahi file";}
   HashSet<String> keys=new HashSet<>();for(Entry e:result)keys.add(e.key);for(Entry e:extras)if(k!=0&&(k==4||e.kind==k)&&keys.add(e.key))result.add(e);
   result.sort((a,b)->a.title.compareToIgnoreCase(b.title));final String message=msg;
   runOnUiThread(()->{if(dead||generation!=token)return;items.addAll(result);status.setText(message+" • "+result.size()+" item");filter();});
  });
 }
 void apps(List<Entry> result){
  PackageManager pm=getPackageManager();Set<String> seen=new HashSet<>();
  for(ResolveInfo ri:pm.queryIntentActivities(new Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER),0)){
   ApplicationInfo a=ri.activityInfo.applicationInfo;String pkg=a.packageName;if(!seen.add(pkg)||pkg.equals(getPackageName()))continue;
   try{File f=new File(a.sourceDir);if(!f.isFile()||!f.canRead())continue;ArrayList<Part> parts=new ArrayList<>();boolean split=a.splitSourceDirs!=null&&a.splitSourceDirs.length>0;
    parts.add(new Part(Uri.fromFile(f).toString(),pkg+(split?"--base":"")+".apk",f.length()));
    if(split)for(String path:a.splitSourceDirs){File x=new File(path);if(!x.isFile()||!x.canRead())throw new java.io.IOException("unreadable split");parts.add(new Part(Uri.fromFile(x).toString(),pkg+"--"+x.getName(),x.length()));}
    if(parts.size()<=TransferEngine.MAX_FILES)result.add(new Entry("app:"+pkg,a.loadLabel(pm).toString(),split?parts.size()+" split APK • terpisah":"APK tunggal",pkg,0,parts));
   }catch(Exception ignored){}
  }
 }
 void media(List<Entry> result,Uri uri,int k){
  try(Cursor c=getContentResolver().query(uri,new String[]{"_id","_display_name","_size"},null,null,"_display_name ASC")){
   if(c==null)return;while(c.moveToNext()&&!Thread.currentThread().isInterrupted()){if(c.isNull(1)||c.isNull(2)||c.getLong(2)<0)continue;
    String name=c.getString(1);try{TransferEngine.safeName(name);}catch(Exception e){continue;}String u=ContentUris.withAppendedId(uri,c.getLong(0)).toString();Part p=new Part(u,name,c.getLong(2));result.add(new Entry(u,name,TABS[k],null,k,Collections.singletonList(p)));
   }
  }
 }
 void filter(){if(adapter==null)return;String q=search.getText().toString().toLowerCase(Locale.ROOT);visible.clear();for(Entry e:items)if(e.title.toLowerCase(Locale.ROOT).contains(q)||(e.pkg!=null&&e.pkg.toLowerCase(Locale.ROOT).contains(q)))visible.add(e);adapter.notifyDataSetChanged();}
 int count(){int n=0;for(Entry e:selected.values())n+=e.parts.size();return n;}
 void toggle(Entry e){if(selected.containsKey(e.key))selected.remove(e.key);else if(count()+e.parts.size()>TransferEngine.MAX_FILES){Toast.makeText(this,"Maksimal 100 file termasuk split APK",0).show();return;}else selected.put(e.key,e);update();adapter.notifyDataSetChanged();}
 void update(){long n=0;for(Entry e:selected.values())n+=e.size();summary.setText(selected.size()+" dipilih • "+count()+" file\n"+amount(n));next.setEnabled(!selected.isEmpty());next.setAlpha(selected.isEmpty()?.5f:1f);}
 void browse(){Intent i=new Intent(Intent.ACTION_OPEN_DOCUMENT).addCategory(Intent.CATEGORY_OPENABLE).setType(category==1?"audio/*":category==2?"video/*":category==3?"image/*":"*/*");i.putExtra(Intent.EXTRA_ALLOW_MULTIPLE,true);i.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION|Intent.FLAG_GRANT_PERSISTABLE_URI_PERMISSION);startActivityForResult(i,70);}
 @Override protected void onActivityResult(int r,int result,Intent data){
  super.onActivityResult(r,result,data);if(r!=70||result!=RESULT_OK||data==null)return;final int k=category;
  LinkedHashSet<Uri> uris=new LinkedHashSet<>();if(data.getClipData()!=null)for(int i=0;i<data.getClipData().getItemCount();i++)uris.add(data.getClipData().getItemAt(i).getUri());else if(data.getData()!=null)uris.add(data.getData());
  for(Uri u:uris)try{getContentResolver().takePersistableUriPermission(u,Intent.FLAG_GRANT_READ_URI_PERMISSION);}catch(SecurityException ignored){}
  worker.execute(()->{ArrayList<Entry> found=new ArrayList<>();for(Uri u:uris)try(Cursor c=getContentResolver().query(u,new String[]{OpenableColumns.DISPLAY_NAME,OpenableColumns.SIZE},null,null,null)){if(c!=null&&c.moveToFirst()&&!c.isNull(0)&&!c.isNull(1)&&c.getLong(1)>=0){String name=TransferEngine.safeName(c.getString(0));Part p=new Part(u.toString(),name,c.getLong(1));found.add(new Entry(p.uri,name,"Penyimpanan",null,k,Collections.singletonList(p)));}}catch(Exception ignored){}
   runOnUiThread(()->{if(dead)return;int skipped=uris.size()-found.size();for(Entry e:found){extra.put(e.key,e);if(!selected.containsKey(e.key)){if(count()+e.parts.size()<=TransferEngine.MAX_FILES)selected.put(e.key,e);else skipped++;}}if(skipped>0)Toast.makeText(this,skipped+" file dilewati (akses, ukuran atau batas 100)",1).show();update();load();});
  });
 }
 void complete(){ArrayList<String> uris=new ArrayList<>(),names=new ArrayList<>();HashSet<String> seen=new HashSet<>();for(Entry e:selected.values())for(Part p:e.parts)if(seen.add(p.uri)){uris.add(p.uri);names.add(p.name);}if(uris.isEmpty())return;Intent i=new Intent();i.putStringArrayListExtra("sources",uris);i.putStringArrayListExtra("names",names);setResult(RESULT_OK,i);finish();}
 @Override protected void onDestroy(){dead=true;worker.shutdownNow();super.onDestroy();}
}
