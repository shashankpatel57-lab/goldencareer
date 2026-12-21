package com.babymonitor.privateapp;

import android.content.Context;
import android.media.*;
import android.opengl.GLES20;
import android.os.PowerManager;
import android.view.Surface;
import org.webrtc.*;
import java.io.File;
import java.nio.*;
import java.text.SimpleDateFormat;
import java.util.*;
import java.util.concurrent.*;
import java.util.concurrent.atomic.AtomicBoolean;

/** Recorder owns its codecs, muxer and EGL context on one worker thread.
 * Captures the decoded remote track, never the parent microphone or screen. */
final class NurseryRecorder implements VideoSink, AudioTrackSink {
    enum Mode {
        AUDIO("Audio only", "m4a", true, false),
        VIDEO("Video only", "mp4", false, true),
        BOTH("Audio + video", "mp4", true, true);
        final String label, ext; final boolean audio, video;
        Mode(String label,String ext,boolean audio,boolean video){this.label=label;this.ext=ext;this.audio=audio;this.video=video;}
    }
    interface Listener { void ended(NurseryRecorder r, File saved, String error); }
    private static final int RATE=48000;
    private static final long MIN_FREE=100L*1024*1024;
    private final ArrayBlockingQueue<Runnable> queue=new ArrayBlockingQueue<>(64);
    private final AtomicBoolean accepting=new AtomicBoolean(true), videoQueued=new AtomicBoolean(false);
    private final long startedNs=System.nanoTime();
    private final EglBase.Context sharedEgl;
    private final Context context;
    private final Listener listener;
    final Mode mode;
    private volatile String fault;
    private volatile boolean receivedAudio,receivedVideo;
    private long lastFrameNs=0, audioNextUs=-1, lastVideoPts=-1;
    private MediaCodec ac,vc;
    private MediaMuxer mux;
    private EglBase egl;
    private VideoFrameDrawer frameDrawer;
    private GlRectDrawer drawer;
    private Surface surface;
    private int width,height,at=-1,vt=-1;
    private boolean started=false;
    private long audioWritten=0,videoWritten=0;
    private final ArrayList<Sample> pending=new ArrayList<>();
    private int pendingBytes=0;
    private static final class Sample {
        final boolean video; final byte[] data; final MediaCodec.BufferInfo info;
        Sample(boolean video,byte[] data,MediaCodec.BufferInfo info){this.video=video;this.data=data;this.info=info;}
    }
    private final File part, finalFile;
    private final Thread thread;
    NurseryRecorder(Context c,Mode mode,EglBase.Context egl,Listener l) throws Exception {
        this.context=c.getApplicationContext();this.mode=mode;this.sharedEgl=egl;this.listener=l;
        File dir=directory(context); if(dir.getUsableSpace()<MIN_FREE)throw new IllegalStateException("Not enough free storage (100 MB required)");
        String base=new SimpleDateFormat("yyyy-MM-dd_HH-mm-ss",Locale.US).format(new Date())+"_"+mode.name().toLowerCase(Locale.US)+"_"+UUID.randomUUID().toString().substring(0,8)+"."+mode.ext;
        finalFile=new File(dir,base);part=new File(dir,base+".part");
        thread=new Thread(this::run,"NurseryRecorder");
    }
    static File directory(Context c){
        File base=c.getExternalFilesDir(null);if(base==null)base=c.getFilesDir();
        File dir=new File(base,"Recordings");if(!dir.isDirectory()&&!dir.mkdirs())throw new IllegalStateException("Can't create recording folder");return dir;
    }
    void start(){thread.start();}
    synchronized void stop(){accepting.set(false);}
    private synchronized boolean enqueue(Runnable task){return accepting.get()&&queue.offer(task);}
    boolean active(){return accepting.get();}
    String status(){
        if(!accepting.get())return "Saving recording…";
        if((mode.audio&&!receivedAudio)||(mode.video&&!receivedVideo))return "Waiting for "+(mode.audio&&!receivedAudio?"audio":"video")+" stream…";
        long seconds=(System.nanoTime()-startedNs)/1000000000L;
        return String.format(Locale.US,"● REC  %02d:%02d:%02d  •  %s",seconds/3600,(seconds/60)%60,seconds%60,mode.label);
    }
    private long nowUs(){return Math.max(0,(System.nanoTime()-startedNs)/1000);}
    @Override public void onFrame(VideoFrame frame){
        if(!mode.video||!accepting.get())return;
        long now=System.nanoTime(); if(now-lastFrameNs<55_000_000L||!videoQueued.compareAndSet(false,true))return;
        lastFrameNs=now;long pts=Math.max(0,(now-startedNs)/1000);
        frame.retain();
        if(!enqueue(()->{try{if(fault==null)encodeVideo(frame,pts);}catch(Throwable t){fail(t);}finally{frame.release();videoQueued.set(false);}})){
            frame.release();videoQueued.set(false);
        }
    }
    @Override public void onData(ByteBuffer pcm,int bits,int rate,int channels,int frames,long timestamp){
        if(!mode.audio||!accepting.get()||bits!=16||rate<=0||channels<1||frames<=0)return;
        ByteBuffer b=pcm.duplicate().order(ByteOrder.LITTLE_ENDIAN);
        int available=Math.min(frames,b.remaining()/(2*channels)); if(available<=0)return;
        short[] mono=new short[available];
        for(int i=0;i<available;i++){int sum=0;for(int k=0;k<channels;k++)sum+=b.getShort();mono[i]=(short)(sum/channels);}
        int count=Math.max(1,Math.round(available*(float)RATE/rate));
        byte[] out=new byte[count*2];ByteBuffer dst=ByteBuffer.wrap(out).order(ByteOrder.LITTLE_ENDIAN);
        for(int i=0;i<count;i++){float x=i*(float)rate/RATE;int j=Math.min(available-1,(int)x);int k=Math.min(available-1,j+1);dst.putShort((short)(mono[j]+(mono[k]-mono[j])*(x-j)));}
        long pts=Math.max(0,nowUs()-available*1000000L/rate);
        if(!enqueue(()->{try{if(fault==null)encodeAudio(out,pts);}catch(Throwable t){fail(t);}})&&accepting.get()){fault="Recording stopped: device could not encode audio fast enough";stop();}
    }
    private void fail(Throwable t){if(fault==null)fault="Recording stopped: "+(t.getMessage()==null?t.getClass().getSimpleName():t.getMessage());stop();}
    private void run(){
        PowerManager.WakeLock wake=null;File saved=null;
        try{
            PowerManager pm=(PowerManager)context.getSystemService(Context.POWER_SERVICE);wake=pm.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK,"BabyMonitor:Recording");wake.acquire();
            mux=new MediaMuxer(part.getAbsolutePath(),MediaMuxer.OutputFormat.MUXER_OUTPUT_MPEG_4);
            if(mode.audio)setupAudio();
            long nextCheck=System.nanoTime()+2_000_000_000L;
            while(accepting.get()||!queue.isEmpty()){
                Runnable r=queue.poll(100,TimeUnit.MILLISECONDS);if(r!=null)r.run();
                if(System.nanoTime()>nextCheck){
                    nextCheck=System.nanoTime()+2_000_000_000L;
                    if(part.getParentFile().getUsableSpace()<MIN_FREE){fault="Recording stopped: storage is almost full";stop();}
                    if((!receivedAudio&&mode.audio||!receivedVideo&&mode.video)&&nowUs()>12_000_000L){fault="Recording stopped: requested media did not arrive";stop();}
                }
                if(fault==null){drain(ac,false,false);drain(vc,true,false);}
            }
            if(ac!=null){int i=ac.dequeueInputBuffer(100000);if(i>=0)ac.queueInputBuffer(i,0,0,Math.max(0,audioNextUs),MediaCodec.BUFFER_FLAG_END_OF_STREAM);}
            if(vc!=null)vc.signalEndOfInputStream();
            drain(ac,false,true);drain(vc,true,true);
            if(started&&(!mode.audio||audioWritten>0)&&(!mode.video||videoWritten>0)){
                mux.stop();started=false;mux.release();mux=null;
                if(!part.renameTo(finalFile))throw new IllegalStateException("Unable to finalize recording");
                saved=finalFile;
            }else if(fault==null)fault="No complete recording was received";
        }catch(Throwable t){fail(t);}
        finally{
            stop();
            Runnable r;while((r=queue.poll())!=null)try{r.run();}catch(Throwable ignored){}
            if(drawer!=null)try{drawer.release();}catch(Throwable ignored){}
            if(frameDrawer!=null)try{frameDrawer.release();}catch(Throwable ignored){}
            if(egl!=null)try{egl.release();}catch(Throwable ignored){}
            if(surface!=null)try{surface.release();}catch(Throwable ignored){}
            release(ac);release(vc);
            if(mux!=null){if(started)try{mux.stop();}catch(Throwable ignored){}try{mux.release();}catch(Throwable ignored){}}
            if(saved==null)part.delete();
            if(wake!=null&&wake.isHeld())wake.release();
            listener.ended(this,saved,fault);
        }
    }
    private static void release(MediaCodec c){if(c!=null){try{c.stop();}catch(Throwable ignored){}try{c.release();}catch(Throwable ignored){}}}
    private void setupAudio() throws Exception {
        MediaFormat f=MediaFormat.createAudioFormat(MediaFormat.MIMETYPE_AUDIO_AAC,RATE,1);
        f.setInteger(MediaFormat.KEY_AAC_PROFILE,MediaCodecInfo.CodecProfileLevel.AACObjectLC);
        f.setInteger(MediaFormat.KEY_BIT_RATE,64000);f.setInteger(MediaFormat.KEY_MAX_INPUT_SIZE,16384);
        ac=MediaCodec.createEncoderByType(MediaFormat.MIMETYPE_AUDIO_AAC);ac.configure(f,null,null,MediaCodec.CONFIGURE_FLAG_ENCODE);ac.start();
    }
    private void encodeAudio(byte[] pcm,long pts) throws Exception {
        if(ac==null)return;
        long duration=pcm.length/2*1000000L/RATE;
        if(audioNextUs<0||pts>audioNextUs+100000)audioNextUs=pts;
        int index=ac.dequeueInputBuffer(20000);
        if(index<0){drain(ac,false,false);index=ac.dequeueInputBuffer(20000);}
        if(index<0)throw new IllegalStateException("Audio encoder busy");
        ByteBuffer b=ac.getInputBuffer(index);if(b==null||b.capacity()<pcm.length)throw new IllegalStateException("Audio buffer too small");
        b.clear();b.put(pcm);ac.queueInputBuffer(index,0,pcm.length,audioNextUs,0);audioNextUs+=duration;receivedAudio=true;
        drain(ac,false,false);
    }
    private void setupVideo(VideoFrame frame) throws Exception {
        int w=frame.getRotatedWidth(),h=frame.getRotatedHeight();
        float scale=Math.min(1f,Math.min(1280f/Math.max(w,h),720f/Math.min(w,h)));
        width=Math.max(16,((int)(w*scale)/2)*2);height=Math.max(16,((int)(h*scale)/2)*2);
        MediaFormat f=MediaFormat.createVideoFormat(MediaFormat.MIMETYPE_VIDEO_AVC,width,height);
        f.setInteger(MediaFormat.KEY_COLOR_FORMAT,MediaCodecInfo.CodecCapabilities.COLOR_FormatSurface);
        f.setInteger(MediaFormat.KEY_BIT_RATE,1_300_000);f.setInteger(MediaFormat.KEY_FRAME_RATE,18);f.setInteger(MediaFormat.KEY_I_FRAME_INTERVAL,2);
        vc=MediaCodec.createEncoderByType(MediaFormat.MIMETYPE_VIDEO_AVC);vc.configure(f,null,null,MediaCodec.CONFIGURE_FLAG_ENCODE);
        surface=vc.createInputSurface();vc.start();
        egl=EglBase.create(sharedEgl,EglBase.CONFIG_RECORDABLE);egl.createSurface(surface);egl.makeCurrent();
        frameDrawer=new VideoFrameDrawer();drawer=new GlRectDrawer();
    }
    private void encodeVideo(VideoFrame f,long pts) throws Exception {
        if(vc==null)setupVideo(f);
        drain(vc,true,false);
        egl.makeCurrent();
        GLES20.glViewport(0,0,width,height);GLES20.glClearColor(0,0,0,1);GLES20.glClear(GLES20.GL_COLOR_BUFFER_BIT);
        float scale=Math.min(width/(float)f.getRotatedWidth(),height/(float)f.getRotatedHeight());
        int w=Math.max(1,Math.round(f.getRotatedWidth()*scale)),h=Math.max(1,Math.round(f.getRotatedHeight()*scale));
        frameDrawer.drawFrame(f,drawer,null,(width-w)/2,(height-h)/2,w,h);
        pts=Math.max(lastVideoPts+1,pts);lastVideoPts=pts;egl.swapBuffers(pts*1000);receivedVideo=true;
        drain(vc,true,false);
    }
    private void drain(MediaCodec codec,boolean video,boolean end) throws Exception {
        if(codec==null)return;
        MediaCodec.BufferInfo info=new MediaCodec.BufferInfo();long deadline=System.nanoTime()+2_000_000_000L;
        while(true){
            int i=codec.dequeueOutputBuffer(info,end?10000:0);
            if(i==MediaCodec.INFO_TRY_AGAIN_LATER){if(end&&System.nanoTime()<deadline)continue;return;}
            if(i==MediaCodec.INFO_OUTPUT_FORMAT_CHANGED){
                int idx=mux.addTrack(codec.getOutputFormat());if(video)vt=idx;else at=idx;
                if(!started&&(!mode.audio||at>=0)&&(!mode.video||vt>=0)){mux.start();started=true;for(Sample s:pending)write(s);pending.clear();pendingBytes=0;}
                continue;
            }
            if(i<0)continue;
            try{
                if(info.size>0&&(info.flags&MediaCodec.BUFFER_FLAG_CODEC_CONFIG)==0){
                    ByteBuffer data=codec.getOutputBuffer(i);if(data!=null){data.position(info.offset);data.limit(info.offset+info.size);byte[] bytes=new byte[info.size];data.get(bytes);
                        MediaCodec.BufferInfo copy=new MediaCodec.BufferInfo();copy.set(0,bytes.length,Math.max(0,info.presentationTimeUs),info.flags);
                        Sample s=new Sample(video,bytes,copy);
                        if(started)write(s);else{pendingBytes+=bytes.length;if(pendingBytes>8*1024*1024)throw new IllegalStateException("Waiting too long for both media tracks");pending.add(s);}
                    }
                }
            }finally{codec.releaseOutputBuffer(i,false);}
            if((info.flags&MediaCodec.BUFFER_FLAG_END_OF_STREAM)!=0)return;
        }
    }
    private void write(Sample s){mux.writeSampleData(s.video?vt:at,ByteBuffer.wrap(s.data),s.info);if(s.video)videoWritten++;else audioWritten++;}
}
