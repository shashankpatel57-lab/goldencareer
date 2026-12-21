package com.babymonitor.privateapp;

import android.Manifest;
import android.app.*;
import android.content.*;
import android.content.pm.PackageManager;
import android.graphics.Color;
import android.net.wifi.WifiManager;
import android.os.*;
import android.text.InputType;
import android.view.*;
import android.widget.*;

import org.webrtc.RendererCommon;
import org.webrtc.SurfaceViewRenderer;

import java.net.*;
import java.nio.charset.StandardCharsets;

public class ParentActivity extends Activity {
    private final Handler ui=new Handler(Looper.getMainLooper());
    private EditText ipInput,pinInput,remoteInput;
    private TextView connection,battery,lastAlert,discovered,transportLabel,videoHint,audioState,connectedSummary;
    private Button connectBtn,listenBtn,torchBtn,localTab,internetTab,talkBtn,disconnectBtn,testAlarmBtn;
    private LinearLayout ipWrap,remoteWrap,credentialContent,connectedContent;
    private SurfaceViewRenderer renderer;
    private TextView recordingStatus;
    private Button recordAudio,recordVideo,recordBoth,stopRecord;
    private ParentMonitorService attached;
    private boolean rendererReady=false,torch=false,discovering=true;
    private Thread discoverThread;
    private String mode="local";
    private WifiManager.MulticastLock multicastLock;
    private final Runnable tick=new Runnable(){public void run(){refresh();ui.postDelayed(this,300);}};

    @Override public void onCreate(Bundle b){
        super.onCreate(b);getWindow().setStatusBarColor(Ui.BG);getWindow().getDecorView().setSystemUiVisibility(View.SYSTEM_UI_FLAG_LIGHT_STATUS_BAR);
        build();requestPermissionsNeeded();startDiscovery();
    }

    private void build(){
        ScrollView sc=new ScrollView(this);sc.setFillViewport(true);sc.setBackgroundColor(Ui.BG);
        LinearLayout root=Ui.vertical(this);root.setPadding(Ui.dp(this,18),Ui.dp(this,18),Ui.dp(this,18),Ui.dp(this,28));sc.addView(root);

        LinearLayout top=Ui.horizontal(this);TextView back=Ui.text(this,"‹",38,Ui.INK);back.setGravity(Gravity.CENTER);back.setOnClickListener(v->finish());top.addView(back,new LinearLayout.LayoutParams(Ui.dp(this,38),Ui.dp(this,50)));
        LinearLayout nm=Ui.vertical(this);nm.addView(Ui.title(this,"Parent Unit",29));connection=Ui.text(this,"●  Ready to connect",13,Ui.MUTED);nm.addView(connection);top.addView(nm,new LinearLayout.LayoutParams(0,-2,1));root.addView(top);

        LinearLayout pair=Ui.card(this);pair.addView(Ui.title(this,"Secure connection",18));
        credentialContent=Ui.vertical(this);
        TextView sub=Ui.text(this,"Use Nearby / Hotspot for the lowest latency. Use Internet when the two phones are on different networks.",12,Ui.MUTED);sub.setLineSpacing(0,1.15f);sub.setPadding(0,Ui.dp(this,5),0,Ui.dp(this,12));credentialContent.addView(sub);
        LinearLayout tabs=Ui.horizontal(this);localTab=Ui.button(this,"Nearby / Hotspot",true);internetTab=Ui.button(this,"Internet",false);localTab.setOnClickListener(v->setMode("local"));internetTab.setOnClickListener(v->setMode("internet"));tabs.addView(localTab,new LinearLayout.LayoutParams(0,Ui.dp(this,46),1));View tg=new View(this);tabs.addView(tg,new LinearLayout.LayoutParams(Ui.dp(this,8),1));tabs.addView(internetTab,new LinearLayout.LayoutParams(0,Ui.dp(this,46),.8f));credentialContent.addView(tabs);
        discovered=Ui.text(this,"Searching for a nearby Baby Unit…",12,Ui.BRAND_DARK);discovered.setPadding(0,Ui.dp(this,10),0,Ui.dp(this,8));credentialContent.addView(discovered);
        SharedPreferences p=getSharedPreferences("parent",MODE_PRIVATE);mode=p.getString("mode","local");
        ipWrap=Ui.vertical(this);ipWrap.addView(Ui.text(this,"BABY UNIT IP",10,Ui.MUTED));ipInput=input("e.g. 192.168.1.17",false);ipInput.setText(p.getString("ip",""));ipWrap.addView(ipInput,new LinearLayout.LayoutParams(-1,Ui.dp(this,52)));credentialContent.addView(ipWrap);
        remoteWrap=Ui.vertical(this);remoteWrap.setPadding(0,Ui.dp(this,6),0,0);remoteWrap.addView(Ui.text(this,"REMOTE CODE",10,Ui.MUTED));remoteInput=input("e.g. B7KP-R4QD-8M2N",false);remoteInput.setText(p.getString("remoteCode",""));remoteWrap.addView(remoteInput,new LinearLayout.LayoutParams(-1,Ui.dp(this,52)));credentialContent.addView(remoteWrap);
        TextView pl=Ui.text(this,"PAIRING PIN",10,Ui.MUTED);pl.setPadding(0,Ui.dp(this,6),0,0);credentialContent.addView(pl);pinInput=input("6-digit PIN",true);pinInput.setText(p.getString("pin",""));credentialContent.addView(pinInput,new LinearLayout.LayoutParams(-1,Ui.dp(this,52)));
        connectBtn=Ui.button(this,"Connect securely",true);connectBtn.setOnClickListener(v->connect());LinearLayout.LayoutParams cp=new LinearLayout.LayoutParams(-1,Ui.dp(this,56));cp.topMargin=Ui.dp(this,12);credentialContent.addView(connectBtn,cp);pair.addView(credentialContent);

        connectedContent=Ui.vertical(this);connectedContent.setVisibility(View.GONE);connectedContent.setPadding(0,Ui.dp(this,8),0,0);
        LinearLayout statusBox=Ui.vertical(this);statusBox.setPadding(Ui.dp(this,14),Ui.dp(this,12),Ui.dp(this,14),Ui.dp(this,12));statusBox.setBackground(Ui.bg(Color.rgb(235,249,243),14,this));statusBox.addView(Ui.text(this,"CONNECTED SECURELY",10,Ui.SUCCESS));connectedSummary=Ui.title(this,"Live connection active",17);connectedSummary.setPadding(0,Ui.dp(this,3),0,0);statusBox.addView(connectedSummary);connectedContent.addView(statusBox);
        disconnectBtn=Ui.button(this,"Disconnect",false);disconnectBtn.setOnClickListener(v->disconnect());LinearLayout.LayoutParams dp=new LinearLayout.LayoutParams(-1,Ui.dp(this,52));dp.topMargin=Ui.dp(this,10);connectedContent.addView(disconnectBtn,dp);pair.addView(connectedContent);
        LinearLayout.LayoutParams pp=new LinearLayout.LayoutParams(-1,-2);pp.topMargin=Ui.dp(this,12);root.addView(pair,pp);

        LinearLayout live=Ui.card(this);LinearLayout liveTop=Ui.horizontal(this);liveTop.addView(Ui.title(this,"Live nursery",18),new LinearLayout.LayoutParams(0,-2,1));transportLabel=Ui.text(this,"WEBRTC",10,Ui.BRAND_DARK);transportLabel.setTypeface(null,1);transportLabel.setPadding(Ui.dp(this,9),Ui.dp(this,5),Ui.dp(this,9),Ui.dp(this,5));transportLabel.setBackground(Ui.bg(Color.rgb(235,233,255),99,this));liveTop.addView(transportLabel);live.addView(liveTop);
        FrameLayout frame=new FrameLayout(this);frame.setBackground(Ui.bg(Color.rgb(18,23,35),18,this));renderer=new SurfaceViewRenderer(this);renderer.setScalingType(RendererCommon.ScalingType.SCALE_ASPECT_FIT);renderer.setEnableHardwareScaler(true);renderer.setMirror(false);frame.addView(renderer,new FrameLayout.LayoutParams(-1,-1));videoHint=Ui.text(this,"Secure video appears here after connection",13,Color.rgb(190,198,213));videoHint.setGravity(Gravity.CENTER);frame.addView(videoHint,new FrameLayout.LayoutParams(-1,-1));LinearLayout.LayoutParams fp=new LinearLayout.LayoutParams(-1,Ui.dp(this,265));fp.topMargin=Ui.dp(this,12);live.addView(frame,fp);
        LinearLayout controls=Ui.horizontal(this);listenBtn=Ui.button(this,"🔊 Live audio",false);listenBtn.setOnClickListener(v->toggleListen());controls.addView(listenBtn,new LinearLayout.LayoutParams(0,Ui.dp(this,52),1));View g1=new View(this);controls.addView(g1,new LinearLayout.LayoutParams(Ui.dp(this,8),1));talkBtn=Ui.button(this,"🎙 Hold to talk",true);talkBtn.setOnTouchListener((v,e)->{ParentMonitorService s=ParentMonitorService.current;if(s==null||!s.connected)return true;if(e.getAction()==MotionEvent.ACTION_DOWN){s.setTalk(true);talkBtn.setText("Speaking…");return true;}if(e.getAction()==MotionEvent.ACTION_UP||e.getAction()==MotionEvent.ACTION_CANCEL){s.setTalk(false);talkBtn.setText("🎙 Hold to talk");return true;}return true;});controls.addView(talkBtn,new LinearLayout.LayoutParams(0,Ui.dp(this,52),1.28f));View g2=new View(this);controls.addView(g2,new LinearLayout.LayoutParams(Ui.dp(this,8),1));torchBtn=Ui.button(this,"🔦",false);torchBtn.setOnClickListener(v->{torch=!torch;ParentMonitorService s=ParentMonitorService.current;if(s!=null&&s.connected)s.setTorch(torch);torchBtn.setText(torch?"💡":"🔦");});controls.addView(torchBtn,new LinearLayout.LayoutParams(Ui.dp(this,58),Ui.dp(this,52)));LinearLayout.LayoutParams ctlp=new LinearLayout.LayoutParams(-1,-2);ctlp.topMargin=Ui.dp(this,10);live.addView(controls,ctlp);
        audioState=Ui.text(this,"Audio: waiting for connection",11,Ui.MUTED);audioState.setPadding(0,Ui.dp(this,9),0,0);live.addView(audioState);
        LinearLayout.LayoutParams lp=new LinearLayout.LayoutParams(-1,-2);lp.topMargin=Ui.dp(this,14);root.addView(live,lp);

        LinearLayout rec=Ui.card(this);rec.addView(Ui.title(this,"Record nursery",18));
        recordingStatus=Ui.text(this,"Connect to start recording",13,Ui.MUTED);recordingStatus.setPadding(0,Ui.dp(this,7),0,Ui.dp(this,10));rec.addView(recordingStatus);
        recordAudio=recordButton(rec,"Audio only  •  M4A",NurseryRecorder.Mode.AUDIO);
        recordVideo=recordButton(rec,"Video only  •  MP4",NurseryRecorder.Mode.VIDEO);
        recordBoth=recordButton(rec,"Audio + video  •  MP4",NurseryRecorder.Mode.BOTH);
        stopRecord=Ui.button(this,"■  Stop & save recording",false);stopRecord.setTextColor(Ui.DANGER);stopRecord.setOnClickListener(v->{ParentMonitorService s=ParentMonitorService.current;if(s!=null)s.stopRecording();refreshRecording(s);});
        LinearLayout.LayoutParams sr=new LinearLayout.LayoutParams(-1,Ui.dp(this,50));sr.topMargin=Ui.dp(this,7);rec.addView(stopRecord,sr);stopRecord.setVisibility(View.GONE);
        Button library=Ui.button(this,"View saved recordings",false);library.setOnClickListener(v->startActivity(new Intent(this,RecordingsActivity.class)));
        LinearLayout.LayoutParams lr=new LinearLayout.LayoutParams(-1,Ui.dp(this,48));lr.topMargin=Ui.dp(this,8);rec.addView(library,lr);
        TextView note=Ui.text(this,"Saved on this phone. Recording continues while the monitor is running with the screen off.",12,Ui.MUTED);note.setPadding(0,Ui.dp(this,8),0,0);rec.addView(note);
        LinearLayout.LayoutParams rp=new LinearLayout.LayoutParams(-1,-2);rp.topMargin=Ui.dp(this,14);root.addView(rec,rp);
        refreshRecording(null);

        LinearLayout stats=Ui.horizontal(this);battery=stat(stats,"BABY BATTERY","—");lastAlert=stat(stats,"LAST ALERT","None");LinearLayout.LayoutParams sp=new LinearLayout.LayoutParams(-1,-2);sp.topMargin=Ui.dp(this,14);root.addView(stats,sp);
        LinearLayout safety=Ui.card(this);safety.addView(Ui.title(this,"Overnight protection",17));TextView st=Ui.text(this,"Cry alerts use the alarm audio stream with repeating vibration. Motion alerts are high priority. The test button verifies the complete alarm path on this phone.",13,Ui.MUTED);st.setLineSpacing(0,1.2f);st.setPadding(0,Ui.dp(this,7),0,Ui.dp(this,10));safety.addView(st);testAlarmBtn=Ui.button(this,"🔔 Test loud alarm now",false);testAlarmBtn.setOnClickListener(v->{ParentMonitorService s=ParentMonitorService.current;if(s!=null){s.testAlarm();}else Toast.makeText(this,"Connect first, then test the alarm",Toast.LENGTH_SHORT).show();});safety.addView(testAlarmBtn,new LinearLayout.LayoutParams(-1,Ui.dp(this,50)));LinearLayout.LayoutParams sfp=new LinearLayout.LayoutParams(-1,-2);sfp.topMargin=Ui.dp(this,14);root.addView(safety,sfp);
        setContentView(sc);setMode(mode);
    }

    private Button recordButton(LinearLayout card,String label,NurseryRecorder.Mode m){
        Button b=Ui.button(this,label,false);b.setOnClickListener(v->{ParentMonitorService s=ParentMonitorService.current;if(s!=null){s.startRecording(m);refreshRecording(s);}});
        LinearLayout.LayoutParams lp=new LinearLayout.LayoutParams(-1,Ui.dp(this,50));lp.topMargin=Ui.dp(this,6);card.addView(b,lp);return b;
    }
    private void refreshRecording(ParentMonitorService s){
        boolean rec=s!=null&&s.isRecording();boolean connected=s!=null&&s.connected;
        recordAudio.setEnabled(connected&&!rec&&s.audioReady);recordVideo.setEnabled(connected&&!rec&&s.videoReady);recordBoth.setEnabled(connected&&!rec&&s.audioReady&&s.videoReady);
        for(Button b:new Button[]{recordAudio,recordVideo,recordBoth})b.setAlpha(b.isEnabled()?1f:.48f);
        stopRecord.setVisibility(rec?View.VISIBLE:View.GONE);
        recordingStatus.setText(s==null?"Connect to start recording":s.recordingStatus());recordingStatus.setTextColor(rec?Ui.DANGER:Ui.MUTED);
    }
    private EditText input(String hint,boolean pin){EditText e=new EditText(this);e.setHint(hint);e.setTextSize(15);e.setSingleLine(true);e.setPadding(Ui.dp(this,14),0,Ui.dp(this,14),0);e.setBackground(Ui.bordered(Color.WHITE,Color.rgb(218,223,234),14,this));if(pin)e.setInputType(InputType.TYPE_CLASS_NUMBER|InputType.TYPE_NUMBER_VARIATION_PASSWORD);return e;}
    private TextView stat(LinearLayout p,String l,String init){LinearLayout c=Ui.vertical(this);c.setPadding(Ui.dp(this,15),Ui.dp(this,13),Ui.dp(this,15),Ui.dp(this,13));c.setBackground(Ui.bg(Color.WHITE,16,this));c.addView(Ui.text(this,l,10,Ui.MUTED));TextView v=Ui.title(this,init,17);v.setPadding(0,Ui.dp(this,4),0,0);c.addView(v);LinearLayout.LayoutParams lp=new LinearLayout.LayoutParams(0,-2,1);if(p.getChildCount()>0)lp.leftMargin=Ui.dp(this,10);p.addView(c,lp);return v;}

    private void setMode(String m){mode=m;boolean local="local".equals(m);ipWrap.setVisibility(local?View.VISIBLE:View.GONE);remoteWrap.setVisibility(local?View.GONE:View.VISIBLE);discovered.setVisibility(local?View.VISIBLE:View.GONE);localTab.setBackground(Ui.bg(local?Ui.BRAND:Color.rgb(237,239,246),16,this));localTab.setTextColor(local?Color.WHITE:Ui.INK);internetTab.setBackground(Ui.bg(!local?Ui.BRAND:Color.rgb(237,239,246),16,this));internetTab.setTextColor(!local?Color.WHITE:Ui.INK);}

    private void requestPermissionsNeeded(){java.util.ArrayList<String> p=new java.util.ArrayList<>();if(checkSelfPermission(Manifest.permission.RECORD_AUDIO)!=PackageManager.PERMISSION_GRANTED)p.add(Manifest.permission.RECORD_AUDIO);if(Build.VERSION.SDK_INT>=33&&checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS)!=PackageManager.PERMISSION_GRANTED)p.add(Manifest.permission.POST_NOTIFICATIONS);if(!p.isEmpty())requestPermissions(p.toArray(new String[0]),51);}

    private void connect(){
        if(checkSelfPermission(Manifest.permission.RECORD_AUDIO)!=PackageManager.PERMISSION_GRANTED){requestPermissionsNeeded();Toast.makeText(this,"Microphone permission is needed for two-way audio",Toast.LENGTH_LONG).show();return;}
        String ip=ipInput.getText().toString().trim(),pin=pinInput.getText().toString().trim(),code=remoteInput.getText().toString().trim().toUpperCase();
        if(pin.length()<4){Toast.makeText(this,"Enter the pairing PIN shown on Baby Unit",Toast.LENGTH_SHORT).show();return;}
        if("local".equals(mode)&&ip.isEmpty()){Toast.makeText(this,"Enter the Baby Unit IP or wait for nearby discovery",Toast.LENGTH_SHORT).show();return;}
        if("internet".equals(mode)&&code.replace("-","").length()<8){Toast.makeText(this,"Enter the Remote Code shown on Baby Unit",Toast.LENGTH_SHORT).show();return;}
        getSharedPreferences("parent",MODE_PRIVATE).edit().putString("mode",mode).putString("ip",ip).putString("pin",pin).putString("remoteCode",code).apply();
        connectBtn.setText("Connecting…");credentialContent.setVisibility(View.VISIBLE);connectedContent.setVisibility(View.GONE);
        detachRenderer();stopService(new Intent(this,ParentMonitorService.class));
        ui.postDelayed(()->{Intent s=new Intent(this,ParentMonitorService.class).putExtra("mode",mode).putExtra("ip",ip).putExtra("pin",pin).putExtra("remoteCode",code);startForegroundService(s);},300);
    }

    private void disconnect(){
        ParentMonitorService s=ParentMonitorService.current;if(s!=null)s.setTalk(false);
        stopService(new Intent(this,ParentMonitorService.class));detachRenderer();torch=false;torchBtn.setText("🔦");
        credentialContent.setVisibility(View.VISIBLE);connectedContent.setVisibility(View.GONE);connectBtn.setText("Connect securely");connection.setText("●  Disconnected");connection.setTextColor(Ui.MUTED);videoHint.setVisibility(View.VISIBLE);audioState.setText("Audio: disconnected");
    }

    private void refresh(){
        ParentMonitorService s=ParentMonitorService.current;
        refreshRecording(s);
        if(s!=attached){detachRenderer();attached=s;}
        if(s==null){credentialContent.setVisibility(View.VISIBLE);connectedContent.setVisibility(View.GONE);connection.setText("●  Ready to connect");connection.setTextColor(Ui.MUTED);connectBtn.setText("Connect securely");audioState.setText("Audio: waiting for connection");videoHint.setVisibility(View.VISIBLE);return;}
        if(!rendererReady&&s.egl()!=null){try{renderer.init(s.egl(),null);rendererReady=true;s.addVideoSink(renderer);}catch(Throwable ignored){}}
        boolean stableOrReconnecting=s.connected||(s.everConnected&&"Reconnecting…".equals(s.error));
        if(stableOrReconnecting){
            credentialContent.setVisibility(View.GONE);connectedContent.setVisibility(View.VISIBLE);
            if(s.connected){connection.setText("●  CONNECTED • "+s.transport);connection.setTextColor(Ui.SUCCESS);connectedSummary.setText("Connected • "+("internet".equals(mode)?"Internet":"Nearby / Hotspot"));videoHint.setVisibility(s.videoReady?View.GONE:View.VISIBLE);}
            else{connection.setText("●  Reconnecting…");connection.setTextColor(Ui.BRAND_DARK);connectedSummary.setText("Connection interrupted • reconnecting automatically");}
        }else{
            credentialContent.setVisibility(View.VISIBLE);connectedContent.setVisibility(View.GONE);connection.setText("●  "+s.error);connection.setTextColor(s.error.contains("failed")||s.error.contains("Cannot")||s.error.contains("rejected")?Ui.DANGER:Ui.BRAND_DARK);connectBtn.setText("Connect / retry");
        }
        transportLabel.setText("internet".equals(mode)?"INTERNET • WEBRTC":"LOCAL • WEBRTC");
        battery.setText(s.battery<0?"—":s.battery+"%");long a=Math.max(s.cryAt,s.motionAt);if(a>0){long sec=(System.currentTimeMillis()-a)/1000;lastAlert.setText(sec<60?"Just now":(sec/60)+"m ago");}
        listenBtn.setText(s.isListenEnabled()?"🔊 Live audio":"🔇 Audio muted");
        audioState.setText(s.audioReady?(s.isListenEnabled()?"Audio: LIVE • speaker output":"Audio: muted by you"):"Audio: negotiating…");
    }

    private void toggleListen(){ParentMonitorService s=ParentMonitorService.current;if(s==null||!s.connected){Toast.makeText(this,"Connect to Baby Unit first",Toast.LENGTH_SHORT).show();return;}s.setListen(!s.isListenEnabled());listenBtn.setText(s.isListenEnabled()?"🔊 Live audio":"🔇 Audio muted");}
    private void detachRenderer(){if(attached!=null&&rendererReady)try{attached.removeVideoSink(renderer);}catch(Throwable ignored){}if(rendererReady)try{renderer.release();}catch(Throwable ignored){}rendererReady=false;attached=null;}

    private void startDiscovery(){
        try{WifiManager wm=(WifiManager)getApplicationContext().getSystemService(WIFI_SERVICE);multicastLock=wm.createMulticastLock("BabyMonitorDiscovery");multicastLock.setReferenceCounted(false);multicastLock.acquire();}catch(Exception ignored){}
        discoverThread=new Thread(()->{DatagramSocket sock=null;try{sock=new DatagramSocket(null);sock.setReuseAddress(true);sock.bind(new InetSocketAddress(8789));sock.setSoTimeout(2200);byte[] b=new byte[700];while(discovering){DatagramPacket p=new DatagramPacket(b,b.length);try{sock.receive(p);String m=new String(p.getData(),0,p.getLength(), StandardCharsets.UTF_8);if(m.startsWith("BM3|")||m.startsWith("BM2|")){String[] x=m.split("\\|",4);if(x.length>=4){String found=x[1],model=x[2],code=x[3];ui.post(()->{discovered.setText("Nearby Baby Unit: "+model+" • "+found);ipInput.setText(found);if(remoteInput.getText().toString().trim().isEmpty())remoteInput.setText(code);});}}}catch(SocketTimeoutException ignored){}}}catch(Exception e){ui.post(()->discovered.setText("Auto-discovery unavailable • enter IP manually"));}finally{if(sock!=null)sock.close();}},"BM3-Discover");discoverThread.start();
    }

    @Override protected void onResume(){super.onResume();ui.post(tick);}
    @Override protected void onPause(){super.onPause();ui.removeCallbacks(tick);ParentMonitorService s=ParentMonitorService.current;if(s!=null)s.setTalk(false);talkBtn.setText("🎙 Hold to talk");}
    @Override protected void onDestroy(){discovering=false;if(discoverThread!=null)discoverThread.interrupt();try{if(multicastLock!=null&&multicastLock.isHeld())multicastLock.release();}catch(Exception ignored){}detachRenderer();super.onDestroy();}
}
