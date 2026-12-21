package com.babymonitor.privateapp;

import org.webrtc.*;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.util.*;

public abstract class PeerBase implements PeerConnection.Observer {
    public interface Sender { void send(String line); }
    protected final PeerConnection pc;
    protected final Sender sender;
    protected final List<IceCandidate> queuedIce = new ArrayList<>();
    protected volatile boolean remoteReady=false;
    protected DataChannel dataChannel;

    protected PeerBase(RtcRuntime rtc, Sender sender) {
        this.sender=sender;
        pc=rtc.factory.createPeerConnection(rtc.rtcConfig(), this);
        if(pc==null) throw new IllegalStateException("Unable to create peer connection");
    }

    public void onSignal(String line){
        try{
            String[] p=line.split("\\|",4);
            if(p.length<1)return;
            if("SDP".equals(p[0]) && p.length>=3){
                SessionDescription d=SignalUtil.parseSdp(p);
                pc.setRemoteDescription(new SimpleSdpObserver(){@Override public void onSetSuccess(){
                    remoteReady=true; flushIce(); onRemoteDescriptionSet(d);
                }},d);
            }else if("ICE".equals(p[0]) && p.length>=4){
                IceCandidate c=SignalUtil.parseIce(p);
                synchronized(queuedIce){ if(remoteReady)pc.addIceCandidate(c);else queuedIce.add(c); }
            }
        }catch(Throwable ignored){}
    }
    protected void onRemoteDescriptionSet(SessionDescription d){}
    private void flushIce(){synchronized(queuedIce){for(IceCandidate c:queuedIce)pc.addIceCandidate(c);queuedIce.clear();}}
    protected void sendData(String s){DataChannel d=dataChannel;if(d!=null&&d.state()==DataChannel.State.OPEN)d.send(new DataChannel.Buffer(ByteBuffer.wrap(s.getBytes(StandardCharsets.UTF_8)),false));}
    protected void bindDataChannel(DataChannel d){dataChannel=d;d.registerObserver(new DataChannel.Observer(){public void onBufferedAmountChange(long p){}public void onStateChange(){onDataState(d.state());}public void onMessage(DataChannel.Buffer b){if(!b.binary){ByteBuffer x=b.data;byte[] a=new byte[x.remaining()];x.get(a);onDataMessage(new String(a,StandardCharsets.UTF_8));}}});}
    protected void onDataMessage(String s){}
    protected void onDataState(DataChannel.State s){}
    public void close(){try{if(dataChannel!=null)dataChannel.close();}catch(Throwable ignored){}try{pc.close();}catch(Throwable ignored){}try{pc.dispose();}catch(Throwable ignored){}}

    @Override public void onIceCandidate(IceCandidate c){sender.send(SignalUtil.ice(c));}
    @Override public void onIceCandidatesRemoved(IceCandidate[] c){}
    @Override public void onSignalingChange(PeerConnection.SignalingState s){}
    @Override public void onIceConnectionChange(PeerConnection.IceConnectionState s){onIceState(s);}
    @Override public void onIceConnectionReceivingChange(boolean b){}
    @Override public void onIceGatheringChange(PeerConnection.IceGatheringState s){}
    @Override public void onAddStream(MediaStream s){}
    @Override public void onRemoveStream(MediaStream s){}
    @Override public void onDataChannel(DataChannel d){bindDataChannel(d);}
    @Override public void onRenegotiationNeeded(){}
    @Override public void onAddTrack(RtpReceiver receiver, MediaStream[] streams){onRemoteTrack(receiver.track());}
    protected void onRemoteTrack(MediaStreamTrack track){}
    protected void onIceState(PeerConnection.IceConnectionState s){}

    public static class SimpleSdpObserver implements SdpObserver {
        @Override public void onCreateSuccess(SessionDescription d){}
        @Override public void onSetSuccess(){}
        @Override public void onCreateFailure(String s){}
        @Override public void onSetFailure(String s){}
    }
}
