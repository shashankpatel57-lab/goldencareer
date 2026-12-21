package com.babymonitor.privateapp;

import org.webrtc.*;
import java.util.Collections;

public final class ParentPeer extends PeerBase {
    public interface Listener { void onIceState(PeerConnection.IceConnectionState s); void onRemoteVideo(VideoTrack t); void onRemoteAudio(AudioTrack t); void onTelemetry(String msg); }
    private final Listener listener; private final AudioTrack localAudio;
    public ParentPeer(RtcRuntime rtc, Sender sender, AudioTrack localAudio, Listener listener){
        super(rtc,sender);this.listener=listener;this.localAudio=localAudio;
        pc.addTrack(localAudio, Collections.singletonList("parent"));
        DataChannel.Init init=new DataChannel.Init(); init.ordered=true; bindDataChannel(pc.createDataChannel("control",init));
    }
    public void startOffer(){
        MediaConstraints mc=new MediaConstraints();
        mc.mandatory.add(new MediaConstraints.KeyValuePair("OfferToReceiveAudio","true"));
        mc.mandatory.add(new MediaConstraints.KeyValuePair("OfferToReceiveVideo","true"));
        pc.createOffer(new SimpleSdpObserver(){
            @Override public void onCreateSuccess(SessionDescription offer){
                pc.setLocalDescription(new SimpleSdpObserver(){@Override public void onSetSuccess(){sender.send(SignalUtil.sdp(offer));}},offer);
            }
        },mc);
    }
    @Override protected void onRemoteTrack(MediaStreamTrack track){
        if(track instanceof VideoTrack && listener!=null)listener.onRemoteVideo((VideoTrack)track);
        if(track instanceof AudioTrack && listener!=null)listener.onRemoteAudio((AudioTrack)track);
    }
    @Override protected void onDataMessage(String s){if(listener!=null)listener.onTelemetry(s);}
    @Override protected void onIceState(PeerConnection.IceConnectionState s){if(listener!=null)listener.onIceState(s);}
    public void sendControl(String s){sendData(s);}
    public void setTalk(boolean on){localAudio.setEnabled(on);}
}
