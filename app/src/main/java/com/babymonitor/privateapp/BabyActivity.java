package com.babymonitor.privateapp;

import android.Manifest;
import android.app.Activity;
import android.content.*;
import android.content.pm.PackageManager;
import android.graphics.Color;
import android.os.*;
import android.view.*;
import android.widget.*;

import org.webrtc.RendererCommon;
import org.webrtc.SurfaceViewRenderer;

import java.security.SecureRandom;

public class BabyActivity extends Activity {
    private static final int REQ=41;
    private SurfaceViewRenderer preview;
    private TextView state,ipText,pinText,remoteText,lastEvent,viewers,internet,motionLabel,cryLabel,detectorStatus;
    private Button start;
    private final Handler h=new Handler(Looper.getMainLooper());
    private String pin,remoteCode;
    private BabyMonitorService attached;
    private boolean rendererReady=false;
    private int motionValue,cryValue;
    private final Runnable tick=new Runnable(){public void run(){refresh();h.postDelayed(this,300);}};

    @Override public void onCreate(Bundle b){super.onCreate(b);getWindow().setStatusBarColor(Ui.BG);getWindow().getDecorView().setSystemUiVisibility(View.SYSTEM_UI_FLAG_LIGHT_STATUS_BAR);ensureCodes();build();requestNeeded();}
    private void ensureCodes(){SharedPreferences p=getSharedPreferences("baby",MODE_PRIVATE);pin=p.getString("pin","");if(pin.isEmpty()){pin=String.format("%06d",new SecureRandom().nextInt(1000000));p.edit().putString("pin",pin).apply();}remoteCode=p.getString("remoteCode","");if(remoteCode.isEmpty()){remoteCode=randomCode();p.edit().putString("remoteCode",remoteCode).apply();}}
    private String randomCode(){String a="ABCDEFGHJKLMNPQRSTUVWXYZ23456789";SecureRandom r=new SecureRandom();StringBuilder b=new StringBuilder();for(int i=0;i<12;i++){if(i==4||i==8)b.append('-');b.append(a.charAt(r.nextInt(a.length())));}return b.toString();}

    private void build(){
        ScrollView sc=new ScrollView(this);sc.setFillViewport(true);sc.setBackgroundColor(Ui.BG);LinearLayout root=Ui.vertical(this);root.setPadding(Ui.dp(this,18),Ui.dp(this,18),Ui.dp(this,18),Ui.dp(this,28));sc.addView(root);
        LinearLayout top=Ui.horizontal(this);TextView back=Ui.text(this,"‹",38,Ui.INK);back.setGravity(Gravity.CENTER);back.setOnClickListener(v->finish());top.addView(back,new LinearLayout.LayoutParams(Ui.dp(this,38),Ui.dp(this,50)));LinearLayout nm=Ui.vertical(this);nm.addView(Ui.title(this,"Baby Unit",29));state=Ui.text(this,"●  Not monitoring",13,Ui.MUTED);nm.addView(state);top.addView(nm,new LinearLayout.LayoutParams(0,-2,1));root.addView(top);

        LinearLayout live=Ui.card(this);LinearLayout lh=Ui.horizontal(this);lh.addView(Ui.title(this,"Camera preview",18),new LinearLayout.LayoutParams(0,-2,1));viewers=Ui.text(this,"0 viewers",11,Ui.MUTED);lh.addView(viewers);live.addView(lh);FrameLayout frame=new FrameLayout(this);frame.setBackground(Ui.bg(Color.rgb(18,23,35),18,this));preview=new SurfaceViewRenderer(this);preview.setScalingType(RendererCommon.ScalingType.SCALE_ASPECT_FIT);preview.setEnableHardwareScaler(true);preview.setMirror(false);frame.addView(preview,new FrameLayout.LayoutParams(-1,-1));LinearLayout.LayoutParams fp=new LinearLayout.LayoutParams(-1,Ui.dp(this,250));fp.topMargin=Ui.dp(this,10);live.addView(frame,fp);LinearLayout.LayoutParams lvp=new LinearLayout.LayoutParams(-1,-2);lvp.topMargin=Ui.dp(this,12);root.addView(live,lvp);

        LinearLayout pair=Ui.card(this);pair.addView(Ui.title(this,"Pair parent phones",18));TextView help=Ui.text(this,"Nearby: same Wi-Fi/hotspot. Internet: use the Remote Code + PIN. V3 retries internet signalling automatically.",13,Ui.MUTED);help.setLineSpacing(0,1.18f);help.setPadding(0,Ui.dp(this,6),0,Ui.dp(this,12));pair.addView(help);LinearLayout r1=Ui.horizontal(this);ipText=valueCard(r1,"LOCAL IP",NetworkUtils.localIp());pinText=valueCard(r1,"PAIRING PIN",pin);pair.addView(r1);LinearLayout rc=Ui.vertical(this);rc.setPadding(Ui.dp(this,13),Ui.dp(this,11),Ui.dp(this,13),Ui.dp(this,11));rc.setBackground(Ui.bg(Color.rgb(244,245,255),14,this));rc.addView(Ui.text(this,"REMOTE CODE • INTERNET",10,Ui.BRAND_DARK));remoteText=Ui.title(this,remoteCode,20);remoteText.setTextIsSelectable(true);rc.addView(remoteText);internet=Ui.text(this,"Internet signalling starts with monitoring",11,Ui.MUTED);internet.setPadding(0,Ui.dp(this,4),0,0);rc.addView(internet);LinearLayout.LayoutParams rcp=new LinearLayout.LayoutParams(-1,-2);rcp.topMargin=Ui.dp(this,10);pair.addView(rc,rcp);LinearLayout.LayoutParams pairp=new LinearLayout.LayoutParams(-1,-2);pairp.topMargin=Ui.dp(this,14);root.addView(pair,pairp);

        SharedPreferences p=getSharedPreferences("baby",MODE_PRIVATE);motionValue=p.getInt("motionSensitivity",55);cryValue=p.getInt("crySensitivity",55);
        LinearLayout sens=Ui.card(this);sens.addView(Ui.title(this,"Smart detection",18));detectorStatus=Ui.text(this,"Detectors start with monitoring",11,Ui.MUTED);detectorStatus.setPadding(0,Ui.dp(this,5),0,Ui.dp(this,10));sens.addView(detectorStatus);
        motionLabel=Ui.text(this,"Movement sensitivity • "+motionValue+"%",12,Ui.MUTED);sens.addView(motionLabel);SeekBar motion=new SeekBar(this);motion.setMax(100);motion.setProgress(motionValue);motion.setOnSeekBarChangeListener(listener(true));sens.addView(motion);
        cryLabel=Ui.text(this,"Cry / sustained sound sensitivity • "+cryValue+"%",12,Ui.MUTED);cryLabel.setPadding(0,Ui.dp(this,4),0,0);sens.addView(cryLabel);SeekBar cry=new SeekBar(this);cry.setMax(100);cry.setProgress(cryValue);cry.setOnSeekBarChangeListener(listener(false));sens.addView(cry);
        TextView hint=Ui.text(this,"Higher = more sensitive. Changes apply live; no restart needed.",11,Ui.MUTED);hint.setPadding(0,Ui.dp(this,5),0,Ui.dp(this,10));sens.addView(hint);
        LinearLayout tests=Ui.horizontal(this);Button tc=Ui.button(this,"Test cry alert",false);Button tm=Ui.button(this,"Test motion",false);tc.setOnClickListener(v->test("cry"));tm.setOnClickListener(v->test("motion"));tests.addView(tc,new LinearLayout.LayoutParams(0,Ui.dp(this,48),1));View gap=new View(this);tests.addView(gap,new LinearLayout.LayoutParams(Ui.dp(this,8),1));tests.addView(tm,new LinearLayout.LayoutParams(0,Ui.dp(this,48),1));sens.addView(tests);LinearLayout.LayoutParams snp=new LinearLayout.LayoutParams(-1,-2);snp.topMargin=Ui.dp(this,14);root.addView(sens,snp);

        lastEvent=Ui.text(this,"No events detected yet",13,Ui.MUTED);lastEvent.setPadding(Ui.dp(this,2),Ui.dp(this,14),0,Ui.dp(this,10));root.addView(lastEvent);start=Ui.button(this,"Start monitoring",true);start.setOnClickListener(v->toggle());root.addView(start,new LinearLayout.LayoutParams(-1,Ui.dp(this,58)));TextView tip=Ui.text(this,"For overnight reliability keep the Baby Unit charging, allow background activity, and secure the phone well away from the cot and baby's reach.",12,Ui.MUTED);tip.setLineSpacing(0,1.18f);tip.setPadding(0,Ui.dp(this,12),0,0);root.addView(tip);setContentView(sc);
    }

    private TextView valueCard(LinearLayout row,String label,String value){LinearLayout c=Ui.vertical(this);c.setPadding(Ui.dp(this,12),Ui.dp(this,10),Ui.dp(this,12),Ui.dp(this,10));c.setBackground(Ui.bg(Color.rgb(246,248,252),14,this));c.addView(Ui.text(this,label,10,Ui.MUTED));TextView v=Ui.title(this,value,17);v.setTextIsSelectable(true);c.addView(v);LinearLayout.LayoutParams lp=new LinearLayout.LayoutParams(0,-2,1);if(row.getChildCount()>0)lp.leftMargin=Ui.dp(this,10);row.addView(c,lp);return v;}
    private SeekBar.OnSeekBarChangeListener listener(boolean motion){return new SeekBar.OnSeekBarChangeListener(){public void onProgressChanged(SeekBar s,int v,boolean f){if(motion){motionValue=v;motionLabel.setText("Movement sensitivity • "+v+"%");}else{cryValue=v;cryLabel.setText("Cry / sustained sound sensitivity • "+v+"%");}getSharedPreferences("baby",MODE_PRIVATE).edit().putInt(motion?"motionSensitivity":"crySensitivity",v).apply();BabyMonitorService b=BabyMonitorService.current;if(b!=null)b.updateSensitivity(motionValue,cryValue);}public void onStartTrackingTouch(SeekBar s){}public void onStopTrackingTouch(SeekBar s){}};}
    private void test(String kind){BabyMonitorService s=BabyMonitorService.current;if(s==null||!s.isRunningNow()){Toast.makeText(this,"Start monitoring and connect the Parent Unit first",Toast.LENGTH_SHORT).show();return;}if(s.viewers()<1){Toast.makeText(this,"No Parent Unit is connected",Toast.LENGTH_SHORT).show();return;}s.testAlert(kind);Toast.makeText(this,"Test "+kind+" alert sent",Toast.LENGTH_SHORT).show();}
    private void requestNeeded(){java.util.ArrayList<String>a=new java.util.ArrayList<>();if(checkSelfPermission(Manifest.permission.CAMERA)!=PackageManager.PERMISSION_GRANTED)a.add(Manifest.permission.CAMERA);if(checkSelfPermission(Manifest.permission.RECORD_AUDIO)!=PackageManager.PERMISSION_GRANTED)a.add(Manifest.permission.RECORD_AUDIO);if(Build.VERSION.SDK_INT>=33&&checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS)!=PackageManager.PERMISSION_GRANTED)a.add(Manifest.permission.POST_NOTIFICATIONS);if(!a.isEmpty())requestPermissions(a.toArray(new String[0]),REQ);}
    private boolean hasCore(){return checkSelfPermission(Manifest.permission.CAMERA)==PackageManager.PERMISSION_GRANTED&&checkSelfPermission(Manifest.permission.RECORD_AUDIO)==PackageManager.PERMISSION_GRANTED;}
    private void toggle(){BabyMonitorService s=BabyMonitorService.current;if(s!=null){stopService(new Intent(this,BabyMonitorService.class));}else{if(!hasCore()){requestNeeded();Toast.makeText(this,"Camera and microphone permissions are required",Toast.LENGTH_LONG).show();return;}startForegroundService(new Intent(this,BabyMonitorService.class));}h.postDelayed(this::refresh,500);}
    private void refresh(){ipText.setText(NetworkUtils.localIp());BabyMonitorService s=BabyMonitorService.current;if(s!=attached){detachRenderer();attached=s;}boolean on=s!=null&&s.isRunningNow();state.setText(on?"●  Monitoring live":"●  Not monitoring");state.setTextColor(on?Ui.SUCCESS:Ui.MUTED);start.setText(on?"Stop monitoring":"Start monitoring");if(on){viewers.setText(s.viewers()+" viewer"+(s.viewers()==1?"":"s"));internet.setText(s.internetState());detectorStatus.setText("Mic "+(s.micActive()?"ACTIVE":"waiting")+" • "+Math.round(s.audioDb())+" dBFS   •   Motion "+Math.round(s.motionScore())+"%");detectorStatus.setTextColor(s.micActive()?Ui.SUCCESS:Ui.MUTED);if(!rendererReady&&s.egl()!=null){try{preview.init(s.egl(),null);rendererReady=true;s.addPreviewSink(preview);}catch(Throwable ignored){}}long c=s.getCryAt(),m=s.getMotionAt();long newest=Math.max(c,m);if(newest>0)lastEvent.setText((c>=m?"Cry-like sound":"Movement")+" detected • "+relative(newest));}else{viewers.setText("0 viewers");internet.setText("Internet signalling starts with monitoring");detectorStatus.setText("Detectors start with monitoring");}}
    private String relative(long t){long sec=Math.max(0,(System.currentTimeMillis()-t)/1000);if(sec<5)return"just now";if(sec<60)return sec+"s ago";return(sec/60)+"m ago";}
    private void detachRenderer(){if(attached!=null&&rendererReady)try{attached.removePreviewSink(preview);}catch(Throwable ignored){}if(rendererReady)try{preview.release();}catch(Throwable ignored){}rendererReady=false;attached=null;}
    @Override protected void onResume(){super.onResume();h.post(tick);}@Override protected void onPause(){super.onPause();h.removeCallbacks(tick);}@Override protected void onDestroy(){detachRenderer();super.onDestroy();}
}
