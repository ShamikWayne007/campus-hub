package com.shamik.campushub;

import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.app.job.JobInfo;
import android.app.job.JobParameters;
import android.app.job.JobScheduler;
import android.app.job.JobService;
import android.content.ComponentName;
import android.content.Context;
import android.content.Intent;
import android.content.SharedPreferences;
import android.os.Build;
import android.text.TextUtils;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.ByteArrayOutputStream;
import java.io.InputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.net.URLEncoder;
import java.security.MessageDigest;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;

/**
 * Runs about every 30 minutes, even when the app is closed. It asks the Google Apps Script
 * project for placement mail and the timetable, and shows a notification when something new
 * arrives. It only reads; nothing is sent anywhere except these read requests.
 */
public class UpdateJob extends JobService {

    static final String API =
            "https://script.google.com/macros/s/AKfycbyGsf-U65UAVsrBwZEqJz_n3JqqulduFelRZqxacNC2xLRwSNRc5IdEhDqt0bTTXocrSA/exec";
    static final int JOB_ID = 4201;
    static final String CHANNEL = "updates";

    static void schedule(Context c) {
        JobScheduler js = (JobScheduler) c.getSystemService(Context.JOB_SCHEDULER_SERVICE);
        if (js == null) return;
        for (JobInfo j : js.getAllPendingJobs()) if (j.getId() == JOB_ID) return;
        JobInfo info = new JobInfo.Builder(JOB_ID, new ComponentName(c, UpdateJob.class))
                .setRequiredNetworkType(JobInfo.NETWORK_TYPE_ANY)
                .setPeriodic(30 * 60 * 1000L)
                .setPersisted(true)
                .build();
        try {
            js.schedule(info);
        } catch (Exception ignored) {
        }
    }

    @Override
    public boolean onStartJob(final JobParameters params) {
        new Thread(() -> {
            try {
                check(getApplicationContext());
            } catch (Exception ignored) {
            }
            jobFinished(params, false);
        }).start();
        return true;
    }

    @Override
    public boolean onStopJob(JobParameters params) {
        return true;
    }

    static void check(Context c) throws Exception {
        SharedPreferences sp = c.getSharedPreferences("updates", Context.MODE_PRIVATE);
        boolean first = !sp.getBoolean("init", false);

        // Placement mail: the script returns full details only for mail we haven't seen.
        Set<String> known = new HashSet<>(sp.getStringSet("mail", new HashSet<String>()));
        JSONObject pm = new JSONObject();
        pm.put("known", new JSONArray(known));
        JSONObject r = new JSONObject(get("mail", pm));
        if (!r.has("error")) {
            List<String> fresh = new ArrayList<>();
            JSONArray items = r.optJSONArray("items");
            if (items != null) {
                for (int i = 0; i < items.length(); i++) {
                    JSONObject m = items.getJSONObject(i);
                    fresh.add(m.optString("subject", "New mail"));
                }
            }
            Set<String> now = new HashSet<>();
            JSONArray ids = r.optJSONArray("ids");
            if (ids != null) for (int i = 0; i < ids.length(); i++) now.add(ids.getString(i));
            sp.edit().putStringSet("mail", now).apply();
            if (!first && !fresh.isEmpty()) {
                String title = fresh.size() == 1 ? "New placement mail" : fresh.size() + " new placement mails";
                notify(c, 1, title, TextUtils.join("\n", fresh));
            }
        }

        // Timetable: compare the class data itself, so the hourly regeneration alone doesn't notify.
        JSONObject ps = new JSONObject();
        ps.put("kind", "sched");
        ps.put("modified", "");
        JSONObject s = new JSONObject(get("file", ps));
        JSONObject feed = s.optJSONObject("json");
        if (feed != null) {
            JSONObject dates = feed.optJSONObject("dates");
            String h = sha(dates == null ? "" : dates.toString());
            String old = sp.getString("sched", null);
            sp.edit().putString("sched", h).apply();
            if (!first && old != null && !old.equals(h)) {
                notify(c, 2, "Timetable updated", "The timetable or its remarks changed. Tap to see your classes.");
            }
        }

        sp.edit().putBoolean("init", true).apply();
    }

    static String get(String action, JSONObject payload) throws Exception {
        URL u = new URL(API + "?action=" + action + "&p=" + URLEncoder.encode(payload.toString(), "UTF-8"));
        HttpURLConnection con = (HttpURLConnection) u.openConnection();
        con.setConnectTimeout(20000);
        con.setReadTimeout(90000);
        con.setInstanceFollowRedirects(true);
        try (InputStream in = con.getInputStream()) {
            ByteArrayOutputStream out = new ByteArrayOutputStream();
            byte[] buf = new byte[8192];
            int n;
            while ((n = in.read(buf)) > 0) out.write(buf, 0, n);
            return out.toString("UTF-8");
        } finally {
            con.disconnect();
        }
    }

    static String sha(String s) throws Exception {
        byte[] d = MessageDigest.getInstance("SHA-256").digest(s.getBytes("UTF-8"));
        StringBuilder b = new StringBuilder();
        for (byte x : d) b.append(String.format("%02x", x));
        return b.toString();
    }

    static void notify(Context c, int id, String title, String text) {
        NotificationManager nm = (NotificationManager) c.getSystemService(Context.NOTIFICATION_SERVICE);
        if (nm == null) return;
        if (Build.VERSION.SDK_INT >= 26) {
            nm.createNotificationChannel(new NotificationChannel(CHANNEL, "Campus Hub updates",
                    NotificationManager.IMPORTANCE_DEFAULT));
        }
        Intent open = new Intent(c, MainActivity.class)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_CLEAR_TOP);
        PendingIntent pi = PendingIntent.getActivity(c, id, open,
                PendingIntent.FLAG_IMMUTABLE | PendingIntent.FLAG_UPDATE_CURRENT);
        Notification.Builder b = Build.VERSION.SDK_INT >= 26
                ? new Notification.Builder(c, CHANNEL)
                : new Notification.Builder(c);
        String firstLine = text.contains("\n") ? text.substring(0, text.indexOf('\n')) : text;
        b.setSmallIcon(R.drawable.ic_notify)
                .setContentTitle(title)
                .setContentText(firstLine)
                .setStyle(new Notification.BigTextStyle().bigText(text))
                .setContentIntent(pi)
                .setAutoCancel(true);
        try {
            nm.notify(id, b.build());
        } catch (SecurityException ignored) {
        }
    }
}
