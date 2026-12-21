package com.babymonitor.privateapp;

import android.util.Base64;
import org.webrtc.IceCandidate;
import org.webrtc.SessionDescription;

import java.nio.charset.StandardCharsets;

public final class SignalUtil {
    private SignalUtil() {}
    public static String enc(String s){ return Base64.encodeToString(s.getBytes(StandardCharsets.UTF_8), Base64.NO_WRAP|Base64.URL_SAFE); }
    public static String dec(String s){ return new String(Base64.decode(s, Base64.NO_WRAP|Base64.URL_SAFE), StandardCharsets.UTF_8); }
    public static String sdp(SessionDescription d){ return "SDP|"+d.type.canonicalForm()+"|"+enc(d.description); }
    public static String ice(IceCandidate c){ return "ICE|"+enc(c.sdpMid==null?"":c.sdpMid)+"|"+c.sdpMLineIndex+"|"+enc(c.sdp); }
    public static SessionDescription parseSdp(String[] p){
        SessionDescription.Type t = SessionDescription.Type.fromCanonicalForm(p[1]);
        return new SessionDescription(t, dec(p[2]));
    }
    public static IceCandidate parseIce(String[] p){ return new IceCandidate(dec(p[1]), Integer.parseInt(p[2]), dec(p[3])); }
}
