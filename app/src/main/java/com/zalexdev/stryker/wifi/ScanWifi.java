package com.zalexdev.stryker.wifi;

import static android.content.ContentValues.TAG;

import android.annotation.SuppressLint;
import android.os.AsyncTask;

import com.zalexdev.stryker.custom.WiFINetwork;
import com.zalexdev.stryker.engine.Apt;
import com.zalexdev.stryker.utils.Core;

import java.io.BufferedReader;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.io.OutputStream;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

public class ScanWifi extends AsyncTask<Void, String, ArrayList<WiFINetwork>> {
    public String exec = Core.EXECUTE;
    public String wlan;
    public int count = 0;
    public int count2 = 0;
    public Core core;

    public ScanWifi(String whatwlan, Core c) {
        core = c;
        wlan = whatwlan;
    }

    @Override
    protected void onPreExecute() {
        super.onPreExecute();
        count = 0;
        count2 = 0;
    }

    @SuppressLint("WrongThread")
    @Override
    protected ArrayList<WiFINetwork> doInBackground(Void... command) {
        String line;
        ArrayList<WiFINetwork> result = new ArrayList<>();
        if (core.isRootless()) {
            ArrayList<String> out = core.customChrootCommand("iw dev " + Apt.shellQuote(wlan) + " scan 2>&1");
            result = parsewifi(out);
            if (result.isEmpty()) {
                result = parseWifiLenient(out);
            }
            onPostExecute(result);
            return result;
        }
        try {
            Process process = core.generateSuProcess();
            OutputStream stdin = process.getOutputStream();
            InputStream stderr = process.getErrorStream();
            InputStream stdout = process.getInputStream();
            stdin.write((exec + Apt.shellQuote("iw dev " + Apt.shellQuote(wlan) + " scan") + "&&echo SCANFINISHED" + '\n').getBytes());
            stdin.flush();
            stdin.close();
            ArrayList<String> out2 = new ArrayList<>();
            ArrayList<String> outerror = new ArrayList<>();
            BufferedReader br = new BufferedReader(new InputStreamReader(stdout));
            while ((line = br.readLine()) != null) {
                out2.add(line);
                if (line.contains("SCANFINISHED")) {
                    result = parsewifi(out2);
                    onPostExecute(result);
                }
            }
            br.close();
            br = new BufferedReader(new InputStreamReader(stderr));
            while ((line = br.readLine()) != null) {
                outerror.add(line);
            }
            
            
            br.close();
            process.waitFor();
            process.destroy();
        } catch (IOException | InterruptedException e) {
        }
        return result;
    }

    @Override
    protected void onPostExecute(ArrayList<WiFINetwork> result) {
        super.onPostExecute(result);

    }

    @Override
    protected void onProgressUpdate(String... values) {
        super.onProgressUpdate(values);

    }

    // Per-BSS block parser: a network is emitted when the next BSS block
    // starts (or at EOF), fields are matched by line prefix, and WPS/model
    // lines belong to the block they appear in. The old substring/count
    // machine let an attacker SSID like "signal: 99" hijack a branch,
    // dropped APs missing a channel line, and attributed WPS/model flags
    // to the previous network.
    public ArrayList<WiFINetwork> parsewifi(ArrayList<String> output) {
        return parseWifiLenient(output);
    }

    // iw prints non-printable SSID bytes as \xHH. Decode the byte
    // sequence and interpret it as UTF-8; malformed escapes are left
    // untouched so callers can reject them.
    static String decodeSsidEscapes(String name) {
        if (name == null || !name.contains("\\x")) return name;
        ByteArrayOutputStream bytes = new ByteArrayOutputStream();
        int i = 0;
        while (i < name.length()) {
            if (name.startsWith("\\x", i) && i + 3 < name.length()
                    && Character.digit(name.charAt(i + 2), 16) >= 0
                    && Character.digit(name.charAt(i + 3), 16) >= 0) {
                bytes.write(Integer.parseInt(name.substring(i + 2, i + 4), 16));
                i += 4;
            } else {
                int cp = name.codePointAt(i);
                byte[] encoded = new String(Character.toChars(cp))
                        .getBytes(StandardCharsets.UTF_8);
                bytes.write(encoded, 0, encoded.length);
                i += Character.charCount(cp);
            }
        }
        return new String(bytes.toByteArray(), StandardCharsets.UTF_8);
    }

    public ArrayList<WiFINetwork> parseWifiLenient(ArrayList<String> output) {
        ArrayList<WiFINetwork> networks = new ArrayList<>();
        WiFINetwork cur = null;
        ArrayList<String> info = new ArrayList<>();
        for (String raw : output) {
            if (raw == null) continue;
            String t = raw.trim();
            if (t.startsWith("* ")) t = t.substring(2).trim();
            Matcher bssMac = t.startsWith("BSS ")
                    ? Pattern.compile("((\\w{2}:){5}\\w{2})").matcher(t) : null;
            if (bssMac != null && bssMac.find()) {
                if (cur != null && cur.getMac() != null && !cur.getMac().isEmpty()) {
                    cur.setInfo(info);
                    networks.add(cur);
                }
                cur = new WiFINetwork();
                info = new ArrayList<>();
                info.add(raw);
                cur.setMac(bssMac.group());
                String vendor = core.getVendorByMacFromDB(bssMac.group());
                cur.setVendor(vendor == null || vendor.isEmpty() ? "Unknown" : vendor);
                cur.setSsid("Hidden network");
            } else if (cur != null) {
                info.add(raw);
                if (t.startsWith("SSID:")) {
                    String name = t.substring(5);
                    if (name.startsWith(" ")) name = name.substring(1);
                    if (!name.trim().isEmpty()) {
                        name = decodeSsidEscapes(name);
                        cur.setSsid(name.contains("\\x") ? "Unsupported name" : name);
                    }
                } else if (t.startsWith("signal:")) {
                    Matcher m = Pattern.compile("\\d+").matcher(t.replace("signal:", "").replace("dBm", ""));
                    if (m.find()) { try { cur.setPower(Integer.parseInt(m.group())); } catch (Exception ignored) {} }
                } else if (t.startsWith("freq:")) {
                    Matcher m = Pattern.compile("\\d+").matcher(t.substring(5));
                    if (m.find()) {
                        try { cur.setIs5hhz(Integer.parseInt(m.group()) > 4000); }
                        catch (Exception ignored) {}
                    }
                } else if (t.startsWith("WPS:") && t.contains("Version")) {
                    cur.setWps(true);
                } else if (t.startsWith("AP setup locked:") && t.contains("0x01")) {
                    cur.setBlocked(true);
                } else if (t.startsWith("Device name:")) {
                    cur.setName(t.substring("Device name:".length()).trim());
                } else if (t.startsWith("primary channel:")) {
                    cur.setIs5hhz(true);
                    Matcher m = Pattern.compile("\\d+").matcher(t.replace("primary channel:", ""));
                    if (m.find()) { try { cur.setChannel(Integer.parseInt(m.group())); } catch (Exception ignored) {} }
                } else if (t.startsWith("DS Parameter set: channel")) {
                    Matcher m = Pattern.compile("\\d+").matcher(t.replace("DS Parameter set: channel", ""));
                    if (m.find()) { try { cur.setChannel(Integer.parseInt(m.group())); } catch (Exception ignored) {} }
                } else if (t.startsWith("Model:")) {
                    String model = t.substring("Model:".length()).trim();
                    cur.setModel(model);
                    cur.setVulnerable(core.checkModel(model));
                    cur.setVulnVerified(core.isPixieVerified(model));
                }
            }
        }
        if (cur != null && cur.getMac() != null && !cur.getMac().isEmpty()) {
            cur.setInfo(info);
            networks.add(cur);
        }
        return networks;
    }

}
