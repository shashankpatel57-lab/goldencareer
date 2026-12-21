package com.babymonitor.privateapp;

import android.content.Context;
import android.media.AudioDeviceInfo;
import android.media.AudioFocusRequest;
import android.media.AudioManager;
import android.media.AudioAttributes;
import android.os.Build;

/** Keeps WebRTC voice audio on the loudspeaker and restores the previous audio mode on exit. */
public final class AudioRouting implements AutoCloseable {
    private final AudioManager am;
    private final int oldMode;
    private final boolean oldSpeaker;
    private AudioFocusRequest focusRequest;

    public AudioRouting(Context context) {
        am = (AudioManager) context.getSystemService(Context.AUDIO_SERVICE);
        oldMode = am == null ? AudioManager.MODE_NORMAL : am.getMode();
        oldSpeaker = am != null && am.isSpeakerphoneOn();
        if (am == null) return;
        try { am.setMode(AudioManager.MODE_IN_COMMUNICATION); } catch (Throwable ignored) {}
        routeSpeaker();
        requestFocus();
    }

    public void routeSpeaker() {
        if (am == null) return;
        try {
            if (Build.VERSION.SDK_INT >= 31) {
                AudioDeviceInfo speaker = null;
                for (AudioDeviceInfo d : am.getAvailableCommunicationDevices()) {
                    if (d.getType() == AudioDeviceInfo.TYPE_BUILTIN_SPEAKER) { speaker = d; break; }
                }
                if (speaker != null) am.setCommunicationDevice(speaker);
            }
        } catch (Throwable ignored) {}
        try { am.setSpeakerphoneOn(true); } catch (Throwable ignored) {}
        // If the communication stream is muted/near-zero, raise it to a usable level, never above 75%.
        try {
            int max = am.getStreamMaxVolume(AudioManager.STREAM_VOICE_CALL);
            int cur = am.getStreamVolume(AudioManager.STREAM_VOICE_CALL);
            int floor = Math.max(1, (int)Math.ceil(max * 0.55));
            int cap = Math.max(floor, (int)Math.ceil(max * 0.75));
            if (cur < floor) am.setStreamVolume(AudioManager.STREAM_VOICE_CALL, Math.min(cap, floor), 0);
        } catch (Throwable ignored) {}
    }

    private void requestFocus() {
        if (am == null) return;
        try {
            if (Build.VERSION.SDK_INT >= 26) {
                AudioAttributes attrs = new AudioAttributes.Builder()
                        .setUsage(AudioAttributes.USAGE_VOICE_COMMUNICATION)
                        .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH).build();
                focusRequest = new AudioFocusRequest.Builder(AudioManager.AUDIOFOCUS_GAIN_TRANSIENT_EXCLUSIVE)
                        .setAudioAttributes(attrs).setAcceptsDelayedFocusGain(false).build();
                am.requestAudioFocus(focusRequest);
            } else {
                am.requestAudioFocus(null, AudioManager.STREAM_VOICE_CALL, AudioManager.AUDIOFOCUS_GAIN_TRANSIENT);
            }
        } catch (Throwable ignored) {}
    }

    @Override public void close() {
        if (am == null) return;
        try { if (Build.VERSION.SDK_INT >= 31) am.clearCommunicationDevice(); } catch (Throwable ignored) {}
        try { am.setSpeakerphoneOn(oldSpeaker); } catch (Throwable ignored) {}
        try { am.setMode(oldMode); } catch (Throwable ignored) {}
        try {
            if (Build.VERSION.SDK_INT >= 26 && focusRequest != null) am.abandonAudioFocusRequest(focusRequest);
            else am.abandonAudioFocus(null);
        } catch (Throwable ignored) {}
    }
}
