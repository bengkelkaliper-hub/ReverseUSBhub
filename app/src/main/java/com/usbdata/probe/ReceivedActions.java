package com.usbdata.probe;

import android.app.*;
import android.content.*;
import android.net.Uri;
import android.provider.Settings;
import android.provider.DocumentsContract;
import android.webkit.MimeTypeMap;
import java.io.*;
import java.util.Locale;

final class ReceivedActions {
 static String mime(String name){
  String n=name.toLowerCase(Locale.ROOT);
  if(n.endsWith(".apk"))return "application/vnd.android.package-archive";
  if(n.endsWith(".apks")||n.endsWith(".xapk")||n.endsWith(".apkm")||n.endsWith(".zip"))return "application/zip";
  if(n.endsWith(".rar"))return "application/vnd.rar";
  if(n.endsWith(".7z"))return "application/x-7z-compressed";
  int dot=n.lastIndexOf('.');String type=dot<0?null:MimeTypeMap.getSingleton().getMimeTypeFromExtension(n.substring(dot+1));
  return type==null?"application/octet-stream":type;
 }
 static String label(String name){
  String t=mime(name);if(t.equals("application/vnd.android.package-archive"))return "Instal";
  if(t.startsWith("audio/")||t.startsWith("video/"))return "Putar";
  if(t.startsWith("image/"))return "Lihat";
  return "Buka dengan";
 }
 static void browse(Activity a){
  Intent i=new Intent(Intent.ACTION_OPEN_DOCUMENT).addCategory(Intent.CATEGORY_OPENABLE).setType("*/*");
  i.putExtra(DocumentsContract.EXTRA_INITIAL_URI,DocumentsContract.buildDocumentUri("com.android.externalstorage.documents","primary:Download/ShareC"));
  try{a.startActivityForResult(i,105);}catch(ActivityNotFoundException e){message(a,"Folder ShareC","Buka Download/ShareC melalui pengelola file perangkat.");}
 }
 static void message(Activity a,String title,String text){new AlertDialog.Builder(a).setTitle(title).setMessage(text).setPositiveButton("OK",null).show();}
 static void open(Activity a,Uri uri,String name,boolean generic){
  if(uri==null||!"content".equals(uri.getScheme())){browse(a);return;}
  try(InputStream in=a.getContentResolver().openInputStream(uri)){if(in==null)throw new IOException("Missing file");}
  catch(Exception e){new AlertDialog.Builder(a).setTitle("File tidak tersedia").setMessage("File mungkin dipindahkan atau dihapus. Cari di Download/ShareC.").setPositiveButton("Buka folder",(d,w)->browse(a)).setNegativeButton("Tutup",null).show();return;}
  String type=mime(name);boolean apk=type.equals("application/vnd.android.package-archive")&&!generic;
  if(apk&&!a.getPackageManager().canRequestPackageInstalls()){
   new AlertDialog.Builder(a).setTitle("Izin instalasi aplikasi").setMessage("Android memerlukan izin instalasi dari ShareC. Aktifkan hanya jika Anda mempercayai file APK ini, lalu kembali dan tekan Instal lagi.").setPositiveButton("Pengaturan",(d,w)->{try{a.startActivity(new Intent(Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES,Uri.parse("package:"+a.getPackageName())));}catch(ActivityNotFoundException e){message(a,"Pengaturan","Buka pengaturan instal aplikasi tidak dikenal secara manual.");}}).setNegativeButton("Batal",null).show();return;
  }
  Intent view=new Intent(Intent.ACTION_VIEW).setDataAndType(uri,generic?"*/*":type);
  view.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION);
  view.setClipData(ClipData.newRawUri(name,uri));
  Intent chooser=Intent.createChooser(view,apk?"Instal APK":"Buka dengan");
  chooser.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION);
  chooser.setClipData(view.getClipData());
  try{a.startActivity(chooser);}catch(ActivityNotFoundException|SecurityException e){message(a,"Tidak ada aplikasi yang sesuai","Buka folder ShareC atau instal aplikasi yang mendukung jenis file ini.");}
 }
}
