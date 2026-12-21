package com.babymonitor.privateapp;

import android.Manifest;
import android.app.*;
import android.content.*;
import android.content.pm.PackageManager;
import android.hardware.camera2.CameraManager;
import android.os.*;

import org.json.JSONObject;
import org.webrtc.*;
import org.webrtc.audio.JavaAudioDeviceModule;

import java.io.*;
import java.net.*;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.util.*;
import java.util.concurrent.*;
import java.util.concurrent.atomic.AtomicBoolean;

public class BabyMonitorService extends Service {
    public static final String ACTION_STOP="bm.stop";
    public static volatile BabyMonitorService current;

    private final AtomicBoolean running=new AtomicBoolean(false);
    private final ExecutorService io=Executors.newCachedThreadPool();
    private final Map<String,BabyPeer> peers=new ConcurrentHashMap<>();
    private final Map<String,PeerBase.Sender> auxSenders=new ConcurrentHashMap<>();
    private final Set<VideoSink> previewSinks=Collections.newSetFromMap(new ConcurrentHashMap<>());
    private ServerSocket signalServer;
    private DatagramSocket discoverySocket;
    private NtfySignalBus internetBus;
    private AudioRouting audioRouting;

    private RtcRuntime rtc;
    private VideoCapturer capturer;
    private VideoSource videoSource;
    private AudioSource audioSource;
    private VideoTrack localVideo;
    private org.webrtc.AudioTrack localAudio;
    private SurfaceTextureHelper surfaceHelper;

    private String pin,remoteCode,cameraName="";
    private volatile boolean torch=false;
    private volatile long cryAt=0,motionAt=0,lastVideoAt=0,lastAudioAt=0,startedAt=0;
    private volatile String internetState="Starting…";
    private volatile double audioDb=-90,motionScore=0;
    private int crySensitivity=55,motionSensitivity=55;

    private double noiseFloorDb=-52;
    private long cryCandidateAt=0;
    private int[] prevLuma;
    private long lastMotionSample=0;
    private int motionHot=0;

    @Override public void onCreate(){super.onCreate();current=this;createChannel();}

    @Override public int onStartCommand(Intent i,int flags,int id){
        if(i!=null&&ACTION_STOP.equals(i.getAction())){stopSelf();return START_NOT_STICKY;}
        if(running.compareAndSet(false,true)){
            SharedPreferences p=getSharedPreferences("baby",MODE_PRIVATE);
            pin=p.getString("pin","000000");remoteCode=p.getString("remoteCode","");
            crySensitivity=p.getInt("crySensitivity",55);motionSensitivity=p.getInt("motionSensitivity",55);
            startedAt=System.currentTimeMillis();
            startForeground(1001,serviceNotification());
            startCore();
        }
        return START_STICKY;
    }

    private void createChannel(){if(Build.VERSION.SDK_INT>=26){NotificationChannel c=new NotificationChannel("baby_active_v3","Baby unit active",NotificationManager.IMPORTANCE_LOW);c.setDescription("Camera, microphone and detection are active");getSystemService(NotificationManager.class).createNotificationChannel(c);}}
    private Notification serviceNotification(){PendingIntent p=PendingIntent.getActivity(this,1,new Intent(this,BabyActivity.class),PendingIntent.FLAG_IMMUTABLE|PendingIntent.FLAG_UPDATE_CURRENT);return new Notification.Builder(this,"baby_active_v3").setSmallIcon(android.R.drawable.presence_video_online).setContentTitle("Baby Monitor • Baby Unit").setContentText("Live camera, audio and smart detection active").setOngoing(true).setContentIntent(p).build();}

    private void startCore(){
        if(checkSelfPermission(Manifest.permission.CAMERA)!=PackageManager.PERMISSION_GRANTED||checkSelfPermission(Manifest.permission.RECORD_AUDIO)!=PackageManager.PERMISSION_GRANTED){stopSelf();return;}
        try{
            audioRouting=new AudioRouting(this);
            JavaAudioDeviceModule.SamplesReadyCallback cb=this::analyzeAudio;
            rtc=new RtcRuntime(this,cb);
            audioSource=rtc.factory.createAudioSource(new MediaConstraints());
            localAudio=rtc.factory.createAudioTrack("BABY_AUDIO",audioSource);localAudio.setEnabled(true);
            startCamera();startLocalSignaling();startDiscovery();startInternetSignaling();
            io.execute(this::telemetryLoop);
        }catch(Throwable t){internetState="Startup error: "+t.getClass().getSimpleName();}
    }

    private void startCamera() throws Exception{
        CameraEnumerator en=Camera2Enumerator.isSupported(this)?new Camera2Enumerator(this):new Camera1Enumerator(false);
        String chosen=null;
        for(String n:en.getDeviceNames())if(en.isBackFacing(n)){chosen=n;break;}
        if(chosen==null&&en.getDeviceNames().length>0)chosen=en.getDeviceNames()[0];
        cameraName=chosen==null?"":chosen;
        if(chosen==null)throw new IllegalStateException("No camera");
        capturer=en.createCapturer(chosen,null);if(capturer==null)throw new IllegalStateException("Camera unavailable");
        videoSource=rtc.factory.createVideoSource(false);
        surfaceHelper=SurfaceTextureHelper.create("BabyCamera",rtc.eglContext);
        capturer.initialize(surfaceHelper,getApplicationContext(),videoSource.getCapturerObserver());
        localVideo=rtc.factory.createVideoTrack("BABY_VIDEO",videoSource);localVideo.setEnabled(true);localVideo.addSink(this::analyzeVideoFrame);
        capturer.startCapture(1280,720,24);
    }

    public EglBase.Context egl(){return rtc==null?null:rtc.eglContext;}
    public void addPreviewSink(VideoSink s){if(s==null)return;previewSinks.add(s);VideoTrack v=localVideo;if(v!=null)v.addSink(s);}
    public void removePreviewSink(VideoSink s){if(s==null)return;previewSinks.remove(s);VideoTrack v=localVideo;if(v!=null)try{v.removeSink(s);}catch(Throwable ignored){}}
    public boolean isRunningNow(){return running.get();}
    public long getCryAt(){return cryAt;}
    public long getMotionAt(){return motionAt;}
    public int viewers(){return peers.size();}
    public String internetState(){return internetState;}
    public String cameraName(){return cameraName;}
    public double audioDb(){return audioDb;}
    public double motionScore(){return motionScore;}
    public boolean micActive(){return System.currentTimeMillis()-lastAudioAt<2500;}
    public void updateSensitivity(int motion,int cry){motionSensitivity=Math.max(0,Math.min(100,motion));crySensitivity=Math.max(0,Math.min(100,cry));}
    public void testAlert(String kind){broadcastAlert("motion".equals(kind)?"motion":"cry",System.currentTimeMillis());}

    private void analyzeAudio(JavaAudioDeviceModule.AudioSamples samples){
        try{
            byte[] d=samples.getData();if(d==null||d.length<100)return;
            long sum=0;int n=0,cross=0;short prev=0;int peak=0;
            for(int i=0;i+1<d.length;i+=2){short v=(short)((d[i]&255)|((d[i+1]&255)<<8));int a=Math.abs((int)v);peak=Math.max(peak,a);sum+=(long)v*v;if(n>0&&((v>=0)!=(prev>=0)))cross++;prev=v;n++;}
            if(n==0)return;
            double rms=Math.sqrt(sum/(double)n);
            double db=20.0*Math.log10(Math.max(1.0,rms)/32768.0);
            double zcr=cross/(double)n;
            audioDb=db;lastAudioAt=System.currentTimeMillis();

            double staticThreshold=-12.0-(crySensitivity*0.25);      // -12 dBFS .. -37 dBFS
            double adaptiveMargin=14.0-(crySensitivity*0.08);       // 14 dB .. 6 dB above room floor
            double threshold=Math.max(staticThreshold,noiseFloorDb+adaptiveMargin);
            boolean voiceBand=zcr>0.008&&zcr<0.52;
            boolean loudEnough=db>threshold;
            boolean peaky=peak>Math.max(800,rms*1.08);
            boolean candidate=loudEnough&&voiceBand&&peaky;
            long now=System.currentTimeMillis();

            if(!candidate&&db<noiseFloorDb+6){noiseFloorDb=noiseFloorDb*0.985+db*0.015;noiseFloorDb=Math.max(-72,Math.min(-28,noiseFloorDb));}
            if(candidate){
                if(cryCandidateAt==0)cryCandidateAt=now;
                long required=Math.max(520,1200-(crySensitivity*6L));
                if(now-cryCandidateAt>=required&&now-cryAt>9000){cryAt=now;cryCandidateAt=0;broadcastAlert("cry",now);}
            } else if(cryCandidateAt>0&&now-cryCandidateAt>260) cryCandidateAt=0;
        }catch(Throwable ignored){}
    }

    private void analyzeVideoFrame(VideoFrame frame){
        long now=System.currentTimeMillis();lastVideoAt=now;if(now-lastMotionSample<350)return;lastMotionSample=now;
        VideoFrame.I420Buffer b=null;
        try{
            b=frame.getBuffer().toI420();int w=b.getWidth(),h=b.getHeight(),gw=28,gh=16;int total=gw*gh;int[] cur=new int[total];ByteBuffer y=b.getDataY();int stride=b.getStrideY();long mean=0;
            for(int j=0;j<gh;j++){int sy=Math.min(h-1,(j*h)/gh);for(int i=0;i<gw;i++){int sx=Math.min(w-1,(i*w)/gw);int v=y.get(sy*stride+sx)&255;cur[j*gw+i]=v;mean+=v;}}
            if(prevLuma!=null&&prevLuma.length==cur.length){
                double global=(mean/(double)total)-avg(prevLuma);
                double pixelThreshold=32.0-(motionSensitivity*0.25); // 32 -> 7
                int changed=0;double accum=0;
                for(int i=0;i<cur.length;i++){double d=Math.abs((cur[i]-prevLuma[i])-global);accum+=d;if(d>pixelThreshold)changed++;}
                double ratio=changed/(double)total;motionScore=Math.min(100,ratio*100.0);
                double requiredRatio=0.45-(motionSensitivity*0.0037); // 45% -> 8%
                int framesNeeded=Math.max(2,4-(motionSensitivity/35));
                if(ratio>requiredRatio)motionHot++;else motionHot=Math.max(0,motionHot-1);
                if(motionHot>=framesNeeded&&now-motionAt>6500){motionAt=now;motionHot=0;broadcastAlert("motion",now);}
            }
            prevLuma=cur;
        }catch(Throwable ignored){}finally{if(b!=null)b.release();}
    }
    private double avg(int[] a){long s=0;for(int v:a)s+=v;return s/(double)Math.max(1,a.length);}

    private void startLocalSignaling(){
        io.execute(()->{
            try{
                signalServer=new ServerSocket();signalServer.setReuseAddress(true);signalServer.bind(new InetSocketAddress(8800));
                while(running.get()){Socket s=signalServer.accept();io.execute(()->handleLocalClient(s));}
            }catch(Exception ignored){}
        });
    }

    private void handleLocalClient(Socket s){
        String key=null;
        try(s){
            s.setTcpNoDelay(true);s.setKeepAlive(true);
            BufferedReader r=new BufferedReader(new InputStreamReader(s.getInputStream(),StandardCharsets.UTF_8));
            PrintWriter w=new PrintWriter(new OutputStreamWriter(s.getOutputStream(),StandardCharsets.UTF_8),true);
            String hello=r.readLine();String[] h=hello==null?new String[0]:hello.split("\\|");
            if(h.length<4||!"HELLO".equals(h[0])||!pin.equals(h[1])){w.println("ERR|AUTH");return;}
            String sessionId=h[3];key="L:"+sessionId;final String finalKey=key;final Object lock=new Object();
            // Acknowledge before registering telemetry, so status packets can never race ahead of OK.
            w.println("OK|"+sessionId);
            PeerBase.Sender signalSender=line->{synchronized(lock){w.println(line);}};
            PeerBase.Sender auxSender=line->{synchronized(lock){w.println(line);}};
            BabyPeer peer=createBabyPeer(finalKey,signalSender);peers.put(finalKey,peer);auxSenders.put(finalKey,auxSender);
            String line;while(running.get()&&(line=r.readLine())!=null)peer.onSignal(line);
        }catch(Exception ignored){}finally{if(key!=null){BabyPeer p=peers.remove(key);auxSenders.remove(key);if(p!=null)p.close();}}
    }

    private void startInternetSignaling(){
        internetBus=new NtfySignalBus();String topic=CryptoUtil.babyTopic(remoteCode);String secret=remoteCode+":"+pin;
        internetBus.subscribe(topic,new NtfySignalBus.Listener(){
            public void onState(boolean on,String d){internetState=d;}
            public void onMessage(String cipher){String plain=CryptoUtil.decrypt(secret,cipher);if(plain==null)return;handleRemoteSignal(plain,secret);}
        });
    }

    private void handleRemoteSignal(String plain,String secret){
        try{
            String[] p=plain.split("\\|",4);if(p.length<1)return;
            if("HELLO".equals(p[0])&&p.length>=3){
                String parentId=p[1],sessionId=p[2];
                if(p.length>=4){try{long at=Long.parseLong(p[3]);if(Math.abs(System.currentTimeMillis()-at)>90000)return;}catch(Exception ignored){}}
                String key="R:"+sessionId;String pt=CryptoUtil.parentTopic(remoteCode,parentId,sessionId);
                BabyPeer existing=peers.get(key);
                if(existing==null){
                    PeerBase.Sender signalSender=line->internetBus.publish(pt,CryptoUtil.encrypt(secret,"SIG|"+sessionId+"|"+line));
                    PeerBase.Sender auxSender=line->internetBus.publish(pt,CryptoUtil.encrypt(secret,line));
                    BabyPeer peer=createBabyPeer(key,signalSender);peers.put(key,peer);auxSenders.put(key,auxSender);
                }
                internetBus.publish(pt,CryptoUtil.encrypt(secret,"ACCEPT|"+sessionId));
            } else if("SIG".equals(p[0])&&p.length>=3){
                String key="R:"+p[1];BabyPeer peer=peers.get(key);if(peer!=null)peer.onSignal(p[2]+(p.length==4?"|"+p[3]:""));
            }
        }catch(Exception ignored){}
    }

    private BabyPeer createBabyPeer(String key,PeerBase.Sender sender){
        return new BabyPeer(rtc,sender,localVideo,localAudio,new BabyPeer.Listener(){
            public void onIceState(PeerConnection.IceConnectionState s){
                if(s==PeerConnection.IceConnectionState.CONNECTED||s==PeerConnection.IceConnectionState.COMPLETED){if(audioRouting!=null)audioRouting.routeSpeaker();}
                if(s==PeerConnection.IceConnectionState.FAILED||s==PeerConnection.IceConnectionState.CLOSED){BabyPeer p=peers.remove(key);auxSenders.remove(key);if(p!=null)io.execute(p::close);}
            }
            public void onControl(String msg){handleControl(msg);}
        });
    }

    private void handleControl(String msg){try{JSONObject o=new JSONObject(msg);if("torch".equals(o.optString("type")))setTorch(o.optBoolean("on",false));}catch(Exception ignored){}}

    private void setTorch(boolean on){
        torch=on;
        try{
            CameraManager cm=(CameraManager)getSystemService(CAMERA_SERVICE);
            for(String id:cm.getCameraIdList()){
                android.hardware.camera2.CameraCharacteristics c=cm.getCameraCharacteristics(id);
                Integer facing=c.get(android.hardware.camera2.CameraCharacteristics.LENS_FACING);
                Boolean flash=c.get(android.hardware.camera2.CameraCharacteristics.FLASH_INFO_AVAILABLE);
                if(Boolean.TRUE.equals(flash)&&facing!=null&&facing==android.hardware.camera2.CameraCharacteristics.LENS_FACING_BACK){cm.setTorchMode(id,on);break;}
            }
        }catch(Throwable ignored){}
    }

    private void telemetryLoop(){
        while(running.get()){
            try{
                JSONObject o=new JSONObject();o.put("type","status");o.put("battery",battery());o.put("cryAt",cryAt);o.put("motionAt",motionAt);o.put("videoAge",Math.max(0,System.currentTimeMillis()-lastVideoAt));o.put("audioAge",lastAudioAt==0?-1:Math.max(0,System.currentTimeMillis()-lastAudioAt));o.put("audioDb",Math.round(audioDb));o.put("motionScore",Math.round(motionScore));o.put("viewers",peers.size());o.put("torch",torch);
                String s=o.toString();String stat="STAT|"+SignalUtil.enc(s);
                for(Map.Entry<String,BabyPeer> e:peers.entrySet()){try{e.getValue().sendTelemetry(s);}catch(Throwable ignored){}PeerBase.Sender a=auxSenders.get(e.getKey());if(a!=null)try{a.send(stat);}catch(Throwable ignored){}}
                Thread.sleep(1500);
            }catch(InterruptedException e){break;}catch(Exception ignored){}
        }
    }

    private void broadcastAlert(String kind,long at){
        try{
            if("cry".equals(kind))cryAt=at;else if("motion".equals(kind))motionAt=at;
            JSONObject o=new JSONObject();o.put("type","alert");o.put("kind",kind);o.put("at",at);String s=o.toString();String raw="EVT|"+kind+"|"+at;
            for(Map.Entry<String,BabyPeer> e:peers.entrySet()){try{e.getValue().sendTelemetry(s);}catch(Throwable ignored){}PeerBase.Sender a=auxSenders.get(e.getKey());if(a!=null)try{a.send(raw);}catch(Throwable ignored){}}
        }catch(Exception ignored){}
    }

    private int battery(){Intent i=registerReceiver(null,new IntentFilter(Intent.ACTION_BATTERY_CHANGED));if(i==null)return-1;int l=i.getIntExtra("level",-1),sc=i.getIntExtra("scale",100);return l<0?-1:(int)(l*100f/Math.max(1,sc));}

    private void startDiscovery(){
        io.execute(()->{
            try{
                discoverySocket=new DatagramSocket();discoverySocket.setBroadcast(true);
                while(running.get()){String m="BM3|"+NetworkUtils.localIp()+"|"+Build.MODEL+"|"+remoteCode;byte[] d=m.getBytes(StandardCharsets.UTF_8);discoverySocket.send(new DatagramPacket(d,d.length,InetAddress.getByName("255.255.255.255"),8789));Thread.sleep(1300);}
            }catch(Exception ignored){}
        });
    }

    @Override public void onDestroy(){
        running.set(false);current=null;
        try{if(signalServer!=null)signalServer.close();}catch(Exception ignored){}
        try{if(discoverySocket!=null)discoverySocket.close();}catch(Exception ignored){}
        try{if(internetBus!=null)internetBus.close();}catch(Exception ignored){}
        for(BabyPeer p:peers.values())try{p.close();}catch(Exception ignored){}peers.clear();auxSenders.clear();
        for(VideoSink s:previewSinks)try{if(localVideo!=null)localVideo.removeSink(s);}catch(Exception ignored){}previewSinks.clear();
        try{if(capturer!=null){capturer.stopCapture();capturer.dispose();}}catch(Exception ignored){}
        try{if(surfaceHelper!=null)surfaceHelper.dispose();}catch(Exception ignored){}
        try{if(localVideo!=null)localVideo.dispose();}catch(Exception ignored){}
        try{if(videoSource!=null)videoSource.dispose();}catch(Exception ignored){}
        try{if(localAudio!=null)localAudio.dispose();}catch(Exception ignored){}
        try{if(audioSource!=null)audioSource.dispose();}catch(Exception ignored){}
        try{if(rtc!=null)rtc.close();}catch(Exception ignored){}
        try{if(audioRouting!=null)audioRouting.close();}catch(Exception ignored){}
        io.shutdownNow();super.onDestroy();
    }
    @Override public IBinder onBind(Intent i){return null;}
}
