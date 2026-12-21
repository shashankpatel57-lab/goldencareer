package com.babymonitor.privateapp;

import android.content.Context;
import android.media.MediaRecorder;

import org.webrtc.DefaultVideoDecoderFactory;
import org.webrtc.DefaultVideoEncoderFactory;
import org.webrtc.EglBase;
import org.webrtc.PeerConnection;
import org.webrtc.PeerConnectionFactory;
import org.webrtc.audio.JavaAudioDeviceModule;

import java.util.ArrayList;
import java.util.List;

public final class RtcRuntime implements AutoCloseable {
    private static final Object INIT_LOCK = new Object();
    private static boolean initialized = false;
    private static EglBase rootEgl;

    public final PeerConnectionFactory factory;
    public final EglBase.Context eglContext;
    private final JavaAudioDeviceModule adm;

    public RtcRuntime(Context context, JavaAudioDeviceModule.SamplesReadyCallback samplesCallback) {
        Context app = context.getApplicationContext();
        synchronized (INIT_LOCK) {
            if (!initialized) {
                PeerConnectionFactory.initialize(
                        PeerConnectionFactory.InitializationOptions.builder(app)
                                .setEnableInternalTracer(false)
                                .createInitializationOptions());
                rootEgl = EglBase.create();
                initialized = true;
            }
        }
        eglContext = rootEgl.getEglBaseContext();

        JavaAudioDeviceModule.Builder audioBuilder = JavaAudioDeviceModule.builder(app)
                .setAudioSource(MediaRecorder.AudioSource.VOICE_COMMUNICATION)
                .setUseHardwareAcousticEchoCanceler(true)
                .setUseHardwareNoiseSuppressor(true);
        if (samplesCallback != null) audioBuilder.setSamplesReadyCallback(samplesCallback);
        adm = audioBuilder.createAudioDeviceModule();

        DefaultVideoEncoderFactory enc = new DefaultVideoEncoderFactory(eglContext, true, true);
        DefaultVideoDecoderFactory dec = new DefaultVideoDecoderFactory(eglContext);
        factory = PeerConnectionFactory.builder()
                .setAudioDeviceModule(adm)
                .setVideoEncoderFactory(enc)
                .setVideoDecoderFactory(dec)
                .createPeerConnectionFactory();
    }

    public PeerConnection.RTCConfiguration rtcConfig() {
        List<PeerConnection.IceServer> servers = new ArrayList<>();
        servers.add(PeerConnection.IceServer.builder("stun:stun.l.google.com:19302").createIceServer());
        servers.add(PeerConnection.IceServer.builder("stun:stun1.l.google.com:19302").createIceServer());
        servers.add(PeerConnection.IceServer.builder("stun:stun.cloudflare.com:3478").createIceServer());
        // Public relay fallback for private testing. A dedicated TURN service can be substituted later.
        servers.add(PeerConnection.IceServer.builder("turn:openrelay.metered.ca:80")
                .setUsername("openrelayproject").setPassword("openrelayproject").createIceServer());
        servers.add(PeerConnection.IceServer.builder("turn:openrelay.metered.ca:443")
                .setUsername("openrelayproject").setPassword("openrelayproject").createIceServer());
        servers.add(PeerConnection.IceServer.builder("turn:openrelay.metered.ca:443?transport=tcp")
                .setUsername("openrelayproject").setPassword("openrelayproject").createIceServer());
        servers.add(PeerConnection.IceServer.builder("turns:openrelay.metered.ca:443?transport=tcp")
                .setUsername("openrelayproject").setPassword("openrelayproject").createIceServer());
        PeerConnection.RTCConfiguration c = new PeerConnection.RTCConfiguration(servers);
        c.sdpSemantics = PeerConnection.SdpSemantics.UNIFIED_PLAN;
        c.continualGatheringPolicy = PeerConnection.ContinualGatheringPolicy.GATHER_CONTINUALLY;
        c.tcpCandidatePolicy = PeerConnection.TcpCandidatePolicy.ENABLED;
        c.bundlePolicy = PeerConnection.BundlePolicy.MAXBUNDLE;
        return c;
    }

    public void setSpeakerMuted(boolean muted){adm.setSpeakerMute(muted);}

    @Override public void close() {
        try { factory.dispose(); } catch (Throwable ignored) {}
        try { adm.release(); } catch (Throwable ignored) {}
    }
}
