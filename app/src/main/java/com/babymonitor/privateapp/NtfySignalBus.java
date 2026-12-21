package com.babymonitor.privateapp;

import org.json.JSONObject;

import java.io.*;
import java.net.HttpURLConnection;
import java.net.URL;
import java.nio.charset.StandardCharsets;
import java.util.LinkedHashSet;
import java.util.Set;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.atomic.AtomicBoolean;

/** Lightweight encrypted signalling transport. Messages are cached briefly by ntfy to survive race/reconnect windows. */
public final class NtfySignalBus implements AutoCloseable {
    public interface Listener { void onMessage(String message); void onState(boolean online, String detail); }
    private final ExecutorService io = Executors.newCachedThreadPool();
    private final AtomicBoolean running = new AtomicBoolean(false);
    private volatile HttpURLConnection subscription;
    private String topic;
    private Listener listener;
    private final Set<String> seen = java.util.Collections.synchronizedSet(new LinkedHashSet<>());

    public void subscribe(String topic, Listener listener) {
        close();
        this.topic = topic;
        this.listener = listener;
        seen.clear();
        running.set(true);
        io.execute(this::listenLoop);
    }

    private void remember(String id) {
        if (id == null || id.isEmpty()) return;
        synchronized (seen) {
            seen.add(id);
            while (seen.size() > 256) {
                String first = seen.iterator().next();
                seen.remove(first);
            }
        }
    }

    private boolean alreadySeen(String id) {
        return id != null && !id.isEmpty() && seen.contains(id);
    }

    private void listenLoop() {
        while (running.get()) {
            HttpURLConnection c = null;
            try {
                // Replay only a short window so a HELLO/ACCEPT isn't lost while the HTTP stream is reconnecting.
                URL u = new URL("https://ntfy.sh/"+topic+"/json?since=30s");
                c = (HttpURLConnection)u.openConnection();
                subscription = c;
                c.setConnectTimeout(8000);
                c.setReadTimeout(65000);
                c.setRequestProperty("Accept","application/x-ndjson");
                c.setRequestProperty("Connection","keep-alive");
                if (c.getResponseCode()!=200) throw new IOException("HTTP "+c.getResponseCode());
                if (listener!=null) listener.onState(true,"Internet signalling online");
                try(BufferedReader r=new BufferedReader(new InputStreamReader(c.getInputStream(), StandardCharsets.UTF_8))){
                    String line;
                    while(running.get() && (line=r.readLine())!=null){
                        try{
                            JSONObject o=new JSONObject(line);
                            if("message".equals(o.optString("event"))){
                                String id=o.optString("id","");
                                if(alreadySeen(id)) continue;
                                remember(id);
                                String m=o.optString("message","");
                                if(!m.isEmpty()&&listener!=null) listener.onMessage(m);
                            }
                        }catch(Exception ignored){}
                    }
                }
            } catch(Exception e){
                if(listener!=null) listener.onState(false,"Internet signalling reconnecting…");
                try{Thread.sleep(1200);}catch(InterruptedException ie){break;}
            } finally {
                if(c!=null)c.disconnect();
                subscription=null;
            }
        }
    }

    public void publish(String topic, String message) {
        if (message == null || message.isEmpty()) return;
        io.execute(() -> {
            HttpURLConnection c=null;
            try{
                c=(HttpURLConnection)new URL("https://ntfy.sh/"+topic).openConnection();
                c.setRequestMethod("POST"); c.setDoOutput(true); c.setConnectTimeout(8000); c.setReadTimeout(8000);
                c.setRequestProperty("Content-Type","text/plain; charset=utf-8");
                // Intentionally allow the normal short ntfy cache. Signalling payload itself is AES-GCM encrypted.
                try(OutputStream out=c.getOutputStream()){out.write(message.getBytes(StandardCharsets.UTF_8));}
                int code=c.getResponseCode();
                if(code<200||code>=300) throw new IOException("HTTP "+code);
            }catch(Exception ignored){}finally{if(c!=null)c.disconnect();}
        });
    }

    @Override public void close() {
        running.set(false);
        HttpURLConnection c=subscription; if(c!=null)c.disconnect();
    }
}
