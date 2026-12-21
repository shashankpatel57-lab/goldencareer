package com.babymonitor.privateapp;

import android.util.Base64;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.SecureRandom;
import javax.crypto.Cipher;
import javax.crypto.spec.GCMParameterSpec;
import javax.crypto.spec.SecretKeySpec;

public final class CryptoUtil {
    private CryptoUtil(){}
    public static String sha256Hex(String s){
        try{byte[] d=MessageDigest.getInstance("SHA-256").digest(s.getBytes(StandardCharsets.UTF_8));StringBuilder b=new StringBuilder();for(byte x:d)b.append(String.format("%02x",x));return b.toString();}catch(Exception e){return "00000000000000000000000000000000";}
    }
    private static SecretKeySpec key(String secret)throws Exception{byte[] d=MessageDigest.getInstance("SHA-256").digest(secret.getBytes(StandardCharsets.UTF_8));return new SecretKeySpec(d,"AES");}
    public static String encrypt(String secret,String plain){
        try{byte[] iv=new byte[12];new SecureRandom().nextBytes(iv);Cipher c=Cipher.getInstance("AES/GCM/NoPadding");c.init(Cipher.ENCRYPT_MODE,key(secret),new GCMParameterSpec(128,iv));byte[] ct=c.doFinal(plain.getBytes(StandardCharsets.UTF_8));byte[] all=new byte[iv.length+ct.length];System.arraycopy(iv,0,all,0,iv.length);System.arraycopy(ct,0,all,iv.length,ct.length);return Base64.encodeToString(all,Base64.NO_WRAP|Base64.URL_SAFE);}catch(Exception e){return "";}
    }
    public static String decrypt(String secret,String encoded){
        try{byte[] all=Base64.decode(encoded,Base64.NO_WRAP|Base64.URL_SAFE);if(all.length<29)return null;byte[] iv=new byte[12];byte[] ct=new byte[all.length-12];System.arraycopy(all,0,iv,0,12);System.arraycopy(all,12,ct,0,ct.length);Cipher c=Cipher.getInstance("AES/GCM/NoPadding");c.init(Cipher.DECRYPT_MODE,key(secret),new GCMParameterSpec(128,iv));return new String(c.doFinal(ct),StandardCharsets.UTF_8);}catch(Exception e){return null;}
    }
    public static String babyTopic(String code){return "bm2b_"+sha256Hex(code.replace("-","").toUpperCase()).substring(0,32);}
    public static String parentTopic(String code,String parentId,String sessionId){return "bm2p_"+sha256Hex(code+":"+parentId+":"+sessionId).substring(0,32);}
}
