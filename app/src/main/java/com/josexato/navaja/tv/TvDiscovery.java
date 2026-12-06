package com.josexato.navaja.tv;

import android.content.Context;
import android.net.nsd.NsdManager;
import android.net.nsd.NsdServiceInfo;
import android.util.Log;

import com.josexato.navaja.tv.core.TvDevice;

import java.net.Inet4Address;
import java.net.InetAddress;
import java.util.ArrayDeque;

/**
 * Busca en la red Wi‑Fi los equipos que anuncian el control remoto de Android TV (mDNS, con el NsdManager del
 * sistema). No sale de la red local. Avisa de cada equipo encontrado en un hilo del sistema.
 */
final class TvDiscovery {

    interface Found {
        void onDevice(TvDevice device);
    }

    private static final String TAG = "TvRemoto", TYPE = "_androidtvremote2._tcp.";

    private final NsdManager nsd;
    private final Found found;
    /** Android resuelve de a un equipo por vez: los demás esperan aquí. */
    private final ArrayDeque<NsdServiceInfo> waiting = new ArrayDeque<>();
    private boolean resolving, running;
    private NsdManager.DiscoveryListener listener;

    TvDiscovery(Context c, Found found) {
        this.nsd = (NsdManager) c.getApplicationContext().getSystemService(Context.NSD_SERVICE);
        this.found = found;
    }

    synchronized void start() {
        if (nsd == null || running) return;
        listener = new NsdManager.DiscoveryListener() {
            @Override public void onDiscoveryStarted(String type) { }
            @Override public void onDiscoveryStopped(String type) { }
            @Override public void onStartDiscoveryFailed(String type, int error) { Log.w(TAG, "no se pudo buscar: " + error); }
            @Override public void onStopDiscoveryFailed(String type, int error) { }
            @Override public void onServiceLost(NsdServiceInfo info) { }

            @Override
            public void onServiceFound(NsdServiceInfo info) {
                synchronized (TvDiscovery.this) {
                    waiting.add(info);
                    next();
                }
            }
        };
        try {
            nsd.discoverServices(TYPE, NsdManager.PROTOCOL_DNS_SD, listener);
            running = true;
        } catch (RuntimeException e) {
            Log.w(TAG, "no se pudo empezar a buscar", e);
        }
    }

    synchronized void stop() {
        if (!running) return;
        running = false;
        waiting.clear();
        try {
            nsd.stopServiceDiscovery(listener);
        } catch (RuntimeException e) {
            Log.w(TAG, "no se pudo dejar de buscar", e);
        }
    }

    @SuppressWarnings("deprecation") // resolveService: sirve en todas las versiones de Android que admite Navaja
    private void next() {
        if (resolving || !running) return;
        NsdServiceInfo info = waiting.poll();
        if (info == null) return;
        resolving = true;
        try {
            nsd.resolveService(info, new NsdManager.ResolveListener() {
                @Override
                public void onResolveFailed(NsdServiceInfo i, int error) {
                    done();
                }

                @Override
                public void onServiceResolved(NsdServiceInfo i) {
                    InetAddress a = i.getHost();
                    // Se usa la dirección IPv4: es la que la persona reconoce y la que el televisor muestra en sus ajustes.
                    if (a instanceof Inet4Address && i.getPort() > 0) {
                        found.onDevice(new TvDevice(i.getServiceName(), a.getHostAddress(), i.getPort()));
                    }
                    done();
                }
            });
        } catch (RuntimeException e) {
            resolving = false;
        }
    }

    private synchronized void done() {
        resolving = false;
        next();
    }
}
