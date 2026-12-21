package com.babymonitor.privateapp;

import java.net.Inet4Address;
import java.net.InetAddress;
import java.net.NetworkInterface;
import java.util.Collections;

public final class NetworkUtils {
    private NetworkUtils() {}
    public static String localIp() {
        try {
            for (NetworkInterface ni : Collections.list(NetworkInterface.getNetworkInterfaces())) {
                if (!ni.isUp() || ni.isLoopback()) continue;
                for (InetAddress a : Collections.list(ni.getInetAddresses())) {
                    if (a instanceof Inet4Address && !a.isLoopbackAddress()) {
                        String s = a.getHostAddress();
                        if (s != null && (s.startsWith("192.168.") || s.startsWith("10.") || s.startsWith("172."))) return s;
                    }
                }
            }
        } catch (Exception ignored) {}
        return "0.0.0.0";
    }
}
