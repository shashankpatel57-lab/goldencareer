package com.babymonitor.privateapp;

import org.webrtc.*;
import java.util.Collections;

public final class BabyPeer extends PeerBase {
    public interface Listener { void onIceState(PeerConnection.IceConnectionState s); void onControl(String msg); }
    private final Listener listener;
    public BabyPeer(RtcRuntime rtc, Sender sender, VideoTrack video, AudioTrack audio, Listener listener){
        super(rtc,sender); this.listener=listener;
        pc.addTrack(video, Collections.singletonList("baby"));
        pc.addTrack(audio, Collections.singletonList("baby"));
    }
    @Override protected void onRemoteDescriptionSet(SessionDescription d){
        if(d.type== SessionDescription.Type.OFFER){
            pc.createAnswer(new SimpleSdpObserver(){
                @Override public void onCreateSuccess(SessionDescription answer){
                    pc.setLocalDescription(new SimpleSdpObserver(){@Override public void onSetSuccess(){sender.send(SignalUtil.sdp(answer));}},answer);
                }
            },new MediaConstraints());
        }
    }
    @Override protected void onRemoteTrack(MediaStreamTrack track){ if(track instanceof AudioTrack)((AudioTrack)track).setEnabled(true); }
    @Override protected void onDataMessage(String s){ if(listener!=null)listener.onControl(s); }
    @Override protected void onIceState(PeerConnection.IceConnectionState s){ if(listener!=null)listener.onIceState(s); }
    public void sendTelemetry(String s){sendData(s);}
}
