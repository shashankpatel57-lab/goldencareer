package com.babymonitor.privateapp;

import android.app.*;
import android.content.*;
import android.media.*;
import android.net.Uri;
import android.os.*;
import android.util.Base64;

import org.json.JSONObject;
import org.webrtc.*;

import java.io.*;
import java.net.*;
import java.nio.charset.StandardCharsets;
import java.security.SecureRandom;
import java.util.*;
import java.util.concurrent.*;
import java.util.concurrent.atomic.AtomicBoolean;

public class ParentMonitorService extends Service {
    public static final String ACTION_STOP="parent.stop", ACTION_DISMISS_ALARM="parent.dismiss_alarm", ACTION_TEST_ALARM="parent.test_alarm";
    public static volatile ParentMonitorService current;

    public volatile boolean connected=false, everConnected=false, audioReady=false, videoReady=false;
    public volatile int battery=-1;
    public volatile long cryAt=0,motionAt=0,lastOk=0;
    public volatile String error="Connecting…", transport="";

    private final AtomicBoolean running=new AtomicBoolean(false);
    private final ExecutorService io=Executors.newCachedThreadPool();
    private final Set<VideoSink> sinks=Collections.newSetFromMap(new ConcurrentHashMap<>());
    private RtcRuntime rtc;
    private AudioSource audioSource;
    private org.webrtc.AudioTrack localAudio; private volatile org.webrtc.AudioTrack remoteAudio;
    private volatile VideoTrack remoteVideo;
    private volatile NurseryRecorder recorder;
    public volatile String recordingMessage="Ready to record";
    private final Object recordingLock=new Object();
    private ParentPeer peer;
    private Socket signalSocket;
    private NtfySignalBus internetBus;
    private PrintWriter localWriter;
    private AudioRouting audioRouting;

    private String mode,ip,pin,remoteCode,parentId,sessionId;
    private volatile boolean listenEnabled=true,talkEnabled=false,accepted=false,offerStarted=false;
    private volatile long disconnectedSince=0;
    private volatile boolean disconnectWarned=false;
    private volatile long lastAlertEventAt=0;

    private MediaPlayer alarmPlayer;
    private Vibrator vibrator;
    private PowerManager.WakeLock alarmWake;
    private int savedAlarmVolume=-1;
    private final Handler main=new Handler(Looper.getMainLooper());

    @Override public void onCreate(){super.onCreate();current=this;createChannels();}

    @Override public int onStartCommand(Intent i,int flags,int id){
        if(i!=null&&ACTION_DISMISS_ALARM.equals(i.getAction())){stopLoudAlarm();return START_STICKY;}
        if(i!=null&&ACTION_TEST_ALARM.equals(i.getAction())){fireAlert("Baby Monitor alarm test","This is the loud cry alarm test. If you can hear this, overnight alerts are armed.",true);return START_STICKY;}
        if(i!=null&&ACTION_STOP.equals(i.getAction())){stopSelf();return START_NOT_STICKY;}
        if(running.compareAndSet(false,true)){
            SharedPreferences p=getSharedPreferences("parent",MODE_PRIVATE);
            mode=i!=null?i.getStringExtra("mode"):null;if(mode==null)mode=p.getString("mode","local");
            ip=i!=null?i.getStringExtra("ip"):null;if(ip==null)ip=p.getString("ip","");
            pin=i!=null?i.getStringExtra("pin"):null;if(pin==null)pin=p.getString("pin","");
            remoteCode=i!=null?i.getStringExtra("remoteCode"):null;if(remoteCode==null)remoteCode=p.getString("remoteCode","");
            parentId=p.getString("parentId","");if(parentId.isEmpty()){parentId=randomId(8);p.edit().putString("parentId",parentId).apply();}
            sessionId=randomId(12);
            transport="internet".equals(mode)?"Internet • WebRTC":"Nearby • WebRTC";
            startForeground(2001,activeNotification());
            startRtc();
        }
        return START_STICKY;
    }

    private void startRtc(){
        try{
            audioRouting=new AudioRouting(this);
            rtc=new RtcRuntime(this,null);
            audioSource=rtc.factory.createAudioSource(new MediaConstraints());
            localAudio=rtc.factory.createAudioTrack("PARENT_AUDIO",audioSource);
            localAudio.setEnabled(false);
            if("internet".equals(mode))startInternet();else startLocal();
            io.execute(this::watchdog);
        }catch(Throwable t){error="WebRTC startup failed • "+t.getClass().getSimpleName();}
    }

    private ParentPeer newPeer(PeerBase.Sender sender){
        return new ParentPeer(rtc,sender,localAudio,new ParentPeer.Listener(){
            public void onIceState(PeerConnection.IceConnectionState s){
                if(s==PeerConnection.IceConnectionState.CONNECTED||s==PeerConnection.IceConnectionState.COMPLETED){
                    connected=true;everConnected=true;error="LIVE";lastOk=System.currentTimeMillis();disconnectedSince=0;disconnectWarned=false;
                    if(audioRouting!=null)audioRouting.routeSpeaker();
                } else if(s==PeerConnection.IceConnectionState.CHECKING){
                    if(!connected) error="Negotiating secure media…";
                } else if(s==PeerConnection.IceConnectionState.DISCONNECTED){
                    connected=false;error="Reconnecting…";if(disconnectedSince==0)disconnectedSince=System.currentTimeMillis();
                } else if(s==PeerConnection.IceConnectionState.FAILED){
                    connected=false;error="Connection failed • reconnect";if(disconnectedSince==0)disconnectedSince=System.currentTimeMillis();
                } else if(s==PeerConnection.IceConnectionState.CLOSED){connected=false;error="Disconnected";}
            }
            public void onRemoteVideo(VideoTrack t){
                VideoTrack old=remoteVideo;remoteVideo=t;videoReady=true;t.setEnabled(true);
                synchronized(recordingLock){NurseryRecorder r=recorder; if(r!=null&&r.active()&&r.mode.video){if(old!=null&&old!=t)try{old.removeSink(r);}catch(Throwable ignored){}try{t.addSink(r);}catch(Throwable ignored){}}}
                for(VideoSink s:sinks)try{t.addSink(s);}catch(Throwable ignored){}
                if(old!=null&&old!=t)try{old.setEnabled(false);}catch(Throwable ignored){}
            }
            public void onRemoteAudio(org.webrtc.AudioTrack t){
                synchronized(recordingLock){
                    org.webrtc.AudioTrack old=remoteAudio;remoteAudio=t;audioReady=true;
                    NurseryRecorder r=recorder;
                    if(r!=null&&r.active()&&r.mode.audio){if(old!=null&&old!=t)try{old.removeSink(r);}catch(Throwable ignored){}try{t.addSink(r);}catch(Throwable ignored){}}
                    applyAudioOutput();
                }
                if(audioRouting!=null)audioRouting.routeSpeaker();
            }
            public void onTelemetry(String msg){handleTelemetry(msg);}
        });
    }

    private void startLocal(){
        io.execute(()->{
            try{
                error="Connecting to Baby Unit…";
                signalSocket=new Socket();signalSocket.setTcpNoDelay(true);signalSocket.setKeepAlive(true);
                signalSocket.connect(new InetSocketAddress(ip,8800),5500);
                BufferedReader r=new BufferedReader(new InputStreamReader(signalSocket.getInputStream(),StandardCharsets.UTF_8));
                localWriter=new PrintWriter(new OutputStreamWriter(signalSocket.getOutputStream(),StandardCharsets.UTF_8),true);
                localWriter.println("HELLO|"+pin+"|"+parentId+"|"+sessionId);
                String ack=r.readLine();
                if(ack==null||!ack.startsWith("OK|")){error="Pairing PIN rejected";return;}
                accepted=true;error="Negotiating secure media…";
                PeerBase.Sender sender=line->{PrintWriter w=localWriter;if(w!=null){synchronized(ParentMonitorService.this){w.println(line);}}};
                peer=newPeer(sender);startOfferOnce();
                String line;
                while(running.get()&&(line=r.readLine())!=null) handleTransportLine(line);
                if(running.get()&&!connected){error="Baby Unit connection closed";if(disconnectedSince==0)disconnectedSince=System.currentTimeMillis();}
            }catch(Exception e){if(running.get()){connected=false;error="Cannot reach Baby Unit";if(disconnectedSince==0)disconnectedSince=System.currentTimeMillis();}}
        });
    }

    private void handleTransportLine(String line){
        if(line==null||line.isEmpty())return;
        try{
            if(line.startsWith("EVT|")){String[] p=line.split("\\|",3);if(p.length>=3)handleEvent(p[1],Long.parseLong(p[2]));return;}
            if(line.startsWith("STAT|")){String[] p=line.split("\\|",2);if(p.length==2)handleTelemetry(new String(Base64.decode(p[1],Base64.NO_WRAP|Base64.URL_SAFE),StandardCharsets.UTF_8));return;}
            ParentPeer x=peer;if(x!=null)x.onSignal(line);
        }catch(Exception ignored){}
    }

    private void startInternet(){
        if(remoteCode==null||remoteCode.replace("-","").length()<8){error="Enter Baby Unit remote code";return;}
        String secret=remoteCode+":"+pin;
        String babyTopic=CryptoUtil.babyTopic(remoteCode);
        String parentTopic=CryptoUtil.parentTopic(remoteCode,parentId,sessionId);
        internetBus=new NtfySignalBus();
        PeerBase.Sender sender=line->internetBus.publish(babyTopic,CryptoUtil.encrypt(secret,"SIG|"+sessionId+"|"+line));
        peer=newPeer(sender);
        internetBus.subscribe(parentTopic,new NtfySignalBus.Listener(){
            public void onState(boolean online,String d){if(!connected)error=online?(accepted?"Negotiating secure media…":"Finding Baby Unit over internet…"):"Internet signalling reconnecting…";}
            public void onMessage(String cipher){
                String plain=CryptoUtil.decrypt(secret,cipher);if(plain==null)return;
                try{
                    String[] p=plain.split("\\|",4);
                    if("ACCEPT".equals(p[0])&&p.length>=2&&sessionId.equals(p[1])){accepted=true;error="Negotiating secure media…";startOfferOnce();}
                    else if("SIG".equals(p[0])&&p.length>=3&&sessionId.equals(p[1])){String sig=p[2]+(p.length==4?"|"+p[3]:"");ParentPeer x=peer;if(x!=null)x.onSignal(sig);}
                    else if("EVT".equals(p[0])&&p.length>=3){handleEvent(p[1],Long.parseLong(p[2]));}
                    else if("STAT".equals(p[0])&&p.length>=2){handleTelemetry(new String(Base64.decode(p[1],Base64.NO_WRAP|Base64.URL_SAFE),StandardCharsets.UTF_8));}
                }catch(Exception ignored){}
            }
        });
        io.execute(()->{
            while(running.get()&&!connected){
                try{
                    long now=System.currentTimeMillis();
                    internetBus.publish(babyTopic,CryptoUtil.encrypt(secret,"HELLO|"+parentId+"|"+sessionId+"|"+now));
                    Thread.sleep(1800);
                }catch(InterruptedException e){break;}catch(Exception ignored){}
            }
        });
    }

    private synchronized void startOfferOnce(){if(offerStarted)return;offerStarted=true;ParentPeer x=peer;if(x!=null)x.startOffer();}

    private void handleEvent(String kind,long at){
        if(at>0&&at<=lastAlertEventAt)return;
        if(at>0)lastAlertEventAt=at;
        if("cry".equals(kind)){cryAt=at;fireAlert("Baby is crying","Sustained cry-like sound detected. Open the live monitor now.",true);}
        else if("motion".equals(kind)){motionAt=at;fireAlert("Baby movement detected","Significant movement was detected in the cot.",false);}
    }

    private void handleTelemetry(String msg){
        try{
            JSONObject o=new JSONObject(msg);String type=o.optString("type");
            if("status".equals(type)){
                battery=o.optInt("battery",-1);cryAt=o.optLong("cryAt",cryAt);motionAt=o.optLong("motionAt",motionAt);lastOk=System.currentTimeMillis();
            } else if("alert".equals(type)) handleEvent(o.optString("kind"),o.optLong("at",System.currentTimeMillis()));
        }catch(Exception ignored){}
    }

    public EglBase.Context egl(){return rtc==null?null:rtc.eglContext;}
    public void addVideoSink(VideoSink s){if(s==null)return;sinks.add(s);VideoTrack v=remoteVideo;if(v!=null)try{v.addSink(s);}catch(Throwable ignored){}}
    public void removeVideoSink(VideoSink s){if(s==null)return;sinks.remove(s);VideoTrack v=remoteVideo;if(v!=null)try{v.removeSink(s);}catch(Throwable ignored){}}
    private void applyAudioOutput(){
        org.webrtc.AudioTrack a=remoteAudio;
        if(a!=null){NurseryRecorder r=recorder;boolean recordingAudio=r!=null&&r.active()&&r.mode.audio;
            a.setEnabled(listenEnabled||recordingAudio);if(rtc!=null)rtc.setSpeakerMuted(!listenEnabled);}
    }
    public void setListen(boolean on){synchronized(recordingLock){listenEnabled=on;applyAudioOutput();}if(on&&audioRouting!=null)audioRouting.routeSpeaker();}
    public boolean isRecording(){return recorder!=null;}
    public String recordingStatus(){NurseryRecorder r=recorder;return r==null?recordingMessage:r.status();}
    public void startRecording(NurseryRecorder.Mode mode){
        synchronized(recordingLock){
            if(recorder!=null){recordingMessage="Stop current recording first";return;}
            if(!connected){recordingMessage="Connect to Baby Unit first";return;}
            if(mode.audio&&remoteAudio==null||mode.video&&remoteVideo==null){recordingMessage="Wait for requested live media first";return;}
            NurseryRecorder r=null;
            try{
                r=new NurseryRecorder(this,mode,egl(),(finished,saved,problem)->main.post(()->recordingEnded(finished,saved,problem)));
                recorder=r;r.start();
                if(mode.audio)remoteAudio.addSink(r);
                if(mode.video)remoteVideo.addSink(r);
                applyAudioOutput();
                recordingMessage="Recording started";updateRecordingNotification();
            }catch(Throwable error){recordingMessage="Cannot start recording: "+error.getMessage();if(r!=null)r.stop();else recorder=null;}
        }
    }
    public void stopRecording(){
        synchronized(recordingLock){
            NurseryRecorder r=recorder;if(r==null)return;
            r.stop();detachRecording(r);applyAudioOutput();
        }
    }
    private void detachRecording(NurseryRecorder r){
        if(r.mode.audio&&remoteAudio!=null)try{remoteAudio.removeSink(r);}catch(Throwable ignored){}
        if(r.mode.video&&remoteVideo!=null)try{remoteVideo.removeSink(r);}catch(Throwable ignored){}
    }
    private void recordingEnded(NurseryRecorder r,File saved,String problem){
        synchronized(recordingLock){
            if(recorder!=r)return;detachRecording(r);recorder=null;
            if(running.get())applyAudioOutput();
            recordingMessage=saved!=null?"Saved locally"+(problem!=null?" • "+problem:""):(problem==null?"No recording saved":problem);
            if(running.get())updateRecordingNotification();
        }
    }
    private void updateRecordingNotification(){
        if(running.get())getSystemService(NotificationManager.class).notify(2001,activeNotification());
    }
    public boolean isListenEnabled(){return listenEnabled;}
    public void setTalk(boolean on){talkEnabled=on;if(on&&audioRouting!=null)audioRouting.routeSpeaker();ParentPeer p=peer;if(p!=null)p.setTalk(on);}
    public boolean isTalkEnabled(){return talkEnabled;}
    public void setTorch(boolean on){ParentPeer p=peer;if(p!=null)try{JSONObject o=new JSONObject();o.put("type","torch");o.put("on",on);p.sendControl(o.toString());}catch(Exception ignored){}}
    public void testAlarm(){fireAlert("Baby Monitor alarm test","This is the loud cry alarm test. If you can hear this, overnight alerts are armed.",true);}

    private void watchdog(){
        while(running.get()){
            try{
                if(connected){lastOk=System.currentTimeMillis();disconnectedSince=0;}
                else if(recorder!=null&&disconnectedSince>0&&System.currentTimeMillis()-disconnectedSince>12000){main.post(this::stopRecording);}
                if(!connected&&everConnected&&disconnectedSince>0&&System.currentTimeMillis()-disconnectedSince>12000&&!disconnectWarned){disconnectWarned=true;fireAlert("Baby Monitor disconnected","The Baby Unit has been unreachable for more than 12 seconds.",true);}
                Thread.sleep(1000);
            }catch(InterruptedException e){break;}
        }
    }

    private void createChannels(){
        if(Build.VERSION.SDK_INT>=26){
            NotificationManager nm=getSystemService(NotificationManager.class);
            NotificationChannel low=new NotificationChannel("parent_active_v3","Parent monitor active",NotificationManager.IMPORTANCE_LOW);low.setDescription("Keeps the parent monitor connection alive");nm.createNotificationChannel(low);
            Uri alarm=RingtoneManager.getDefaultUri(RingtoneManager.TYPE_ALARM);
            AudioAttributes aa=new AudioAttributes.Builder().setUsage(AudioAttributes.USAGE_ALARM).setContentType(AudioAttributes.CONTENT_TYPE_SONIFICATION).build();
            NotificationChannel crit=new NotificationChannel("baby_critical_v4","Baby cry & disconnect alarms",NotificationManager.IMPORTANCE_HIGH);crit.enableVibration(true);crit.setVibrationPattern(new long[]{0,900,220,900,220,1400});crit.setSound(alarm,aa);crit.setLockscreenVisibility(Notification.VISIBILITY_PUBLIC);try{crit.setBypassDnd(true);}catch(Throwable ignored){}nm.createNotificationChannel(crit);
            NotificationChannel motion=new NotificationChannel("baby_motion_v3","Baby movement",NotificationManager.IMPORTANCE_HIGH);motion.enableVibration(true);motion.setVibrationPattern(new long[]{0,350,160,500});motion.setLockscreenVisibility(Notification.VISIBILITY_PUBLIC);nm.createNotificationChannel(motion);
        }
    }

    private Notification activeNotification(){
        NurseryRecorder rec=recorder;
        PendingIntent p=PendingIntent.getActivity(this,8,new Intent(this,ParentActivity.class),PendingIntent.FLAG_IMMUTABLE|PendingIntent.FLAG_UPDATE_CURRENT);
        return new Notification.Builder(this,"parent_active_v3").setSmallIcon(android.R.drawable.presence_video_online).setContentTitle("Baby Monitor • Parent Unit").setContentText(rec!=null?"Recording "+rec.mode.label+" • Open to stop":"Monitoring video, audio and alerts").setOngoing(true).setContentIntent(p).build();
    }

    private void fireAlert(String title,String body,boolean loud){
        Intent open=new Intent(this,AlarmActivity.class).putExtra("title",title).putExtra("body",body).putExtra("loud",loud).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK|Intent.FLAG_ACTIVITY_CLEAR_TOP|Intent.FLAG_ACTIVITY_SINGLE_TOP);
        PendingIntent fs=PendingIntent.getActivity(this,loud?401:402,open,PendingIntent.FLAG_IMMUTABLE|PendingIntent.FLAG_UPDATE_CURRENT);
        Notification.Builder b=new Notification.Builder(this,loud?"baby_critical_v4":"baby_motion_v3")
                .setSmallIcon(android.R.drawable.ic_dialog_alert).setContentTitle(title).setContentText(body)
                .setStyle(new Notification.BigTextStyle().bigText(body)).setCategory(loud?Notification.CATEGORY_ALARM:Notification.CATEGORY_STATUS)
                .setVisibility(Notification.VISIBILITY_PUBLIC).setPriority(Notification.PRIORITY_MAX).setContentIntent(fs).setAutoCancel(!loud);
        if(loud){
            Intent di=new Intent(this,ParentMonitorService.class).setAction(ACTION_DISMISS_ALARM);
            PendingIntent dismiss=PendingIntent.getService(this,403,di,PendingIntent.FLAG_IMMUTABLE|PendingIntent.FLAG_UPDATE_CURRENT);
            b.setFullScreenIntent(fs,true).setOngoing(true).addAction(android.R.drawable.ic_menu_close_clear_cancel,"Dismiss",dismiss);
            startLoudAlarm();
        }
        getSystemService(NotificationManager.class).notify(loud?9101:9102,b.build());
    }

    private synchronized void startLoudAlarm(){
        if(alarmPlayer!=null&&alarmPlayer.isPlaying())return;
        try{PowerManager pm=(PowerManager)getSystemService(POWER_SERVICE);alarmWake=pm.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK,"BabyMonitor:CriticalAlert");alarmWake.acquire(65000);}catch(Exception ignored){}
        try{AudioManager am=(AudioManager)getSystemService(AUDIO_SERVICE);savedAlarmVolume=am.getStreamVolume(AudioManager.STREAM_ALARM);int max=am.getStreamMaxVolume(AudioManager.STREAM_ALARM);am.setStreamVolume(AudioManager.STREAM_ALARM,max,0);}catch(Exception ignored){}
        try{
            Uri u=RingtoneManager.getDefaultUri(RingtoneManager.TYPE_ALARM);if(u==null)u=RingtoneManager.getDefaultUri(RingtoneManager.TYPE_NOTIFICATION);
            alarmPlayer=new MediaPlayer();alarmPlayer.setAudioAttributes(new AudioAttributes.Builder().setUsage(AudioAttributes.USAGE_ALARM).setContentType(AudioAttributes.CONTENT_TYPE_SONIFICATION).build());alarmPlayer.setDataSource(this,u);alarmPlayer.setLooping(true);alarmPlayer.prepare();alarmPlayer.start();
        }catch(Exception ignored){}
        try{vibrator=(Vibrator)getSystemService(VIBRATOR_SERVICE);if(Build.VERSION.SDK_INT>=26)vibrator.vibrate(VibrationEffect.createWaveform(new long[]{0,900,220,900,220,1400},0));else vibrator.vibrate(new long[]{0,900,220,900,220,1400},0);}catch(Exception ignored){}
        main.removeCallbacks(autoStopAlarm);main.postDelayed(autoStopAlarm,60000);
    }

    private final Runnable autoStopAlarm=this::stopLoudAlarm;
    public synchronized void stopLoudAlarm(){
        main.removeCallbacks(autoStopAlarm);
        try{if(alarmPlayer!=null){alarmPlayer.stop();alarmPlayer.release();}}catch(Exception ignored){}alarmPlayer=null;
        try{if(vibrator!=null)vibrator.cancel();}catch(Exception ignored){}vibrator=null;
        try{if(savedAlarmVolume>=0){AudioManager am=(AudioManager)getSystemService(AUDIO_SERVICE);am.setStreamVolume(AudioManager.STREAM_ALARM,savedAlarmVolume,0);}}catch(Exception ignored){}savedAlarmVolume=-1;
        try{if(alarmWake!=null&&alarmWake.isHeld())alarmWake.release();}catch(Exception ignored){}alarmWake=null;
        try{getSystemService(NotificationManager.class).cancel(9101);}catch(Exception ignored){}
    }

    private String randomId(int n){String abc="ABCDEFGHJKLMNPQRSTUVWXYZ23456789";SecureRandom r=new SecureRandom();StringBuilder b=new StringBuilder();for(int i=0;i<n;i++)b.append(abc.charAt(r.nextInt(abc.length())));return b.toString();}

    @Override public void onDestroy(){
        stopRecording();running.set(false);connected=false;current=null;stopLoudAlarm();
        try{if(signalSocket!=null)signalSocket.close();}catch(Exception ignored){}
        try{if(internetBus!=null)internetBus.close();}catch(Exception ignored){}
        ParentPeer p=peer;if(p!=null)p.close();
        for(VideoSink s:sinks)try{if(remoteVideo!=null)remoteVideo.removeSink(s);}catch(Exception ignored){}sinks.clear();
        try{if(localAudio!=null)localAudio.dispose();}catch(Exception ignored){}
        try{if(audioSource!=null)audioSource.dispose();}catch(Exception ignored){}
        try{if(rtc!=null)rtc.close();}catch(Exception ignored){}
        try{if(audioRouting!=null)audioRouting.close();}catch(Exception ignored){}
        io.shutdownNow();super.onDestroy();
    }
    @Override public IBinder onBind(Intent i){return null;}
}
