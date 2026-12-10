package com.usbdata.probe;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.Base64;

final class HotspotCode {
 static final String PREFIX="SHAREC-HOTSPOT-1:";
 final String ssid,password;final boolean wpa3;
 HotspotCode(String s,String p,boolean w)throws IOException{
  if(s==null||s.isEmpty()||s.getBytes(StandardCharsets.UTF_8).length>32||s.codePoints().anyMatch(Character::isISOControl))throw new IOException("Invalid hotspot SSID");
  if(p==null||p.length()<8||p.length()>63||!p.chars().allMatch(c->c>=32&&c<=126))throw new IOException("Invalid hotspot password");
  ssid=s;password=p;wpa3=w;
 }
 private static String enc(String x){return Base64.getUrlEncoder().withoutPadding().encodeToString(x.getBytes(StandardCharsets.UTF_8));}
 private static String dec(String x)throws IOException{
  try{String s=new String(Base64.getUrlDecoder().decode(x),StandardCharsets.UTF_8);if(!enc(s).equals(x))throw new IOException("Invalid QR encoding");return s;}catch(IllegalArgumentException e){throw new IOException("Invalid QR encoding",e);}
 }
 String encode(){return PREFIX+(wpa3?"3":"2")+":"+enc(ssid)+":"+enc(password);}
 static HotspotCode parse(String text)throws IOException{
  if(text==null||text.length()>256||!text.startsWith(PREFIX))throw new IOException("Not a ShareC hotspot QR");
  String[] fields=text.substring(PREFIX.length()).split(":",-1);
  if(fields.length!=3||(!fields[0].equals("2")&&!fields[0].equals("3")))throw new IOException("Invalid hotspot QR");
  return new HotspotCode(dec(fields[1]),dec(fields[2]),fields[0].equals("3"));
 }
}
