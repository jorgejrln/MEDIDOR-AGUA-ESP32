package com.medidoragua.app;

import android.app.Activity;
import android.app.AlertDialog;
import android.content.Context;
import android.content.SharedPreferences;
import android.graphics.Color;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.net.ConnectivityManager;
import android.net.LinkAddress;
import android.net.LinkProperties;
import android.net.Network;
import android.net.NetworkCapabilities;
import android.net.nsd.NsdManager;
import android.net.nsd.NsdServiceInfo;
import android.net.wifi.WifiManager;
import android.os.Bundle;
import android.text.InputType;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.webkit.WebSettings;
import android.webkit.WebView;
import android.webkit.WebViewClient;
import android.widget.Button;
import android.widget.EditText;
import android.widget.LinearLayout;
import android.widget.ProgressBar;
import android.widget.ScrollView;
import android.widget.TextView;

import java.io.BufferedReader;
import java.io.InputStreamReader;
import java.net.HttpURLConnection;
import java.net.Inet4Address;
import java.net.InetAddress;
import java.net.URL;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.atomic.AtomicInteger;

/**
 * Busca el ESP32 "Medidor de agua" en la red WiFi (mDNS y, de respaldo, revisando
 * todas las direcciones de la red), muestra la lista y al tocar uno abre su tablero.
 */
public class MainActivity extends Activity {

    private static final int BG = Color.parseColor("#0f1720");
    private static final int CARD = Color.parseColor("#17212d");
    private static final int LINE = Color.parseColor("#24313f");
    private static final int TXT = Color.parseColor("#e6edf3");
    private static final int SUB = Color.parseColor("#8b9bab");
    private static final int AGUA = Color.parseColor("#38bdf8");

    private LinearLayout pantallaBuscar, lista;
    private TextView estado;
    private ProgressBar progreso;
    private WebView web;

    private final Map<String, String> encontrados = new LinkedHashMap<>(); // ip -> nombre
    private NsdManager nsd;
    private NsdManager.DiscoveryListener nsdListener;
    private final ArrayDeque<NsdServiceInfo> porResolver = new ArrayDeque<>();
    private boolean resolviendo = false;
    private ExecutorService escaner;
    private Network redWifi;
    private WifiManager.MulticastLock multicast;
    private SharedPreferences prefs;
    private int busqueda = 0;   // para ignorar resultados de busquedas viejas

    @Override
    protected void onCreate(Bundle b) {
        super.onCreate(b);
        prefs = getSharedPreferences("medidor", MODE_PRIVATE);
        getWindow().setStatusBarColor(BG);
        getWindow().setNavigationBarColor(BG);
        construirPantalla();
        buscar();
    }

    // ------------------------------------------------------------------ UI
    private int dp(int v) { return Math.round(v * getResources().getDisplayMetrics().density); }

    private GradientDrawable fondo(int color, int borde) {
        GradientDrawable g = new GradientDrawable();
        g.setColor(color);
        g.setCornerRadius(dp(14));
        g.setStroke(dp(1), borde);
        return g;
    }

    private Button boton(String texto) {
        Button bt = new Button(this);
        bt.setText(texto);
        bt.setAllCaps(false);
        bt.setTextColor(TXT);
        bt.setTextSize(15);
        bt.setBackground(fondo(Color.parseColor("#1e2b3a"), LINE));
        bt.setPadding(dp(16), dp(12), dp(16), dp(12));
        return bt;
    }

    private void construirPantalla() {
        pantallaBuscar = new LinearLayout(this);
        pantallaBuscar.setOrientation(LinearLayout.VERTICAL);
        pantallaBuscar.setBackgroundColor(BG);
        pantallaBuscar.setPadding(dp(20), dp(28), dp(20), dp(20));

        TextView titulo = new TextView(this);
        titulo.setText("💧 Medidor de agua");
        titulo.setTextColor(TXT);
        titulo.setTextSize(26);
        titulo.setTypeface(Typeface.DEFAULT_BOLD);
        pantallaBuscar.addView(titulo);

        TextView nota = new TextView(this);
        nota.setText("Conecta el celular al mismo WiFi que el ESP32.");
        nota.setTextColor(SUB);
        nota.setTextSize(14);
        nota.setPadding(0, dp(6), 0, dp(18));
        pantallaBuscar.addView(nota);

        LinearLayout filaEstado = new LinearLayout(this);
        filaEstado.setGravity(Gravity.CENTER_VERTICAL);
        progreso = new ProgressBar(this);
        filaEstado.addView(progreso, new LinearLayout.LayoutParams(dp(26), dp(26)));
        estado = new TextView(this);
        estado.setTextColor(SUB);
        estado.setTextSize(15);
        estado.setPadding(dp(10), 0, 0, 0);
        filaEstado.addView(estado);
        pantallaBuscar.addView(filaEstado);

        ScrollView sc = new ScrollView(this);
        lista = new LinearLayout(this);
        lista.setOrientation(LinearLayout.VERTICAL);
        lista.setPadding(0, dp(14), 0, dp(14));
        sc.addView(lista);
        pantallaBuscar.addView(sc, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f));

        Button bBuscar = boton("Buscar de nuevo");
        bBuscar.setOnClickListener(v -> buscar());
        pantallaBuscar.addView(bBuscar, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));

        Button bIp = boton("Escribir la IP a mano");
        bIp.setOnClickListener(v -> pedirIp());
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        lp.topMargin = dp(10);
        pantallaBuscar.addView(bIp, lp);

        setContentView(pantallaBuscar);
    }

    private void agregarALista(String ip, String nombre) {
        if (encontrados.containsKey(ip)) return;
        encontrados.put(ip, nombre);

        LinearLayout item = new LinearLayout(this);
        item.setOrientation(LinearLayout.VERTICAL);
        item.setBackground(fondo(CARD, AGUA));
        item.setPadding(dp(16), dp(14), dp(16), dp(14));
        TextView t1 = new TextView(this);
        t1.setText(nombre);
        t1.setTextColor(TXT);
        t1.setTextSize(18);
        t1.setTypeface(Typeface.DEFAULT_BOLD);
        TextView t2 = new TextView(this);
        t2.setText(ip + "  ·  toca para conectar");
        t2.setTextColor(SUB);
        t2.setTextSize(14);
        item.addView(t1);
        item.addView(t2);
        item.setOnClickListener(v -> abrirTablero(ip));

        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        lp.bottomMargin = dp(10);
        lista.addView(item, lp);
        estado.setText("Encontré " + encontrados.size() + " medidor(es)");
    }

    private void pedirIp() {
        EditText in = new EditText(this);
        in.setInputType(InputType.TYPE_CLASS_PHONE);
        in.setHint("ej. 192.168.1.45");
        in.setText(prefs.getString("ultimaIp", ""));
        new AlertDialog.Builder(this)
                .setTitle("IP del ESP32")
                .setMessage("Sale en el Monitor Serie del IDE de Arduino.")
                .setView(in)
                .setPositiveButton("Conectar", (d, w) -> {
                    String ip = in.getText().toString().trim();
                    if (!ip.isEmpty()) abrirTablero(ip);
                })
                .setNegativeButton("Cancelar", null)
                .show();
    }

    // ------------------------------------------------------------ tablero
    private void abrirTablero(String ip) {
        prefs.edit().putString("ultimaIp", ip).apply();
        detenerBusqueda();
        web = new WebView(this);
        web.setBackgroundColor(BG);
        WebSettings s = web.getSettings();
        s.setJavaScriptEnabled(true);
        s.setDomStorageEnabled(true);
        web.setWebViewClient(new WebViewClient() {
            @Override
            @SuppressWarnings("deprecation")
            public void onReceivedError(WebView v, int code, String desc, String url) {
                new AlertDialog.Builder(MainActivity.this)
                        .setTitle("No pude abrir el medidor")
                        .setMessage("Revisa que el ESP32 esté encendido y en el mismo WiFi.\n\n" + desc)
                        .setPositiveButton("Volver", (d, w) -> volverABuscar())
                        .show();
            }
        });
        web.loadUrl("http://" + ip + "/");
        setContentView(web);
    }

    private void volverABuscar() {
        if (web == null) return;
        web.destroy();
        web = null;
        setContentView(pantallaBuscar);
        buscar();
    }

    @Override
    @SuppressWarnings("deprecation")
    public void onBackPressed() {
        if (web != null) volverABuscar();
        else super.onBackPressed();
    }

    // ------------------------------------------------------------ busqueda
    private void buscar() {
        detenerBusqueda();
        final int miBusqueda = ++busqueda;
        encontrados.clear();
        lista.removeAllViews();
        progreso.setVisibility(View.VISIBLE);
        estado.setText("Buscando medidores en el WiFi…");

        redWifi = buscarRedWifi();
        if (redWifi == null) {
            progreso.setVisibility(View.INVISIBLE);
            estado.setText("El celular no está conectado a un WiFi.");
            return;
        }
        // usa el WiFi aunque no tenga internet (por ejemplo la red propia del ESP32)
        ConnectivityManager cm = (ConnectivityManager) getSystemService(Context.CONNECTIVITY_SERVICE);
        cm.bindProcessToNetwork(redWifi);

        WifiManager wm = (WifiManager) getApplicationContext().getSystemService(Context.WIFI_SERVICE);
        multicast = wm.createMulticastLock("medidor");
        multicast.setReferenceCounted(false);
        multicast.acquire();

        iniciarNsd(miBusqueda);                                         // 1) anuncio mDNS
        escanearRed(miBusqueda, prefs.getString("ultimaIp", null));    // 2) revisar toda la red
    }

    @SuppressWarnings("deprecation")
    private Network buscarRedWifi() {
        ConnectivityManager cm = (ConnectivityManager) getSystemService(Context.CONNECTIVITY_SERVICE);
        for (Network n : cm.getAllNetworks()) {
            NetworkCapabilities c = cm.getNetworkCapabilities(n);
            if (c != null && c.hasTransport(NetworkCapabilities.TRANSPORT_WIFI)) return n;
        }
        return null;
    }

    private void detenerBusqueda() {
        busqueda++;
        if (nsd != null && nsdListener != null) {
            try { nsd.stopServiceDiscovery(nsdListener); } catch (Exception ignored) { }
        }
        nsdListener = null;
        porResolver.clear();
        resolviendo = false;
        if (escaner != null) escaner.shutdownNow();
        if (multicast != null && multicast.isHeld()) multicast.release();
    }

    private void iniciarNsd(int miBusqueda) {
        nsd = (NsdManager) getSystemService(Context.NSD_SERVICE);
        nsdListener = new NsdManager.DiscoveryListener() {
            public void onStartDiscoveryFailed(String t, int e) { }
            public void onStopDiscoveryFailed(String t, int e) { }
            public void onDiscoveryStarted(String t) { }
            public void onDiscoveryStopped(String t) { }
            public void onServiceLost(NsdServiceInfo s) { }
            public void onServiceFound(NsdServiceInfo s) {
                if (s.getServiceName().toLowerCase().contains("medidor")) {
                    runOnUiThread(() -> {
                        if (miBusqueda != busqueda) return;
                        porResolver.add(s);
                        resolverSiguiente(miBusqueda);
                    });
                }
            }
        };
        try {
            nsd.discoverServices("_http._tcp", NsdManager.PROTOCOL_DNS_SD, nsdListener);
        } catch (Exception ignored) { }
    }

    @SuppressWarnings("deprecation")
    private void resolverSiguiente(int miBusqueda) {
        if (resolviendo || porResolver.isEmpty()) return;
        resolviendo = true;
        nsd.resolveService(porResolver.poll(), new NsdManager.ResolveListener() {
            public void onResolveFailed(NsdServiceInfo s, int e) { siguiente(); }
            public void onServiceResolved(NsdServiceInfo s) {
                InetAddress h = s.getHost();
                if (h instanceof Inet4Address) {
                    String ip = h.getHostAddress();
                    runOnUiThread(() -> { if (miBusqueda == busqueda) agregarALista(ip, "Medidor de agua"); });
                }
                siguiente();
            }
            private void siguiente() {
                runOnUiThread(() -> {
                    if (miBusqueda != busqueda) return;
                    resolviendo = false;
                    resolverSiguiente(miBusqueda);
                });
            }
        });
    }

    /** Revisa cada direccion de la red (x.x.x.1 a x.x.x.254) preguntando por /api. */
    private void escanearRed(int miBusqueda, String primero) {
        ConnectivityManager cm = (ConnectivityManager) getSystemService(Context.CONNECTIVITY_SERVICE);
        LinkProperties lp = cm.getLinkProperties(redWifi);
        String base = null;
        if (lp != null) {
            for (LinkAddress la : lp.getLinkAddresses()) {
                if (la.getAddress() instanceof Inet4Address) {
                    String ip = la.getAddress().getHostAddress();
                    base = ip.substring(0, ip.lastIndexOf('.') + 1);
                }
            }
        }
        List<String> ips = new ArrayList<>();
        if (primero != null) ips.add(primero);
        if (base != null) for (int i = 1; i <= 254; i++) {
            String ip = base + i;
            if (!ip.equals(primero)) ips.add(ip);
        }
        if (ips.isEmpty()) { terminarSiNada(miBusqueda); return; }

        escaner = Executors.newFixedThreadPool(40);
        final AtomicInteger pendientes = new AtomicInteger(ips.size());
        for (String ip : ips) {
            escaner.execute(() -> {
                if (esMedidor(ip)) {
                    runOnUiThread(() -> { if (miBusqueda == busqueda) agregarALista(ip, "Medidor de agua"); });
                }
                if (pendientes.decrementAndGet() == 0) {
                    // da un momento extra a mDNS antes de decir que no hay nada
                    estado.postDelayed(() -> terminarSiNada(miBusqueda), 2000);
                }
            });
        }
    }

    private void terminarSiNada(int miBusqueda) {
        if (miBusqueda != busqueda) return;
        progreso.setVisibility(View.INVISIBLE);
        if (encontrados.isEmpty()) {
            estado.setText("No encontré ningún medidor. Revisa que el ESP32 esté prendido y en el mismo WiFi.");
        } else {
            estado.setText("Encontré " + encontrados.size() + " medidor(es). Toca uno para conectar.");
        }
    }

    private boolean esMedidor(String ip) {
        HttpURLConnection c = null;
        try {
            c = (HttpURLConnection) redWifi.openConnection(new URL("http://" + ip + "/api"));
            c.setConnectTimeout(700);
            c.setReadTimeout(1200);
            if (c.getResponseCode() != 200) return false;
            BufferedReader r = new BufferedReader(new InputStreamReader(c.getInputStream()));
            StringBuilder sb = new StringBuilder();
            String l;
            while ((l = r.readLine()) != null && sb.length() < 500) sb.append(l);
            return sb.toString().contains("\"ppl\"");
        } catch (Exception e) {
            return false;
        } finally {
            if (c != null) c.disconnect();
        }
    }

    @Override
    protected void onDestroy() {
        detenerBusqueda();
        super.onDestroy();
    }
}
