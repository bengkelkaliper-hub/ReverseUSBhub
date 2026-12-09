package com.usbdata.probe;
import android.content.*;
import android.database.*;
import android.net.Uri;
import android.os.*;
import android.provider.OpenableColumns;
import java.io.*;

public final class LegacyReceivedProvider extends ContentProvider {
 public boolean onCreate(){return true;}
 static Uri uri(Context c,File f){return new Uri.Builder().scheme("content").authority(c.getPackageName()+".received").appendPath(f.getName()).build();}
 private File file(Uri uri)throws IOException{
  if(!("content".equals(uri.getScheme()))||!uri.getAuthority().equals(getContext().getPackageName()+".received")||uri.getPathSegments().size()!=1)throw new FileNotFoundException();
  File root=new File(Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_DOWNLOADS),"ShareC").getCanonicalFile();
  String name=TransferEngine.safeName(uri.getLastPathSegment());
  File f=new File(root,name).getCanonicalFile();
  if(!root.equals(f.getParentFile())||!f.isFile()||!f.canRead())throw new FileNotFoundException();
  return f;
 }
 public String getType(Uri uri){try{return ReceivedActions.mime(file(uri).getName());}catch(IOException e){return "application/octet-stream";}}
 public ParcelFileDescriptor openFile(Uri uri,String mode)throws FileNotFoundException{
  if(!"r".equals(mode))throw new FileNotFoundException("Read only");
  try{return ParcelFileDescriptor.open(file(uri),ParcelFileDescriptor.MODE_READ_ONLY);}catch(IOException e){throw new FileNotFoundException(e.getMessage());}
 }
 public Cursor query(Uri uri,String[] projection,String selection,String[] args,String sort){
  String[] cols=projection==null?new String[]{OpenableColumns.DISPLAY_NAME,OpenableColumns.SIZE}:projection;
  MatrixCursor cursor=new MatrixCursor(cols);
  try{File f=file(uri);Object[] values=new Object[cols.length];for(int i=0;i<cols.length;i++){if(OpenableColumns.DISPLAY_NAME.equals(cols[i]))values[i]=f.getName();else if(OpenableColumns.SIZE.equals(cols[i]))values[i]=f.length();}cursor.addRow(values);}catch(IOException ignored){}
  return cursor;
 }
 public Uri insert(Uri u,ContentValues v){throw new UnsupportedOperationException();}
 public int update(Uri u,ContentValues v,String s,String[] a){throw new UnsupportedOperationException();}
 public int delete(Uri u,String s,String[] a){throw new UnsupportedOperationException();}
}
