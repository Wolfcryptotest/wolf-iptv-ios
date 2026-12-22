package com.wolf.iptv;

import android.app.Activity;
import android.app.AlertDialog;
import android.app.PendingIntent;
import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.content.pm.PackageInfo;
import android.content.pm.PackageInstaller;
import android.net.Uri;
import android.os.Build;
import android.provider.Settings;
import android.widget.Toast;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.BufferedReader;
import java.io.File;
import java.io.FileOutputStream;
import java.io.FileWriter;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.io.OutputStream;
import java.net.HttpURLConnection;
import java.net.Inet4Address;
import java.net.InetAddress;
import java.net.NetworkInterface;
import java.net.ServerSocket;
import java.net.Socket;
import java.net.URL;
import java.text.SimpleDateFormat;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Date;
import java.util.Locale;

/** Wolf IPTV - yönetim servisi (v2.3):
 *  - http://<cihaz-IP>:19877/durum  : sürüm, cihaz, ne oynuyor
 *  - http://<cihaz-IP>:19877/kayit  : donma / hata kaydı (dosyada saklanır, uygulama kapanınca da kalır)
 *  - http://<cihaz-IP>:19877/guncelle : güncelleme kontrolü başlatır (TV'de "Yükle" sorusu çıkar)
 *  - Kendi kendini güncelleme: GitHub android-latest/surum.txt daha yeniyse sorar, onaylanınca indirip kurar. */
public class Yonetim {
    static final int PORT = 19877;
    static final String BASE = "https://github.com/Wolfcryptotest/wolf-iptv-ios/releases/download/android-latest/";
    static final ArrayList<String> LOG = new ArrayList<>();
    static Activity act;
    static File logFile;
    static String simdi = "";
    static long acilis = System.currentTimeMillis();
    static boolean soruldu = false, sunucu = false;
    static final String ACTION = "com.wolf.iptv.KURULUM";

    static synchronized void log(String s) {
        String line = new SimpleDateFormat("yyyy-MM-dd HH:mm:ss", Locale.US).format(new Date()) + " " + s;
        LOG.add(line);
        while (LOG.size() > 500) LOG.remove(0);
        if (logFile != null) {
            try {
                if (logFile.length() > 1024 * 1024) logFile.delete();
                FileWriter w = new FileWriter(logFile, true); w.write(line + "\n"); w.close();
            } catch (Exception e) {}
        }
    }

    static void start(Activity a) {
        act = a;
        logFile = new File(a.getFilesDir(), "wolf_kayit.txt");
        try {   // önceki kayıtları belleğe al
            if (logFile.exists()) {
                BufferedReader r = new BufferedReader(new InputStreamReader(new java.io.FileInputStream(logFile), "UTF-8"));
                String l; ArrayList<String> all = new ArrayList<>();
                while ((l = r.readLine()) != null) all.add(l);
                r.close();
                synchronized (Yonetim.class) { LOG.clear(); LOG.addAll(all.subList(Math.max(0, all.size() - 500), all.size())); }
            }
        } catch (Exception e) {}
        log("UYGULAMA ACILDI surum " + surum() + " (" + Build.MODEL + ", Android " + Build.VERSION.RELEASE + ")");
        if (!sunucu) { sunucu = true; new Thread(Yonetim::serve, "wolf-yonetim").start(); }
        new Thread(() -> { try { Thread.sleep(20000); } catch (Exception e) {} kontrol(false); }).start();
    }

    static String surum() {
        try { PackageInfo p = act.getPackageManager().getPackageInfo(act.getPackageName(), 0); return p.versionName + " (" + kod() + ")"; } catch (Exception e) { return "?"; }
    }

    static long kod() {
        try {
            PackageInfo p = act.getPackageManager().getPackageInfo(act.getPackageName(), 0);
            return Build.VERSION.SDK_INT >= 28 ? p.getLongVersionCode() : p.versionCode;
        } catch (Exception e) { return 0; }
    }

    static String ip() {
        try {
            for (NetworkInterface n : Collections.list(NetworkInterface.getNetworkInterfaces()))
                for (InetAddress a : Collections.list(n.getInetAddresses()))
                    if (!a.isLoopbackAddress() && a instanceof Inet4Address) return a.getHostAddress();
        } catch (Exception e) {}
        return "";
    }

    /* ---------------- küçük HTTP sunucusu ---------------- */
    static void serve() {
        try {
            ServerSocket ss = new ServerSocket(PORT);
            while (true) {
                final Socket s = ss.accept();
                new Thread(() -> handle(s)).start();
            }
        } catch (Exception e) { log("YONETIM SUNUCUSU ACILAMADI " + e.getMessage()); sunucu = false; }
    }

    static void handle(Socket s) {
        try {
            s.setSoTimeout(5000);
            BufferedReader r = new BufferedReader(new InputStreamReader(s.getInputStream(), "UTF-8"));
            String first = r.readLine();
            String path = (first != null && first.split(" ").length > 1) ? first.split(" ")[1] : "/";
            JSONObject o = new JSONObject();
            if (path.startsWith("/durum")) {
                o.put("surum", surum()); o.put("model", Build.MODEL); o.put("android", Build.VERSION.RELEASE);
                o.put("ip", ip()); o.put("acik_dk", (System.currentTimeMillis() - acilis) / 60000);
                Runtime rt = Runtime.getRuntime(); o.put("bellek_mb", (rt.totalMemory() - rt.freeMemory()) / 1048576);
                o.put("oynayan", simdi);
                long[] rm = ramMb(act); o.put("ram_mb", rm[0]); o.put("bos_ram_mb", rm[1]);
                try { android.os.StatFs sf = new android.os.StatFs(android.os.Environment.getDataDirectory().getPath());
                    o.put("depo_mb", sf.getTotalBytes() / 1048576); o.put("bos_depo_mb", sf.getAvailableBytes() / 1048576); } catch (Exception e) {}
            } else if (path.startsWith("/kayit")) {
                JSONArray a = new JSONArray(); synchronized (Yonetim.class) { for (String l : LOG) a.put(l); }
                o.put("log", a);
            } else if (path.startsWith("/guncelle")) {
                soruldu = false; new Thread(() -> kontrol(true)).start(); o.put("ok", true);
            } else if (path.startsWith("/uygulamalar")) {
                o.put("uygulamalar", uygulamalar());
            } else if (path.startsWith("/kaldir")) {
                String pk = path.contains("p=") ? java.net.URLDecoder.decode(path.substring(path.indexOf("p=") + 2).split("&")[0], "UTF-8") : "";
                o.put("sonuc", kaldir(pk));
            } else { o.put("yollar", "/durum /kayit /guncelle /uygulamalar /kaldir?p=paket"); }
            byte[] body = o.toString().getBytes("UTF-8");
            OutputStream out = s.getOutputStream();
            out.write(("HTTP/1.1 200 OK\r\nContent-Type: application/json; charset=utf-8\r\nAccess-Control-Allow-Origin: *\r\nContent-Length: " + body.length + "\r\nConnection: close\r\n\r\n").getBytes("UTF-8"));
            out.write(body); out.flush();
        } catch (Exception e) {
        } finally { try { s.close(); } catch (Exception e) {} }
    }

    /* ---------------- güncelleme ---------------- */
    static String getText(String u) throws Exception {
        HttpURLConnection c = (HttpURLConnection) new URL(u).openConnection();
        c.setInstanceFollowRedirects(true); c.setConnectTimeout(15000); c.setReadTimeout(15000);
        c.setRequestProperty("User-Agent", "WolfIPTV");
        BufferedReader r = new BufferedReader(new InputStreamReader(c.getInputStream(), "UTF-8"));
        String t = r.readLine(); r.close(); return t == null ? "" : t.trim();
    }

    static void kontrol(final boolean elle) {
        try {
            final long yeni = Long.parseLong(getText(BASE + "surum.txt"));
            final long bu = kod();
            if (yeni <= bu) { if (elle) toast("Wolf IPTV güncel (" + surum() + ")"); return; }
            if (soruldu) return;
            soruldu = true;
            log("GUNCELLEME VAR " + bu + " -> " + yeni);
            act.runOnUiThread(() -> new AlertDialog.Builder(act)
                    .setTitle("Wolf IPTV güncellemesi")
                    .setMessage("Yeni sürüm hazır (" + yeni + "). Şimdi indirilip yüklensin mi?\nİzleme birkaç dakika duracak.")
                    .setPositiveButton("Yükle", (d, w) -> new Thread(Yonetim::indirKur).start())
                    .setNegativeButton("Sonra", null)
                    .show());
        } catch (Exception e) { if (elle) toast("Güncelleme kontrol edilemedi: " + e.getMessage()); }
    }

    static void indirKur() {
        try {
            if (Build.VERSION.SDK_INT >= 26 && !act.getPackageManager().canRequestPackageInstalls()) {
                toast("Önce bu uygulamaya \"bilinmeyen uygulama yükleme\" izni verin, sonra Geri'ye basın");
                try {
                    act.startActivity(new Intent(Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES, Uri.parse("package:" + act.getPackageName())));
                } catch (Exception e) { toast("İzin ekranı açılamadı: Ayarlar > Uygulamalar > Wolf IPTV > Bilinmeyen uygulamaları yükle"); }
                soruldu = false;
                return;
            }
            toast("Güncelleme indiriliyor…");
            log("GUNCELLEME INDIRILIYOR");
            HttpURLConnection c = (HttpURLConnection) new URL(BASE + "WolfIPTV.apk").openConnection();
            c.setInstanceFollowRedirects(true); c.setConnectTimeout(20000); c.setReadTimeout(60000);
            c.setRequestProperty("User-Agent", "WolfIPTV");
            PackageInstaller pi = act.getPackageManager().getPackageInstaller();
            PackageInstaller.SessionParams sp = new PackageInstaller.SessionParams(PackageInstaller.SessionParams.MODE_FULL_INSTALL);
            sp.setAppPackageName(act.getPackageName());
            int id = pi.createSession(sp);
            PackageInstaller.Session ses = pi.openSession(id);
            InputStream in = c.getInputStream();
            OutputStream out = ses.openWrite("wolf.apk", 0, -1);
            byte[] buf = new byte[65536]; int n; long tot = 0;
            while ((n = in.read(buf)) > 0) { out.write(buf, 0, n); tot += n; }
            ses.fsync(out); out.close(); in.close();
            log("GUNCELLEME INDIRILDI " + (tot / 1048576) + " MB");
            Intent i = new Intent(ACTION).setPackage(act.getPackageName());
            int fl = PendingIntent.FLAG_UPDATE_CURRENT | (Build.VERSION.SDK_INT >= 31 ? PendingIntent.FLAG_MUTABLE : 0);
            PendingIntent p = PendingIntent.getBroadcast(act, 7, i, fl);
            ses.commit(p.getIntentSender());
            ses.close();
        } catch (Exception e) {
            log("GUNCELLEME HATASI " + e.getMessage());
            toast("Güncelleme başarısız: " + e.getMessage());
            soruldu = false;
        }
    }

    /** kurulum sonucu: sistem onay ekranını açar ya da hatayı yazar */
    static void alici(Context ctx) {
        BroadcastReceiver br = new BroadcastReceiver() {
            @Override public void onReceive(Context c, Intent it) {
                int st = it.getIntExtra(PackageInstaller.EXTRA_STATUS, -999);
                if (st == PackageInstaller.STATUS_PENDING_USER_ACTION) {
                    Intent conf = it.getParcelableExtra(Intent.EXTRA_INTENT);
                    if (conf != null) { conf.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK); try { c.startActivity(conf); } catch (Exception e) { log("ONAY EKRANI ACILAMADI " + e.getMessage()); } }
                } else if (st == PackageInstaller.STATUS_SUCCESS) {
                    log("GUNCELLEME KURULDU");
                } else {
                    String m = it.getStringExtra(PackageInstaller.EXTRA_STATUS_MESSAGE);
                    log("GUNCELLEME KURULAMADI " + st + " " + m);
                    toast("Güncelleme kurulamadı: " + m);
                    soruldu = false;
                }
            }
        };
        if (Build.VERSION.SDK_INT >= 33) ctx.registerReceiver(br, new IntentFilter(ACTION), Context.RECEIVER_NOT_EXPORTED);
        else ctx.registerReceiver(br, new IntentFilter(ACTION));
    }

    static void toast(final String m) {
        if (act == null) return;
        act.runOnUiThread(() -> Toast.makeText(act, m, Toast.LENGTH_LONG).show());
    }

    /** [toplam, boş] bellek MB */
    static long[] ramMb(android.content.Context c) {
        try { android.app.ActivityManager am = (android.app.ActivityManager) c.getSystemService(android.content.Context.ACTIVITY_SERVICE);
            android.app.ActivityManager.MemoryInfo mi = new android.app.ActivityManager.MemoryInfo(); am.getMemoryInfo(mi);
            return new long[]{ mi.totalMem / 1048576, mi.availMem / 1048576 }; } catch (Exception e) { return new long[]{0, 0}; }
    }

    /* ---------------- v2.7: uygulama listesi / kaldırma (TV ekranında kullanıcı onayı ister) ---------------- */
    static JSONArray uygulamalar() {
        JSONArray a = new JSONArray();
        try {
            android.content.pm.PackageManager pm = act.getPackageManager();
            for (android.content.pm.ApplicationInfo ai : pm.getInstalledApplications(0)) {
                JSONObject x = new JSONObject();
                x.put("paket", ai.packageName);
                x.put("ad", String.valueOf(pm.getApplicationLabel(ai)));
                x.put("sistem", (ai.flags & android.content.pm.ApplicationInfo.FLAG_SYSTEM) != 0);
                x.put("acik", ai.enabled);
                x.put("acilabilir", pm.getLeanbackLaunchIntentForPackage(ai.packageName) != null || pm.getLaunchIntentForPackage(ai.packageName) != null);
                try { x.put("mb", new File(ai.sourceDir).length() / 1048576); } catch (Exception e) {}
                a.put(x);
            }
        } catch (Exception e) { log("UYGULAMA LISTESI HATA " + e.getMessage()); }
        return a;
    }

    static String kaldir(final String pk) {
        if (pk == null || pk.isEmpty()) return "paket adi yok";
        if (pk.equals(act.getPackageName()) || pk.equals("android") || pk.startsWith("com.android.") || pk.startsWith("com.google.android.tv") || pk.contains("launcher") || pk.contains("settings"))
            return "korumali paket, dokunulmadi";
        try {
            android.content.pm.ApplicationInfo ai = act.getPackageManager().getApplicationInfo(pk, 0);
            final boolean sistem = (ai.flags & android.content.pm.ApplicationInfo.FLAG_SYSTEM) != 0;
            act.runOnUiThread(() -> {
                try {
                    Intent it = sistem ? new Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.parse("package:" + pk))
                                       : new Intent(Intent.ACTION_DELETE, Uri.parse("package:" + pk));
                    it.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
                    act.startActivity(it);
                } catch (Exception e) { toast("Ekran acilamadi: " + e.getMessage()); }
            });
            log("KALDIRMA EKRANI ACILDI " + pk + (sistem ? " (sistem: ayar sayfasi)" : " (kaldir onayi)"));
            return sistem ? "sistem uygulamasi: TV'de uygulama ayar sayfasi acildi (Devre disi birak / Durmaya zorla / Verileri temizle)" : "TV'de kaldirma onayi soruldu";
        } catch (Exception e) { return "bulunamadi: " + e.getMessage(); }
    }
}
