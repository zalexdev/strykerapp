package com.zalexdev.stryker.utils;

import static android.Manifest.permission.WRITE_EXTERNAL_STORAGE;
import static android.content.Context.VIBRATOR_SERVICE;
import static android.content.Context.WIFI_SERVICE;
import static android.os.Build.VERSION.SDK_INT;
import static android.os.Environment.getExternalStorageDirectory;

import android.annotation.SuppressLint;
import android.app.Activity;
import android.app.Dialog;
import android.content.ActivityNotFoundException;
import android.content.ClipData;
import android.content.ClipboardManager;
import android.content.Context;
import android.content.Intent;
import android.content.SharedPreferences;
import android.content.pm.ApplicationInfo;
import android.content.pm.PackageInfo;
import android.content.pm.PackageManager;
import android.database.Cursor;
import android.database.sqlite.SQLiteDatabase;
import android.graphics.Color;
import android.graphics.drawable.ColorDrawable;
import android.net.Uri;
import android.net.wifi.WifiConfiguration;
import android.net.wifi.WifiManager;
import android.os.Build;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.os.VibrationEffect;
import android.os.Vibrator;
import android.text.TextUtils;
import android.text.format.Formatter;
import android.view.View;
import android.widget.LinearLayout;
import android.widget.TextView;
import android.widget.Toast;

import androidx.annotation.NonNull;
import androidx.cardview.widget.CardView;
import androidx.core.app.ActivityCompat;
import androidx.core.content.FileProvider;
import androidx.security.crypto.EncryptedSharedPreferences;
import androidx.security.crypto.MasterKeys;
import androidx.viewpager.widget.ViewPager;
import androidx.viewpager2.widget.ViewPager2;

import com.google.android.material.switchmaterial.SwitchMaterial;
import com.zalexdev.stryker.BuildConfig;
import com.zalexdev.stryker.R;
import com.zalexdev.stryker.custom.Credentials;
import com.zalexdev.stryker.custom.Device;
import com.zalexdev.stryker.custom.Exploit;
import com.zalexdev.stryker.custom.Module;
import com.zalexdev.stryker.custom.Site;
import com.zalexdev.stryker.engine.Apt;
import com.zalexdev.stryker.engine.EngineType;
import com.zalexdev.stryker.engine.GuestCore;
import com.zalexdev.stryker.engine.RootlessEngine;
import com.zalexdev.stryker.logger.LogTool;
import com.zalexdev.stryker.logger.Logger;

import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

import java.io.BufferedReader;
import java.io.File;
import java.io.FileNotFoundException;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.io.OutputStream;
import java.io.OutputStreamWriter;
import java.net.HttpURLConnection;
import java.net.URI;
import java.security.GeneralSecurityException;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashSet;
import java.util.Locale;
import java.util.Objects;
import java.util.UUID;
import com.stryker.terminal.bridge.StrykerLog;


public class Core {

    public final static String EXECUTE = "/data/data/com.zalexdev.stryker/files/chroot_exec ";
    public final static String BUSYBOX = "/data/data/com.zalexdev.stryker/files/busybox ";
    public final static String SHELL = "bash";
    public final static String CHROOT_ROOT = "/data/local/stryker/release";

    public final static String CHROOT_MARKER_VERSION = "6.5";
    public final static String CHROOT_MARKER = CHROOT_ROOT + "/" + CHROOT_MARKER_VERSION;
    private final static String[] LEGACY_CHROOT_MARKERS = {"6.0", "4.0"};
    public final static String HIDDEN_MAC = "XX:XX:XX:XX:XX:XX";
    public final String versionName = BuildConfig.VERSION_NAME;
    public final int versionInt = BuildConfig.VERSION_CODE;
    public HashMap<String, String> vendorDB = new HashMap<String, String>();
    private final SharedPreferences preferences;
    /** True when the Keystore-backed store could not be opened and
     *  preferences are ephemeral rather than plaintext (see constructor). */
    public static volatile boolean encryptedPrefsUnavailable;
    private static final java.util.concurrent.atomic.AtomicBoolean
            encryptedPrefsWarningShown = new java.util.concurrent.atomic.AtomicBoolean();
    public Context context;
    public Process process;
    public MonitorManager monitorManager;
    public Logger logger;
    public SQLiteDatabase db;
    public SQLiteDatabase dbCodename;
    public SQLiteDatabase dbAdapters;

    private com.zalexdev.stryker.engine.EngineType engineOverride;

    public Core overrideEngine(com.zalexdev.stryker.engine.EngineType type) {
        this.engineOverride = type;
        return this;
    }

    public com.zalexdev.stryker.engine.EngineType engineOverride() {
        return engineOverride;
    }

    public Core(Context context) {

        SharedPreferences preferences1;
        this.context = context;
        try {
            String masterKeyAlias = MasterKeys.getOrCreate(MasterKeys.AES256_GCM_SPEC);
                    preferences1 =  EncryptedSharedPreferences.create(
                    "touchMeAndGetPhoneReset",
                    masterKeyAlias,
                    context,
                    EncryptedSharedPreferences.PrefKeyEncryptionScheme.AES256_SIV,
                    EncryptedSharedPreferences.PrefValueEncryptionScheme.AES256_GCM
            );
        } catch (GeneralSecurityException | IOException e) {
            try {
                String masterKeyAlias = MasterKeys.getOrCreate(MasterKeys.AES256_GCM_SPEC);
                    preferences1 =  EncryptedSharedPreferences.create(
                    "touchMeAndGetPhoneReset",
                    masterKeyAlias,
                    context,
                    EncryptedSharedPreferences.PrefKeyEncryptionScheme.AES256_SIV,
                    EncryptedSharedPreferences.PrefValueEncryptionScheme.AES256_GCM
            ); } catch (GeneralSecurityException | IOException ex) {
            // Fail closed: this store holds WiFi PSKs/PINs and the VNC
            // password, so never silently downgrade to plaintext prefs.
            // Settings simply do not persist until the Keystore recovers.
            encryptedPrefsUnavailable = true;
            StrykerLog.e("Core", "Encrypted preferences unavailable; "
                    + "refusing plaintext fallback", ex);
            preferences1 = new EphemeralPreferences();
        }}
        preferences = preferences1;
        if (encryptedPrefsUnavailable
                && encryptedPrefsWarningShown.compareAndSet(false, true)) {
            // Tell the user once per process instead of silently losing
            // every setting; still no plaintext fallback.
            new Handler(Looper.getMainLooper()).post(() -> Toast.makeText(context,
                    "Secure storage is unavailable, so settings will not be "
                            + "saved until the Android Keystore recovers.",
                    Toast.LENGTH_LONG).show());
        }
        logger = new Logger();
        monitorManager = new MonitorManager(this);
    }

    public Context getContext() {
        return context;
    }

    public int connectWiFi2(String ssid, String psk){
        WifiConfiguration wifiConfig = new WifiConfiguration();
        wifiConfig.SSID = String.format("\"%s\"", ssid);
        wifiConfig.preSharedKey = String.format("\"%s\"",psk);
        WifiManager wifiManager = (WifiManager) context.getSystemService(WIFI_SERVICE);
        int netId = wifiManager.addNetwork(wifiConfig);
        wifiManager.disconnect();
        wifiManager.enableNetwork(netId, true);
        wifiManager.reconnect();
        return netId;
    }

    public void deleteWifi(int netid){
        WifiManager wifiManager = (WifiManager)context.getSystemService(WIFI_SERVICE);
        wifiManager.removeNetwork(netid);
    }

    public void saveNetwork(String bssid, String psk, String pin, String ssid){
        if (bssid == null || bssid.trim().isEmpty()) return;
        ArrayList<String> nw = new ArrayList<>();
        nw.add(psk == null ? "" : psk);
        nw.add(pin == null ? "" : pin);
        nw.add(ssid == null ? "" : ssid);
        nw.add(bssid);
        putListString(bssid,nw);
        addSavedNetwork(bssid);
    }
    public ArrayList<ArrayList<String>> getSavedNetworks(){
        ArrayList<ArrayList<String>> networks = new ArrayList<>();
        for (String bssid : new LinkedHashSet<>(getListString("bssids"))) {
            if (bssid == null || bssid.isEmpty()) continue;
            ArrayList<String> network = getListString(bssid);
            if (network.size() >= 4) networks.add(network);
        }
        return networks;
    }

    public void addSavedNetwork(String bssid){
        ArrayList<String> bssids = getListString("bssids");
        if (bssids.contains(bssid)) return;
        bssids.add(bssid);
        putListString("bssids",bssids);
    }
    public void removeSavedNetwork(String bssid){
        ArrayList<String> bssids = getListString("bssids");
        bssids.removeAll(Collections.singleton(bssid));
        putListString("bssids",bssids);
        remove(bssid);
    }

    public void copyToClipBoard(String s){
        ClipboardManager clipboard = (ClipboardManager) context.getSystemService(Context.CLIPBOARD_SERVICE);
        ClipData clip = ClipData.newPlainText("Stryker", s);
        // Callers copy recovered passwords/keys; keep them out of the
        // clipboard preview/history UI where the platform supports it.
        if (android.os.Build.VERSION.SDK_INT >= 33) {
            android.os.PersistableBundle extras = new android.os.PersistableBundle();
            extras.putBoolean(android.content.ClipDescription.EXTRA_IS_SENSITIVE, true);
            clip.getDescription().setExtras(extras);
        }
        clipboard.setPrimaryClip(clip);
    }
    public ArrayList<String> getNetwork(String bssid){
        return getListString(bssid);
    }


    public int getInt(String key) {
        return preferences.getInt(key, 0);
    }

    public int getInt(String key, int defaultValue) {
        return preferences.getInt(key, defaultValue);
    }


    // Interface names are interpolated into root shell commands all
    // over the app; only ever store/return a plain kernel-style name.
    public static boolean isValidInterfaceName(String name) {
        return name != null && name.matches("[A-Za-z0-9_][A-Za-z0-9_.-]{0,14}");
    }

    private static boolean isInterfacePref(String key) {
        return key != null && key.startsWith("wlan_");
    }

    public String getString(String key) {
        String value = preferences.getString(key, "");
        if (isInterfacePref(key) && value != null && !value.isEmpty()
                && !isValidInterfaceName(value)) {
            return "";
        }
        return value;
    }
    public ArrayList<String> getListString(String key) {
        try {
            return new ArrayList<>(Arrays.asList(TextUtils.split(preferences.getString(key, ""), "‚‗‚")));
        } catch (RuntimeException e) {
            logger.writeLine("Unreadable stored value '" + key + "': " + e, 3, LogTool.CORE);
            return new ArrayList<>();
        }
    }


    public boolean getBoolean(String key) {
        if (preferences != null){
            return preferences.getBoolean(key, false);}else{
            return false;
        }
    }

    public void putInt(String key, int value) {
        isNull(key);
        preferences.edit().putInt(key, value).apply();
    }


    public void putString(String key, String value) {
        isNull(key);
        if (isInterfacePref(key) && value != null && !value.isEmpty()
                && !isValidInterfaceName(value)) {
            return;
        }
        preferences.edit().putString(key, value).apply();
    }

    public void putListString(String key, ArrayList<String> stringList) {
        isNull(key);
        String[] myStringList = stringList.toArray(new String[stringList.size()]);
        preferences.edit().putString(key, TextUtils.join("‚‗‚", myStringList)).apply();
    }

    public void putBoolean(String key, boolean value) {
        isNull(key);
        preferences.edit().putBoolean(key, value).apply();
    }

    public void remove(String key) {
        preferences.edit().remove(key).apply();
    }

    public boolean contains(String key) {
        return preferences != null && preferences.contains(key);
    }

    public void clear() {
        preferences.edit().clear().apply();
    }

    private void isNull(String key) {
        if (key == null) {
            throw new NullPointerException();
        }
    }


    public Logger getLogger() {
        return logger;
    }

    public void toaster(String msg) {
        Toast toast = Toast.makeText(context,
                msg, Toast.LENGTH_SHORT);
        toast.show();
    }
    public void toaster(Activity activity,String msg) {
        activity.runOnUiThread(new Runnable() {
            @Override
            public void run() {
                Toast toast = Toast.makeText(activity,
                        msg, Toast.LENGTH_SHORT);
                toast.show();
            }
        });

    }





    public void vibrate(int mil) {
        if (SDK_INT >= 26) {
            ((Vibrator) context.getSystemService(VIBRATOR_SERVICE)).vibrate(VibrationEffect.createOneShot(mil, VibrationEffect.DEFAULT_AMPLITUDE));
        } else {
            ((Vibrator) context.getSystemService(VIBRATOR_SERVICE)).vibrate(mil);
        }
    }

    public String guestShare() {
        if (isRootless()) return guest().guestSharePath();
        return "/sdcard/Stryker";
    }

    public String hostPath(String path) {
        if (path == null || path.isEmpty()) return null;
        String mapped = null;
        String guestRoot = null;
        for (String candidate : new String[]{"/sdcard/Stryker", "/host"}) {
            if (path.equals(candidate) || path.startsWith(candidate + "/")) {
                guestRoot = candidate;
                break;
            }
        }
        if (guestRoot != null) {
            mapped = getShareRoot() + path.substring(guestRoot.length());
        } else {
            String legacyRoot = getStorage() + "Stryker";
            if (path.startsWith(legacyRoot)) {
                mapped = getShareRoot() + path.substring(legacyRoot.length());
            } else if (path.startsWith(getStorage())) {
                mapped = path;
            }
        }
        return reachableByApp(mapped) ? mapped : null;
    }

    public ArrayList<String> getListFiles(String parentDir) {
        String host = hostPath(parentDir);
        if (host != null) {
            ArrayList<String> names = new ArrayList<>();
            File[] fs = new File(host).listFiles();
            if (fs != null) for (File f : fs) names.add(f.getName());
            return names;
        }
        return customCommand("ls -- " + Apt.shellQuote(parentDir));
    }


    public void saveExploit(Exploit exploit){
        ArrayList<String> exploits = getListString("exploits");
        exploits.add(parseExploit(exploit));
        putListString("exploits",exploits);
    }
    public String parseExploit(Exploit exploit){
        JSONObject exp = new JSONObject();
        try {
            exp.put("title",exploit.getTitle());
            exp.put("path",exploit.getPath());
            exp.put("pattern",exploit.getSuccesspatern());
            exp.put("lang",exploit.getLang());
            exp.put("args",exploit.getArgs());
            exp.put("issys",exploit.getIssystem());
        } catch (JSONException e) {
            e.printStackTrace();
        }
        return exp.toString();
    }

    public Exploit getExploitByTitle(String title){
        Exploit t = new Exploit();
        ArrayList<Exploit> exploits = getExploits();
        for (Exploit e: exploits){
            if (e.getTitle().equals(title)){
                t = e;
                break;
            }
        }
        return t;
    }
    public void updateExploits(){
        customChrootCommand("rm -rf /exploits; mkdir -p /exploits; "
                + "cp -f " + Apt.shellQuote(guestShare() + "/exploits") + "/* /exploits/ 2>/dev/null; "
                + "chmod -R 0755 /exploits", true);
    }

    public void deleteExploit(int id){
        ArrayList<String> exploits = getListString("exploits");
        exploits.remove(id);
        putListString("exploits",exploits);
    }
    public Exploit unparseExploit(String exploitstring){
        Exploit exploit = new Exploit();
        try {
            JSONObject exp = new JSONObject(exploitstring);
            exploit.setTitle(exp.getString("title"));
            exploit.setPath(exp.getString("path"));
            exploit.setSuccesspatern(exp.getString("pattern"));
            exploit.setLang(exp.getString("lang"));
            exploit.setArgs(exp.getString("args"));
            exploit.setIssystem(exp.getBoolean("issys"));
        } catch (JSONException e) {e.printStackTrace();}
        return exploit;
    }
    public ArrayList<Exploit> getExploits(){
        ArrayList<Exploit> list= new ArrayList<>();
        ArrayList<String> exploits = getListString("exploits");
        for (String e : exploits){
            list.add(unparseExploit(e));
        }
        if (!exploits.toString().contains("EternalBlue")){
            Exploit eternal = new Exploit();
            eternal.setTitle("EternalBlue");
            eternal.setPath("eternalscan.py");
            eternal.setArgs(" {IP}");
            eternal.setIssystem(true);
            eternal.setSuccesspatern("VUNLFOUNDED");
            eternal.setLang("Python");
            saveExploit(eternal);
        }
        if (!exploits.toString().contains("SMBGhost")){
            Exploit ghost = new Exploit();
            ghost.setTitle("SMBGhost");
            ghost.setPath("ghostscanner.py");
            ghost.setArgs(" {IP}");
            ghost.setIssystem(true);
            ghost.setSuccesspatern("VUNLFOUNDED");
            ghost.setLang("Python");
            saveExploit(ghost);
        }
        if (!exploits.toString().contains("Bluekeep")){
            Exploit blue = new Exploit();
            blue.setTitle("Bluekeep");
            blue.setPath("bluekeepscan.py");
            blue.setArgs(" {IP}");
            blue.setIssystem(true);
            blue.setSuccesspatern("VULNERABLE");
            blue.setLang("Python");
            saveExploit(blue);
        }
        if (!exploits.toString().contains("CVE-2022-27255")){
            Exploit cve = new Exploit();
            cve.setTitle("CVE-2022-27255");
            cve.setPath("checker.py");
            cve.setArgs(" {IP} {PORT}");
            cve.setIssystem(true);
            cve.setSuccesspatern("Target vulnerable");
            cve.setLang("Python");
            saveExploit(cve);
        }
        return list;
    }

    public static boolean isArm64() {
        if (Build.SUPPORTED_ABIS == null) return false;
        for (String abi : Build.SUPPORTED_ABIS) {
            if ("arm64-v8a".equals(abi)) return true;
        }
        return false;
    }
    public void scale(View v, Float x){
        v.animate().scaleY(x);
        v.animate().scaleX(x);
    }

    @Deprecated
    public String getDeviceNameByPid(String vidPid) {
        if (vidPid == null || !vidPid.contains(":")) return "Unknown";
        String[] parts = vidPid.split(":");
        String raw = com.zalexdev.stryker.netdetect.LegacyDeviceDb.lookupRaw(context, parts[0], parts[1]);
        return raw != null ? raw : "Unknown";
    }

    public String getStorage() {
        return getExternalStorageDirectory().getAbsolutePath() + "/";
    }

    public String getShareRoot() {
        if (isRootless()) {
            File d = guest().shareDir();
            if (d != null) return d.getAbsolutePath();
            File ext = context.getExternalFilesDir(null);
            if (ext != null) return new File(ext, "Stryker").getAbsolutePath();
        }
        return getStorage() + "Stryker";
    }

    public boolean hasAllFilesAccess() {
        try {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
                return android.os.Environment.isExternalStorageManager();
            }
            return context.checkSelfPermission(WRITE_EXTERNAL_STORAGE)
                    == PackageManager.PERMISSION_GRANTED;
        } catch (Throwable t) {
            return false;
        }
    }

    private boolean reachableByApp(String path) {
        if (path == null) return false;
        if (!path.startsWith(getStorage())) return true;
        if (hasAllFilesAccess()) return true;
        File ext = context.getExternalFilesDir(null);
        return ext != null && path.startsWith(ext.getAbsolutePath());
    }
    public final static String PIXIE_HEURISTIC_ASSET = "routes.txt";
    public final static String PIXIE_VERIFIED_ASSET = "pixie_verified.txt";

    private static volatile ArrayList<String> pixieHeuristic;
    private static volatile HashSet<String> pixieVerified;

    private static String normalizeModel(String model) {
        if (model == null) return "";
        return model.trim().replaceAll("\\s+", " ").toLowerCase(Locale.ROOT);
    }

    private ArrayList<String> readAssetLines(String asset) {
        ArrayList<String> lines = new ArrayList<>();
        BufferedReader reader = null;
        try {
            reader = new BufferedReader(new InputStreamReader(context.getAssets().open(asset)));
            String line;
            while ((line = reader.readLine()) != null) {
                String v = normalizeModel(line);
                if (!v.isEmpty()) lines.add(v);
            }
        } catch (IOException e) {
            logger.writeLine("Cannot read " + asset + ": " + e.getMessage(), 3);
        } finally {
            if (reader != null) try { reader.close(); } catch (IOException ignored) {}
        }
        return lines;
    }

    private ArrayList<String> heuristicModels() {
        ArrayList<String> cached = pixieHeuristic;
        if (cached == null) {
            cached = readAssetLines(PIXIE_HEURISTIC_ASSET);
            pixieHeuristic = cached;
        }
        return cached;
    }

    private HashSet<String> verifiedModels() {
        HashSet<String> cached = pixieVerified;
        if (cached == null) {
            cached = new HashSet<>(readAssetLines(PIXIE_VERIFIED_ASSET));
            pixieVerified = cached;
        }
        return cached;
    }

    public boolean isPixieVerified(String model) {
        String needle = normalizeModel(model);
        return !needle.isEmpty() && verifiedModels().contains(needle);
    }

    public boolean checkModel(String model){
        String needle = normalizeModel(model);
        if (needle.isEmpty()) return false;
        if (verifiedModels().contains(needle)) return true;
        for (String m : heuristicModels()) {
            if (needle.contains(m)) return true;
        }
        for (String m : getRouters()) {
            String v = normalizeModel(m);
            if (!v.isEmpty() && needle.contains(v)) return true;
        }
        return false;
    }

    public void installApplication(Context context, String filePath) {
        logger.writeLine("Installing update",1);
        Intent intent = new Intent(Intent.ACTION_VIEW);
        intent.setDataAndType(uriFromFile(context, new File(filePath)), "application/vnd.android.package-archive");
        intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
        intent.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION);
        try {
            context.startActivity(intent);
        } catch (ActivityNotFoundException e) {
            e.printStackTrace();
        }
    }


    private static Uri uriFromFile(Context context, File file) {
        return FileProvider.getUriForFile(context, BuildConfig.APPLICATION_ID + ".provider", file);
    }

    public ArrayList<Module> getModules(){
        return new ArrayList<>();
    }
    public void installModule(String name){
        logger.writeLine("Installing "+name,1);
        ArrayList<String> mods = getListString("installed_modules");
        mods.add(name);
        putListString("installed_modules",mods);
    }
    public boolean checkModule(String name){
        logger.writeLine("Checking if "+name+" is installed",1);
        ArrayList<String> mods = getListString("installed_modules");
        return mods.contains(name);
    }
    public void deleteModule(String name){
        logger.writeLine("Deleting module: "+name,1);
        ArrayList<String> mods = getListString("installed_modules");
        mods.remove(name);
        putListString("installed_modules",mods);
    }

    public String chrootPath(String guestPath){
        if (guestPath == null || guestPath.isEmpty()) return CHROOT_ROOT;
        return CHROOT_ROOT + (guestPath.startsWith("/") ? guestPath : "/" + guestPath);
    }

    public boolean isToolInstalled(String tool){
        switch (tool) {
            case "metasploit": return getBoolean("msf")
                    || guestFileExists("/opt/metasploit-framework/msfconsole",
                                       "/usr/local/bin/msfconsole")
                    || hasBinary("msfconsole");
            case "nuclei": return getBoolean("nuclei")
                    || guestFileExists("/usr/bin/nuclei", "/usr/local/bin/nuclei")
                    || hasBinary("nuclei");
            case "hydra": return getBoolean("hydra")
                    || guestFileExists("/usr/bin/hydra", "/usr/local/bin/hydra")
                    || hasBinary("hydra");
            case "cameradar": return getBoolean("cameradar")
                    || guestFileExists("/usr/bin/cameradar", "/usr/local/bin/cameradar")
                    || hasBinary("cameradar");
            case "searchsploit": return guestFileExists("/opt/exploitdb/searchsploit",
                                       "/usr/local/bin/searchsploit")
                    || hasBinary("searchsploit");
            default: return false;
        }
    }

    public boolean uninstallTool(String tool){
        logger.writeLine("Uninstalling tool: "+tool,1);
        switch (tool) {
            case "metasploit":
                guestRemove("/opt/metasploit-framework /opt/msfpc /usr/local/bin/msfconsole "
                        + "/usr/local/bin/msfvenom /usr/local/bin/msfdb /usr/local/bin/msfd "
                        + "/usr/local/bin/msfrpc /usr/local/bin/msfpc");
                customChrootCommand("snap remove metasploit-framework >/dev/null 2>&1 || true", true);
                putBoolean("msf", false);
                break;
            case "nuclei":
                guestRemove("/usr/bin/nuclei /usr/local/bin/nuclei /root/go/bin/nuclei");
                putBoolean("nuclei", false);
                break;
            case "hydra":
                customChrootCommand(TextUtils.join("; ", Apt.env()) + "; " + Apt.remove("hydra"), true);
                guestRemove("/usr/local/bin/hydra");
                putBoolean("hydra", false);
                break;
            case "cameradar":
                guestRemove("/usr/bin/cameradar /usr/local/bin/cameradar /usr/bin/radar "
                        + "/usr/local/bin/radar");
                putBoolean("cameradar", false);
                break;
            case "searchsploit":
                guestRemove("/opt/exploitdb /usr/local/bin/searchsploit");
                break;
            default:
                return false;
        }
        deleteModule(tool);
        remove("install_status_" + tool);
        return !isToolInstalled(tool);
    }

    public void guestRemove(String spaceSeparatedPaths){
        if (spaceSeparatedPaths == null || spaceSeparatedPaths.trim().isEmpty()) return;
        if (isRootless()) {
            StringBuilder rootlessCmd = new StringBuilder("rm -rf --");
            for (String p : spaceSeparatedPaths.trim().split("\\s+")) {
                if (!p.isEmpty()) rootlessCmd.append(' ').append(Apt.shellQuote(p));
            }
            customChrootCommand(rootlessCmd.toString(), true);
            return;
        }
        StringBuilder cmd = new StringBuilder("rm -rf");
        for (String p : spaceSeparatedPaths.trim().split("\\s+")) {
            if (!p.isEmpty()) cmd.append(' ').append(Apt.shellQuote(chrootPath(p)));
        }
        customCommand(cmd.toString(), true);
    }

    public boolean guestFileExists(String... guestPaths){
        if (guestPaths == null || guestPaths.length == 0) return false;
        StringBuilder test = new StringBuilder();
        for (String p : guestPaths) {
            if (p == null || p.isEmpty()) continue;
            if (test.length() > 0) test.append(" || ");
            test.append("[ -e ").append(Apt.shellQuote(isRootless() ? p : chrootPath(p))).append(" ]");
        }
        if (test.length() == 0) return false;
        String cmd = "{ " + test + "; } && echo " + Apt.INSTALLED_MARK
                + " || echo " + Apt.MISSING_MARK;
        return marked(isRootless() ? customChrootCommand(cmd, true) : customCommand(cmd, true));
    }

    public boolean hasBinary(String bin){
        return marked(customChrootCommand(Apt.hasBinary(bin), true));
    }

    public boolean hasPackage(String pkg){
        return marked(customChrootCommand(Apt.isInstalled(pkg), true));
    }

    private static boolean marked(ArrayList<String> out){
        if (out == null) return false;
        for (String l : out) {
            if (l != null && l.trim().equals(Apt.INSTALLED_MARK)) return true;
        }
        return false;
    }
    public boolean unzip(String zipFile, String targetDirectory)  {
        customCommand(BUSYBOX + "unzip -o " + Apt.shellQuote(zipFile) + " -d " + Apt.shellQuote(targetDirectory));
        return checkFolder(targetDirectory);

    }
    public Boolean mountCore(){
        customMegaCommand("/data/data/com.zalexdev.stryker/files/bootroot");
        boolean mounted = isMounted();
        if (mounted) {
            try { GuestCore.ensure(this); } catch (Throwable ignored) {}
        }
        return mounted;
    }
    public boolean hasLegacyChroot(){
        if (isRootless()) return false;
        if (checkFile(CHROOT_MARKER)) return false;
        for (String m : LEGACY_CHROOT_MARKERS) {
            if (checkFile(CHROOT_ROOT + "/" + m)) return true;
        }
        return false;
    }

    public ArrayList<String> mountsUnder(String path) {
        ArrayList<String> mounts = new ArrayList<>();
        if (path == null || path.isEmpty()) return mounts;
        String root = path.endsWith("/") ? path.substring(0, path.length() - 1) : path;
        for (String s : customCommand("cat /proc/mounts", true)) {
            if (s == null) continue;
            String[] parts = s.trim().split("\\s+");
            if (parts.length < 2) continue;
            String target = parts[1].replace("\\040", " ");
            if (target.equals(root) || target.startsWith(root + "/")) mounts.add(target);
        }
        return mounts;
    }

    private boolean mountTableReadable() {
        for (String s : customCommand("cat /proc/mounts", true)) {
            if (s != null && s.contains(" / ")) return true;
        }
        return false;
    }

    public boolean safeDeleteTree(String path) {
        if (path == null || path.trim().isEmpty() || path.trim().equals("/")) {
            logger.writeLine("Refusing to delete an empty or root path", 3);
            return false;
        }
        if (!mountTableReadable()) {
            logger.writeLine("Could not read /proc/mounts — refusing to delete " + path, 3);
            return false;
        }
        ArrayList<String> live = mountsUnder(path);
        if (!live.isEmpty()) {
            StringBuilder sb = new StringBuilder();
            for (String m : live) {
                if (sb.length() > 0) sb.append(", ");
                sb.append(m);
            }
            logger.writeLine("Refusing to delete " + path + " — still mounted: " + sb, 3);
            return false;
        }
        customCommand("rm -rf " + path);
        return true;
    }

    public boolean purgeChroot(){
        logger.writeLine("Removing the previous chroot", 1);
        unmountCore();
        for (int i = 0; i < 10 && !mountsUnder(CHROOT_ROOT).isEmpty(); i++) {
            try { Thread.sleep(500); } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                break;
            }
        }
        if (!safeDeleteTree(CHROOT_ROOT)) {
            logger.writeLine("Could not unmount the old chroot — refusing to delete it", 3);
            return false;
        }
        boolean gone = !checkFolder(CHROOT_ROOT + "/bin") && !checkFolder(CHROOT_ROOT + "/usr");
        logger.writeLine(gone ? "Previous chroot removed" : "Previous chroot could not be removed",
                gone ? 2 : 3);
        return gone;
    }

    public Boolean unmountCore(){
        customMegaCommand("/data/data/com.zalexdev.stryker/files/killroot");
        return mountTableReadable() && mountsUnder(CHROOT_ROOT).isEmpty();
    }
    public Boolean isMounted(){
        return isChrootMounted(CHROOT_ROOT);
    }
    private boolean isChrootMounted(String root){
        boolean proc = false, sys = false, dev = false, sdcard = false;
        for (String s : customCommand("cat /proc/mounts", true)) {
            if (s == null) continue;
            if (s.contains(" " + root + "/proc ")) proc = true;
            if (s.contains(" " + root + "/sys ")) sys = true;
            if (s.contains(" " + root + "/dev ")) dev = true;
            if (s.contains(" " + root + "/sdcard/Stryker ")) sdcard = true;
        }
        return proc && sys && dev && sdcard;
    }
    public boolean isOldMounted(){
        return checkFolder("/data/local/stryker/beta/sdcard/Stryker");
    }
    public boolean ping(String ip, int port,int timeout) {
        try {
            URI uri;
            if(port !=443){uri = URI.create("http://" + ip + ":" + port + "/");}else{uri = URI.create("https://" + ip + "/"); }
            HttpURLConnection connection = (HttpURLConnection) uri.toURL().openConnection();
            connection.setRequestMethod("GET");
            connection.setConnectTimeout(timeout);
            final Handler handler = new Handler(Looper.getMainLooper());
            handler.postDelayed(connection::disconnect, timeout + 4000);
            return connection.getResponseCode() >= 200 && !(connection.getResponseCode() == 404) && !(connection.getResponseCode() == 403);
        } catch (Exception e) {
            return false;
        }
    }

    public boolean ping(String ip, int timeout) {
        try {
            URI uri;
            uri = URI.create("https://" + ip + "/");
            HttpURLConnection connection = (HttpURLConnection) uri.toURL().openConnection();
            connection.setRequestMethod("GET");
            connection.setConnectTimeout(timeout);
            final Handler handler = new Handler(Looper.getMainLooper());
            handler.postDelayed(connection::disconnect, timeout + 4000);
            return connection.getResponseCode() >= 200 && !(connection.getResponseCode() == 404) && !(connection.getResponseCode() == 403);
        } catch (Exception e) {
            return false;
        }
    }

    public void moveNext(ViewPager2 mPager) {
        mPager.setCurrentItem(mPager.getCurrentItem() + 1);
    }


    public void movePrevious(ViewPager mPager) {
        mPager.setCurrentItem(mPager.getCurrentItem() - 1);
    }
    public boolean isInstalledOnSdCard() {
        PackageManager pm = context.getPackageManager();
        try {
            PackageInfo pi = pm.getPackageInfo(context.getPackageName(), 0);
            ApplicationInfo ai = pi.applicationInfo;
            return (ai.flags & ApplicationInfo.FLAG_EXTERNAL_STORAGE) == ApplicationInfo.FLAG_EXTERNAL_STORAGE;
        } catch (PackageManager.NameNotFoundException ignored) {
        }

        return false;
    }


    public void reCreateProcess(){
        try {
            if (process != null) {
                process.getOutputStream().write("exit\nexit\n".getBytes());
                process.getOutputStream().flush();
                process.destroy();}
            process = Runtime.getRuntime().exec("su");
        } catch (IOException e) {
            e.printStackTrace();
        }
    }

    private volatile boolean suSpawnFailed = false;

    public boolean suSpawnFailed() { return suSpawnFailed; }

    public Process generateSuProcess(){
        try {
            Process process = Runtime.getRuntime().exec("su");
            suSpawnFailed = false;
            return process;
        } catch (IOException e) {
            suSpawnFailed = true;
            logger.writeLine("su is not available on this device", 3);
            try {
                return Runtime.getRuntime().exec(new String[]{"/system/bin/sh", "-c", "exit 1"});
            } catch (IOException ex) {
                return null;
            }
        }
    }


    public enum Presence { YES, NO, UNKNOWN }

    private static final String PROBE_MARK = "__STRYKER_PROBE__";
    private static final int PROBE_ATTEMPTS = 3;
    private static final long PROBE_RETRY_MS = 1200;

    private Presence probe(String test, String path) {
        logger.writeLine("Checking " + ("-d".equals(test) ? "folder " : "file ") + path, 1);
        if (isRootless()) {
            File f = new File(path);
            boolean there = "-d".equals(test) ? f.isDirectory() : f.isFile();
            return there ? Presence.YES : Presence.NO;
        }
        String cmd = "printf '" + PROBE_MARK + "%s\\n' \"$([ " + test + " "
                + Apt.shellQuote(path) + " ] && echo 1 || echo 0)\"";
        for (int attempt = 0; attempt < PROBE_ATTEMPTS; attempt++) {
            for (String line : customCommand(cmd, true)) {
                if (line == null) continue;
                int at = line.indexOf(PROBE_MARK);
                if (at < 0) continue;
                String value = line.substring(at + PROBE_MARK.length()).trim();
                if (value.startsWith("1")) return Presence.YES;
                if (value.startsWith("0")) return Presence.NO;
            }
            if (attempt + 1 < PROBE_ATTEMPTS) {
                try {
                    Thread.sleep(PROBE_RETRY_MS);
                } catch (InterruptedException e) {
                    Thread.currentThread().interrupt();
                    break;
                }
            }
        }
        logger.writeLine("No answer from su about " + path + " — treating it as unknown", 3);
        return Presence.UNKNOWN;
    }

    public Presence probeFile(String path)   { return probe("-f", path); }

    public Presence probeFolder(String path) { return probe("-d", path); }

    public boolean checkFile(String path){
        return probeFile(path) == Presence.YES;
    }

    public boolean checkFolder(String path){
        return probeFolder(path) == Presence.YES;
    }
    public boolean checkMagiskNotification(){
        reCreateProcess();
        if (!getBoolean("offed")){
        String cmd = "/data/data/com.zalexdev.stryker/files/sqlite3 /data/adb/magisk.db \"SELECT notification FROM policies WHERE package_name='com.zalexdev.stryker';\"";
        boolean b = Core.contains(customCommand(cmd),"1");
        if (!b) {
            cmd = "/data/data/com.zalexdev.stryker/files/sqlite3 /data/adb/magisk.db \"SELECT notification FROM policies WHERE uid='"+android.os.Process.myUid()+"';\"";
            b = Core.contains(customCommand(cmd),"1");
        }
        return b;}else{
            return false;
        }
    }

    public boolean checkRoot(){
        return contains(customCommand("id"),"uid=0");
    }


    private static final String RC_MARK = "__STRYKER_RC__";
    // Per-instance nonce so command output (banner/SSID/...) containing the
    // fixed marker cannot fake completion with exit 0.
    private final String rcMark = RC_MARK
            + java.util.UUID.randomUUID().toString().replace("-", "") + ":";
    private static final long IDLE_LIMIT_MS = 10 * 60 * 1000L;

    private ArrayList<String> pumpProcess(Process process, String script, boolean log, String tool,
                                          boolean answerNoOnPrompt) {
        return pumpProcess(process, script, log, tool, answerNoOnPrompt, IDLE_LIMIT_MS);
    }

    private ArrayList<String> pumpProcess(Process process, String script, boolean log, String tool,
                                          boolean answerNoOnPrompt, long idleLimitMs) {
        ArrayList<String> result = new ArrayList<>();
        if (process == null) return result;
        final ArrayList<String> errors = new ArrayList<>();
        // Shared with the stderr/watchdog threads: atomics, and stderr
        // counts as activity so a stderr-only installer is not killed
        // while it is making progress.
        final java.util.concurrent.atomic.AtomicLong lastActivity =
                new java.util.concurrent.atomic.AtomicLong(
                        android.os.SystemClock.elapsedRealtime());
        final java.util.concurrent.atomic.AtomicBoolean finished =
                new java.util.concurrent.atomic.AtomicBoolean(false);
        final java.util.concurrent.atomic.AtomicBoolean timedOut =
                new java.util.concurrent.atomic.AtomicBoolean(false);
        Thread errReader = new Thread(() -> {
            try (BufferedReader br = new BufferedReader(
                    new InputStreamReader(process.getErrorStream()))) {
                String l;
                while ((l = br.readLine()) != null) {
                    lastActivity.set(android.os.SystemClock.elapsedRealtime());
                    synchronized (errors) { errors.add(l); }
                    if (log) logger.writeLine(l, 3, tool);
                }
            } catch (IOException ignored) {
            }
        }, "stryker-su-stderr");
        errReader.setDaemon(true);
        errReader.start();
        Thread watchdog = new Thread(() -> {
            while (!finished.get()) {
                try { Thread.sleep(5000); } catch (InterruptedException e) { return; }
                if (finished.get()) return;
                if (android.os.SystemClock.elapsedRealtime() - lastActivity.get() > idleLimitMs) {
                    timedOut.set(true);
                    process.destroy();
                    return;
                }
            }
        }, "stryker-su-watchdog");
        watchdog.setDaemon(true);
        if (idleLimitMs > 0) watchdog.start();
        boolean sawMark = false;
        try {
            OutputStream stdin = process.getOutputStream();
            stdin.write(script.getBytes());
            stdin.flush();
            if (!answerNoOnPrompt) stdin.close();
            BufferedReader br = new BufferedReader(new InputStreamReader(process.getInputStream()));
            String line;
            boolean pendingBlank = false;
            while ((line = br.readLine()) != null) {
                if (line.startsWith(rcMark)) {
                    sawMark = true;
                    break;
                }
                lastActivity.set(android.os.SystemClock.elapsedRealtime());
                if (line.isEmpty()) {
                    pendingBlank = true;
                    continue;
                }
                if (pendingBlank) {
                    pendingBlank = false;
                    result.add("");
                    if (log) logger.writeLine("", 2, tool);
                }
                result.add(line);
                if (log) logger.writeLine(line, 2, tool);
                if (answerNoOnPrompt && line.contains("no interfaces assigned")) {
                    if (log) logger.writeLine("No interfaces assigned. Answering no", 3, tool);
                    stdin.write("n\n".getBytes());
                    stdin.flush();
                }
            }
            if (answerNoOnPrompt) {
                try { stdin.close(); } catch (IOException ignored) {}
            }
            if (!sawMark) process.waitFor();
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        } catch (IOException ignored) {
        } finally {
            finished.set(true);
            watchdog.interrupt();
            try { errReader.join(sawMark ? 300 : 2000); } catch (InterruptedException ignored) {}
            process.destroy();
        }
        if (timedOut.get()) {
            String msg = "command produced no output for " + (idleLimitMs / 60000)
                    + " min and was killed";
            result.add("[E] " + msg);
            logger.writeLine(msg, 3, tool);
        }
        synchronized (errors) { result.addAll(errors); }
        return result;
    }

    private String terminated(String command) {
        return command + "\nprintf '\\n" + rcMark + "%s\\n' \"$?\"\n";
    }

    public String executeCommand(String command){
        String tool = LogTool.classify(command);
        logger.writeLine("Executing command: " + command,1, tool);
        ArrayList<String> lines = pumpProcess(generateSuProcess(),
                terminated(command) + "exit\nexit\n", true, tool, false);
        StringBuilder result = new StringBuilder();
        for (String l : lines) result.append(l).append('\n');
        if (result.length() > 0) result.setLength(result.length() - 1);
        return result.toString();
    }
    public ArrayList<String> customCommand(String command){
        String tool = LogTool.classify(command);
        logger.writeLine("Executing command: " + command,1, tool);
        return pumpProcess(generateSuProcess(), terminated(command) + "exit\nexit\n", true, tool, false);
    }
    public ArrayList<String> customCommand(String command,boolean nolog){
        return pumpProcess(generateSuProcess(), terminated(command) + "exit\n", false, null, false);
    }

    public ArrayList<String> customCommand(String command, long idleLimitMs){
        String tool = LogTool.classify(command);
        logger.writeLine("Executing command: " + command, 1, tool);
        return pumpProcess(generateSuProcess(), terminated(command) + "exit\nexit\n",
                true, tool, false, idleLimitMs);
    }
    public void threadCommand(String cmd){new Thread(() -> customCommand(cmd)).start();}

    public void threadChrootCommand(String cmd){new Thread(() -> customChrootCommand(cmd)).start();}


    public ArrayList<String> customMegaCommand(String command){
        Process process;
        try {
            process = Runtime.getRuntime().exec("su -mm");
        } catch (IOException e) {
            e.printStackTrace();
            return new ArrayList<>();
        }
        String tool = LogTool.classify(command);
        logger.writeLine("Executing command: " + command,1, tool);
        return pumpProcess(process, terminated(command), true, tool, false);
    }
    public boolean isRootless() {
        return EngineType.isRootless(this);
    }

    public RootlessEngine rootless() {
        return RootlessEngine.get(context);
    }

    public com.zalexdev.stryker.engine.GuestEngine guest() {
        return com.zalexdev.stryker.engine.Engines.active(this);
    }

    public ArrayList<String> customChrootCommand(String command)  {
        if (isRootless()) {
            String tool = LogTool.classify(command);
            logger.writeLine("Executing rootless command: " + command, 1, tool);
            ArrayList<String> out = guest().exec(command);
            for (String l : out) logger.writeLine(l, 2, tool);
            return out;
        }
        String tool = LogTool.classify(command);
        logger.writeLine("Executing chroot command: " + command,1, tool);
        return pumpProcess(generateSuProcess(),
                EXECUTE + "'" + SHELL + "'\n" + terminated(command) + "exit\n", true, tool, true);
    }

    public ArrayList<String> customChrootCommand(String command, boolean nolog)  {
        if (isRootless()) {
            return guest().exec(command);
        }
        return pumpProcess(generateSuProcess(),
                EXECUTE + "'" + SHELL + "'\n" + terminated(command) + "exit\n", false, null, false);
    }

    public void stopAirodump(String outputPrefix) {
        String match = GuestFiles.shellQuote("^airodump-ng .* -w " + outputPrefix + " ");
        customChrootCommand("pkill -INT -f " + match + " >/dev/null 2>&1; "
                + "for i in 1 2 3 4 5; do pgrep -f " + match + " >/dev/null 2>&1 || break; sleep 1; done; true", true);
    }

    @Deprecated
    public boolean guestHasBinary(String bin) {
        return hasBinary(bin);
    }

    public static final String BUSYBOX_ASSET = "busybox64";

    public static File busyboxFile(Context ctx) {
        return new File(ctx.getFilesDir(), "busybox");
    }

    public static boolean extractBusybox(Context ctx) {
        return extractBusybox(ctx, false);
    }

    public static boolean extractBusybox(Context ctx, boolean force) {
        File out = busyboxFile(ctx);
        if (!force && out.length() > 0 && out.canExecute()) return true;
        File tmp = new File(out.getParentFile(), "busybox.part");
        try (InputStream in = ctx.getAssets().open(BUSYBOX_ASSET);
             OutputStream os = new FileOutputStream(tmp)) {
            byte[] buf = new byte[8192];
            int r;
            while ((r = in.read(buf)) != -1) os.write(buf, 0, r);
            os.flush();
        } catch (IOException e) {
            StrykerLog.e("Core", "Failed to extract " + BUSYBOX_ASSET, e);
            tmp.delete();
            return out.length() > 0 && out.canExecute();
        }
        if (tmp.length() <= 0) {
            tmp.delete();
            return false;
        }
        try { tmp.setExecutable(true, false); } catch (Exception ignored) {}
        out.delete();
        if (!tmp.renameTo(out)) {
            tmp.delete();
            return false;
        }
        try { out.setExecutable(true, false); } catch (Exception ignored) {}
        return true;
    }

    public boolean busyboxUsable() {
        for (String l : customCommand(BUSYBOX + "true >/dev/null 2>&1; echo BBEXIT=$?", true)) {
            if (l != null && l.contains("BBEXIT=0")) return true;
        }
        return false;
    }

    public String tarCommand() {
        if (busyboxUsable()) return BUSYBOX + "tar";
        extractBusybox(context, true);
        if (busyboxUsable()) return BUSYBOX + "tar";
        for (String l : customCommand("command -v tar 2>/dev/null", true)) {
            if (l != null && l.trim().startsWith("/")) return l.trim();
        }
        return null;
    }

    public String tarFailureReason() {
        if (suSpawnFailed() || !checkRoot()) {
            return "no root access — su did not return a root shell";
        }
        return "no usable tar — busybox could not run and the system provides none";
    }

    public void moveFile(@NonNull String source, @NonNull String destination){
        if (isRootless()) {
            try {
                File src = new File(source);
                File dst = new File(destination);
                if (dst.getParentFile() != null) dst.getParentFile().mkdirs();
                if (!src.renameTo(dst)) {
                    try (InputStream in = new java.io.FileInputStream(src);
                         OutputStream out = new FileOutputStream(dst)) {
                        byte[] buf = new byte[8192]; int r;
                        while ((r = in.read(buf)) != -1) out.write(buf, 0, r);
                    }
                    src.delete();
                }
            } catch (Exception e) {
                logger.writeLine("Rootless move failed: " + e.getMessage(), 3);
            }
            return;
        }
        customCommand("[ ! -L " + Apt.shellQuote(stripTrailingSlashes(destination)) + " ] && mv -- " + Apt.shellQuote(source) + " " + Apt.shellQuote(destination));
    }
    // A trailing slash makes rm/cp follow a planted symlink at the
    // final component; strip it and refuse symlinked endpoints so a
    // link in shared storage cannot redirect a root rm -rf/cp -R.
    private static String stripTrailingSlashes(String path) {
        if (path == null) return "";
        int end = path.length();
        while (end > 1 && path.charAt(end - 1) == '/') end--;
        return path.substring(0, end);
    }

    public void copyFile(@NonNull String source, @NonNull String destination){
        String src = stripTrailingSlashes(source);
        String dst = stripTrailingSlashes(destination);
        customCommand("[ ! -L " + Apt.shellQuote(src) + " ] && [ ! -L "
                + Apt.shellQuote(dst) + " ] && cp -R -- "
                + Apt.shellQuote(src) + " " + Apt.shellQuote(dst));
    }
    public void deleteFile(@NonNull String file){
        if (isRootless()) {
            deleteRecursively(new File(file));
            return;
        }
        String target = stripTrailingSlashes(file);
        customCommand("[ ! -L " + Apt.shellQuote(target) + " ] && rm -rf -- " + Apt.shellQuote(target));
    }

    private static void deleteRecursively(File target) {
        if (target == null) return;
        // SafeStaging.isSymlink() uses Os.lstat (API 21+); Files.*
        // needs API 26 and minSdk is 24 with no desugaring.
        if (com.zalexdev.stryker.engine.SafeStaging.isSymlink(target)) {
            target.delete();
            return;
        }
        if (!target.exists()) return;
        File[] children = target.listFiles();
        if (children != null) {
            for (File c : children) deleteRecursively(c);
        }
        target.delete();
    }

    public void createFolder(@NonNull String folder){
        if (isRootless()) {
            new File(folder).mkdirs();
            return;
        }
        customCommand("mkdir -- " + Apt.shellQuote(stripTrailingSlashes(folder)));

    }
    /**
     * Restricts the app-private files directory to the owner. This used to
     * run a recursive world-writable chmod over a directory holding root-run
     * scripts (bootroot, busybox) and the guest SSH key, undoing the key's
     * 0600; now directories become owner-only, files keep owner read/write
     * (plus owner execute where they already had it), and symlinks are
     * never followed out of the tree.
     */
    public void chmodFolder(@NonNull String folder){
        if (isRootless()) return;
        restrictToOwner(new File(folder));
        File guestKey = new File(folder, "ssh/id_guest");
        if (guestKey.isFile()) {
            guestKey.setReadable(false, false);
            guestKey.setReadable(true, true);
            guestKey.setWritable(false, false);
            guestKey.setExecutable(false, false);
        }
    }

    private static void restrictToOwner(File file) {
        try {
            if (android.system.OsConstants.S_ISLNK(
                    android.system.Os.lstat(file.getAbsolutePath()).st_mode)) {
                return;
            }
        } catch (Exception e) {
            return;
        }
        if (file.isDirectory()) {
            File[] children = file.listFiles();
            if (children != null) {
                for (File child : children) restrictToOwner(child);
            }
            file.setReadable(false, false);
            file.setReadable(true, true);
            file.setWritable(false, false);
            file.setWritable(true, true);
            file.setExecutable(false, false);
            file.setExecutable(true, true);
        } else if (file.isFile()) {
            boolean executable = file.canExecute();
            file.setReadable(false, false);
            file.setReadable(true, true);
            file.setWritable(false, false);
            file.setWritable(true, true);
            file.setExecutable(false, false);
            if (executable) file.setExecutable(true, true);
        }
    }
    public boolean checkInet(){
        logger.writeLine("Checking internet connection...",1);
        return customCommand("ping -c 1 8.8.8.8 ; echo $?").contains("0");
    }





    public String getVendorByMacFromDB(String mac){
        String vendor = "";
        if (mac == null || mac.length() < 8) return vendor;
        try {
            if (db == null || !db.isOpen()){
                db = SQLiteDatabase.openDatabase("/data/data/com.zalexdev.stryker/files/vendors.db", null, SQLiteDatabase.OPEN_READONLY);
            }
            Cursor cursor = db.rawQuery("select MacPrefix,VendorName from macvendor where MacPrefix LIKE '%"+mac.substring(0,8).toUpperCase(Locale.ROOT)+"%' COLLATE NOCASE", null);
            if (cursor.moveToFirst()) {
                String name = cursor.getString(1);
                if (name != null) vendor = name;
            }
            cursor.close();


        } catch (Exception e) {
            e.printStackTrace();
        }
        return toTitleCase(vendor);
    }
    public String getDeviceByCodeNameFromDB(String codename){
        String model = "";
        try {
            if (dbCodename == null || !dbCodename.isOpen()){
                dbCodename = SQLiteDatabase.openDatabase("/data/data/com.zalexdev.stryker/files/codenames.db", null, SQLiteDatabase.OPEN_READONLY);
            }
            Cursor cursor = dbCodename.rawQuery("SELECT manufacture,model FROM codename WHERE codename = '"+codename+"';", null);

            if (cursor.moveToFirst()) {
                String make = cursor.getString(0);
                String name = cursor.getString(1);
                if (make == null) make = "";
                if (name == null) name = "";
                model = (make + " " + (make.isEmpty() ? name : name.replace(make, ""))).trim();
            }
            cursor.close();


        } catch (Exception e) {
            e.printStackTrace();
        }
        return toTitleCase(model);
    }
    public static String toTitleCase(String givenString) {
        if (givenString == null) return "";
        StringBuilder sb = new StringBuilder();
        for (String word : givenString.toLowerCase(Locale.ROOT).split(" ")) {
            if (word.isEmpty()) continue;
            if (sb.length() > 0) sb.append(' ');
            sb.append(Character.toUpperCase(word.charAt(0))).append(word.substring(1));
        }
        return sb.toString();
    }
    public static boolean isNumeric(String string) {


        if(string == null || string.equals("")) {
            return false;
        }else{
            try {
                Integer.parseInt(string);
                return true;
            } catch (NumberFormatException e) {
                return false;

            }}
    }
    public void saveLastNetworkScan(ArrayList<Device> devices){
        ArrayList<String> devs = new ArrayList<>();
        for (Device d : devices){
            devs.add(d.toJSON());
        }
        putListString("last_network_scan",devs);
    }
    public ArrayList<Device> getLastNetworkScan(){
        ArrayList<Device> devices = new ArrayList<>();
        ArrayList<String> devs = getListString("last_network_scan");
        for (String d : devs){
            Device device = new Device();
            device.restoreFromJSON(d);
            devices.add(device);
        }
        return devices;
    }
    public ArrayList<String> getLatestIps(){
        ArrayList<Device> devices = getLastNetworkScan();
        ArrayList<String> ips = new ArrayList<>();
        for (Device d : devices){
            ips.add(d.getIp());}
        return ips;
    }

    public String getLocalIpaddress(){
        WifiManager wm = (WifiManager) context.getSystemService(Context.WIFI_SERVICE);
        return Formatter.formatIpAddress(wm.getConnectionInfo().getIpAddress());
    }
    public boolean isHideEnabled(){
        return getBoolean("hide");
    }
    public boolean isStoreEnabled(){
        return preferences.getBoolean("save_aps", true);
    }
    public boolean isBannerScanEnabled(){
        return preferences.getBoolean("autoBanner", true);
    }

    public boolean isPixieIfaceDown(){
        return preferences.getBoolean("pixie_iface_down", true);
    }

    public boolean isInternalDeauthEnabled(){
        return preferences.getBoolean("internal_deauth", false);
    }

    public String wpsIfaceDownFlag(){
        return isPixieIfaceDown() ? " --iface-down" : "";
    }

    public void wpsDisableWifiIfEnabled(){
        if (isRootless()) return;
        if (isPixieIfaceDown()) customCommand("svc wifi disable");
    }

    public static boolean contains(ArrayList<String> list, String item){
        for (String s : list){if (s.contains(item)){return true;}}
        return false;
    }

    public static String generateString() {return UUID.randomUUID().toString().replace("-", "");}
    public void checkPermission(Activity activity) {
        if (Build.VERSION.SDK_INT > Build.VERSION_CODES.Q) return;
        if (context.checkSelfPermission(WRITE_EXTERNAL_STORAGE) != PackageManager.PERMISSION_GRANTED) {
            ActivityCompat.requestPermissions(
                    activity,
                    new String[]{WRITE_EXTERNAL_STORAGE},
                    123
            );
        }
    }

    public boolean hasLocationPermission() {
        try {
            return context.checkSelfPermission(android.Manifest.permission.ACCESS_FINE_LOCATION)
                    == PackageManager.PERMISSION_GRANTED;
        } catch (Exception e) {
            return false;
        }
    }

    public void requestLocationPermission(Activity activity) {
        if (activity == null) return;
        try {
            ArrayList<String> wanted = new ArrayList<>();
            if (!hasLocationPermission()) {
                wanted.add(android.Manifest.permission.ACCESS_FINE_LOCATION);
                wanted.add(android.Manifest.permission.ACCESS_COARSE_LOCATION);
            }
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU
                    && context.checkSelfPermission(android.Manifest.permission.NEARBY_WIFI_DEVICES)
                    != PackageManager.PERMISSION_GRANTED) {
                wanted.add(android.Manifest.permission.NEARBY_WIFI_DEVICES);
            }
            if (wanted.isEmpty()) return;
            ActivityCompat.requestPermissions(activity, wanted.toArray(new String[0]), 124);
        } catch (Exception ignored) {
        }
    }

    public void requestAllFilesAccess(Activity activity) {
        try {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
                if (!hasAllFilesAccess()) {
                    Intent i = new Intent(
                            android.provider.Settings.ACTION_MANAGE_APP_ALL_FILES_ACCESS_PERMISSION,
                            Uri.parse("package:" + context.getPackageName()));
                    i.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
                    activity.startActivity(i);
                }
            } else {
                checkPermission(activity);
            }
        } catch (Exception e) {
            try { checkPermission(activity); } catch (Exception ignored) {}
        }
    }
    public void openlink(String url) {
        Intent browserIntent = new Intent(Intent.ACTION_VIEW, Uri.parse(url));
        context.startActivity(browserIntent);
    }
    public ArrayList<Site> getSites(){
        ArrayList<Site> sites = new ArrayList<>();
        ArrayList<String> ss = getListString("sites");
        for (String s : ss){
            sites.add(Site.parseItem(s));
        }
        return sites;
    }
    public void changeSiteByPosition(Site site,int pos){
        ArrayList<String> ss = getListString("sites");
        if (ss.size()>pos ){
        ss.remove(pos);
        ss.add(pos,site.getJSON());
        putListString("sites",ss);}
    }
    public void deleteSiteByPosition(int pos){
        ArrayList<String> ss = getListString("sites");
        ss.remove(pos);

        putListString("sites",ss);
    }
    public int getRandomNumber(int min, int max) {
        return (int) ((Math.random() * (max - min)) + min);
    }
    public int addSite(Site site){
        ArrayList<String> ss = getListString("sites");
        ss.add(site.getJSON());
        putListString("sites",ss);
        return ss.indexOf(site.getJSON());
    }
    public String getDeviceId(){
        if (getString("device_id").length() >1){
            return getString("device_id");
        }else{
            String id = Build.HARDWARE+Build.MODEL+getRandomNumber(100,9999);
            id = id.replace(" ","");
            putString("device_id",id);
            return id;
        }
    }

    public void putRouters(ArrayList<String> routers){if (routers.size() > 0){ putListString("routers",routers);}}

    public ArrayList<String> getRouters(){
        return getListString("routers");
    }

    public void disableMagiskNotification() {

                if (contains(customCommand("/data/data/com.zalexdev.stryker/files/sqlite3 "
                        + "/data/adb/magisk.db"
                        + " \"UPDATE policies SET logging='0',notification='0' WHERE package_name='"
                        + "com.zalexdev.stryker"
                        + "';\""), "no such"))
                {customCommand("/data/data/com.zalexdev.stryker/files/sqlite3 "
                                        + "/data/adb/magisk.db"
                                        + " \"UPDATE policies SET logging='0',notification='0' WHERE uid='"
                                        + android.os.Process.myUid()
                                        + "';\"");}
    }


    public ArrayList<String> getInterfacesList(){
        ArrayList<String> result = new ArrayList<>();
        for (String[] p : monitorManager.listInterfaces()){
            result.add(p[0]);
        }

        ArrayList<String> latest = new ArrayList<>();
        for (String s : result){
            if (s.contains("wlan")){
                latest.add(s);
            }
        }
        putListString("interfaces",latest);
        return result;
    }

    public ArrayList<String> rootlessPrepWifi(String iface) {
        String cmd =
            "rfkill unblock all 2>/dev/null || for f in /sys/class/rfkill/*/state; do echo 1 > \"$f\" 2>/dev/null; done; "
          + "pkill wpa_supplicant 2>/dev/null; "
          + "for i in $(iw dev 2>/dev/null | awk '/Interface/{print $2}'); do case \"$i\" in *mon) [ \"$i\" = " + Apt.shellQuote(iface) + " ] || iw dev \"$i\" del 2>/dev/null;; esac; done; "
          + "ip link set " + Apt.shellQuote(iface) + " down 2>/dev/null; "
          + "iw dev " + Apt.shellQuote(iface) + " set type managed 2>/dev/null; "
          + "ip link set " + Apt.shellQuote(iface) + " up 2>&1";
        return customChrootCommand(cmd);
    }

    public String getHSInterface(){
        return monitorManager.getHSInterface();
    }
    public String getWPSInterface(){
        return getString("wlan_wps");
    }

    public void setWifiInterface(String iface){
        if (iface == null || iface.isEmpty()) return;
        String previous = getString("wlan_wifi");
        putString("wlan_wifi", iface);
        for (String key : new String[]{"wlan_scan", "wlan_deauth", "wlan_wps"}){
            String current = getString(key);
            if (current == null || current.isEmpty() || current.equals(previous)){
                putString(key, iface);
            }
        }
    }
    public boolean isMonitorModeEnabled(String wlan){
        return monitorManager.isMonitorModeEnabled(wlan);
    }
    public String getDeauthInterface(){
        return monitorManager.getDeauthInterface();
    }

    public Boolean disableMonitorMode(String wlan){
        return monitorManager.disableMonitorMode(wlan);
    }
    public Boolean enableMonitorMode(String wlan){
        return monitorManager.enableMonitorMode(wlan);
    }
    public Boolean enableMonitorMode(String wlan, String channel){
        return monitorManager.enableMonitorMode(wlan,channel);
    }

    public ArrayList<Credentials> getCredentials(){
        ArrayList<String> creds = getListString("creds");
        ArrayList<Credentials> credentialsList = new ArrayList<>();
        for (String cred : creds){
            credentialsList.add(Credentials.fromJson(cred));
        }
        return credentialsList;
    }

    public void addCredentials(Credentials credentials){
        ArrayList<String> credsList = getListString("creds");
        credsList.add(credentials.toJson());
        putListString("creds",credsList);
    }

    public void clearCredentials(){
        putListString("creds",new ArrayList<>());
    }

    public void removeCredentials(int position){
        ArrayList<String> credsList = getListString("creds");
        credsList.remove(position);
        putListString("creds",credsList);
    }

    /** In-memory-only preferences used when encrypted storage is
     *  unavailable, so secrets are never written in plaintext. */
    private static final class EphemeralPreferences implements SharedPreferences {
        private final HashMap<String, Object> values = new HashMap<>();

        @Override public synchronized java.util.Map<String, ?> getAll() {
            return new HashMap<>(values);
        }
        @Override public synchronized String getString(String key, String def) {
            Object v = values.get(key);
            return v instanceof String ? (String) v : def;
        }
        @Override @SuppressWarnings("unchecked")
        public synchronized java.util.Set<String> getStringSet(String key,
                java.util.Set<String> def) {
            Object v = values.get(key);
            return v instanceof java.util.Set ? (java.util.Set<String>) v : def;
        }
        @Override public synchronized int getInt(String key, int def) {
            Object v = values.get(key);
            return v instanceof Integer ? (Integer) v : def;
        }
        @Override public synchronized long getLong(String key, long def) {
            Object v = values.get(key);
            return v instanceof Long ? (Long) v : def;
        }
        @Override public synchronized float getFloat(String key, float def) {
            Object v = values.get(key);
            return v instanceof Float ? (Float) v : def;
        }
        @Override public synchronized boolean getBoolean(String key, boolean def) {
            Object v = values.get(key);
            return v instanceof Boolean ? (Boolean) v : def;
        }
        @Override public synchronized boolean contains(String key) {
            return values.containsKey(key);
        }
        @Override public Editor edit() { return new EphemeralEditor(); }
        @Override public void registerOnSharedPreferenceChangeListener(
                OnSharedPreferenceChangeListener listener) { }
        @Override public void unregisterOnSharedPreferenceChangeListener(
                OnSharedPreferenceChangeListener listener) { }

        private final class EphemeralEditor implements Editor {
            private final HashMap<String, Object> pending = new HashMap<>();
            private boolean clear;
            @Override public Editor putString(String k, String v) { pending.put(k, v); return this; }
            @Override public Editor putStringSet(String k, java.util.Set<String> v) { pending.put(k, v); return this; }
            @Override public Editor putInt(String k, int v) { pending.put(k, v); return this; }
            @Override public Editor putLong(String k, long v) { pending.put(k, v); return this; }
            @Override public Editor putFloat(String k, float v) { pending.put(k, v); return this; }
            @Override public Editor putBoolean(String k, boolean v) { pending.put(k, v); return this; }
            @Override public Editor remove(String k) { pending.put(k, null); return this; }
            @Override public Editor clear() { clear = true; return this; }
            @Override public boolean commit() { apply(); return true; }
            @Override public void apply() {
                synchronized (EphemeralPreferences.this) {
                    if (clear) values.clear();
                    for (java.util.Map.Entry<String, Object> e : pending.entrySet()) {
                        if (e.getValue() == null) values.remove(e.getKey());
                        else values.put(e.getKey(), e.getValue());
                    }
                }
            }
        }
    }

}
