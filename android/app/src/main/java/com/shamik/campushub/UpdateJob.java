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
import android.graphics.Color;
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
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Runs about every 15 minutes, even when the app is closed. It asks the Google Apps Script
 * project for placement mail and the timetable, and shows a notification when something new
 * arrives. It only reads; nothing is sent anywhere except these read requests.
 */
public class UpdateJob extends JobService {

    static final String API =
            "https://script.google.com/macros/s/AKfycbyGsf-U65UAVsrBwZEqJz_n3JqqulduFelRZqxacNC2xLRwSNRc5IdEhDqt0bTTXocrSA/exec";
    static final int JOB_ID = 4201;
    static final long EVERY = 15 * 60 * 1000L;
    static final String CH_PLACE = "placement";
    static final String CH_TT = "timetable";
    static final String GROUP = "campus_hub_placement";
    static final int ACCENT = Color.parseColor("#FF2D55");

    static void schedule(Context c) {
        JobScheduler js = (JobScheduler) c.getSystemService(Context.JOB_SCHEDULER_SERVICE);
        if (js == null) return;
        for (JobInfo j : js.getAllPendingJobs()) {
            if (j.getId() == JOB_ID && j.getIntervalMillis() == EVERY) return;
        }
        JobInfo info = new JobInfo.Builder(JOB_ID, new ComponentName(c, UpdateJob.class))
                .setRequiredNetworkType(JobInfo.NETWORK_TYPE_ANY)
                .setPeriodic(EVERY)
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

        // Placement mail: the script returns full details only for mail we haven't seen yet.
        Set<String> known = new HashSet<>(sp.getStringSet("mail", new HashSet<String>()));
        JSONObject pm = new JSONObject();
        pm.put("known", new JSONArray(known));
        JSONObject r = new JSONObject(get("mail", pm));
        if (!r.has("error")) {
            JSONArray items = r.optJSONArray("items");
            Set<String> now = new HashSet<>();
            JSONArray ids = r.optJSONArray("ids");
            if (ids != null) for (int i = 0; i < ids.length(); i++) now.add(ids.getString(i));
            sp.edit().putStringSet("mail", now).apply();
            if (!first && items != null && items.length() > 0) {
                List<String> titles = new ArrayList<>();
                int shown = 0;
                for (int i = 0; i < items.length() && shown < 6; i++) {
                    JSONObject m = items.getJSONObject(i);
                    String id = m.optString("id", String.valueOf(i));
                    if (known.contains(id)) continue;
                    String subj = m.optString("subject", "");
                    String body = ownText(m.optString("body", ""));
                    String title = company(subj);
                    String ppt = pptLine(body);
                    if (ppt != null) {
                        pptNotice(c, id, title, ppt);
                    } else if (isReply(subj)) {
                        continue;                    // plain replies don't notify
                    } else {
                        titles.add(title);
                        placementNotice(c, id, title, details(body), m.optString("email", ""));
                    }
                    shown++;
                }
                if (titles.size() > 1) summaryNotice(c, titles);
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
                Notification.Builder b = builder(c, CH_TT, "Schedule")
                        .setContentTitle("Timetable updated")
                        .setContentText("Classes or remarks changed. Tap to see your week.");
                notifySafe(c, 2, b);
            }
        }

        sp.edit().putBoolean("init", true).apply();
    }

    static boolean isReply(String subject) {
        return Pattern.compile("^\\s*((re|fwd?|fw)\\s*:\\s*)+", Pattern.CASE_INSENSITIVE).matcher(subject).find();
    }

    /** The sender's own words, without the quoted earlier mail. */
    static String ownText(String body) {
        Matcher m = Pattern.compile("\n[^\n]{0,20}On [^\n]{5,120}wrote:|-{3,}\\s*Forwarded message").matcher(body);
        return m.find() && m.start() > 0 ? body.substring(0, m.start()) : body;
    }

    static final Pattern PPT = Pattern.compile("(?i)pre[- ]?placement talk|\\bPPT\\b");
    static final Pattern PDATE = Pattern.compile(
            "(?i)(\\d{1,2})(?:st|nd|rd|th)?\\s+(jan|feb|mar|apr|may|jun|jul|aug|sep|oct|nov|dec)[a-z]*,?\\s+(\\d{4})");
    static final Pattern PTIME = Pattern.compile(
            "(?i)\\d{1,2}[:.]\\d{2}\\s*[ap]\\.?\\s?m\\.?(?:\\s*[-–to]+\\s*\\d{1,2}[:.]\\d{2}\\s*[ap]\\.?\\s?m\\.?)?(?:\\s*onwards)?");

    /** "11 Dec 2026 · 6:30 pm - 7:15 pm" for a Pre-Placement Talk mail, else null. */
    static String pptLine(String body) {
        Matcher k = PPT.matcher(body);
        if (!k.find()) return null;
        String seg = body.substring(Math.max(0, k.start() - 200), Math.min(body.length(), k.start() + 800));
        Matcher d = PDATE.matcher(seg), t = PTIME.matcher(seg);
        String date = d.find() ? d.group(1) + " " + d.group(2).substring(0, 1).toUpperCase() + d.group(2).substring(1, 3).toLowerCase() + " " + d.group(3) : null;
        String time = t.find() ? t.group().replaceAll("\\s+", " ").replaceAll("[.,;]+$", "").trim() : null;
        if (date == null && time == null) return null;
        String line = date == null ? time : time == null ? date : date + " · " + time;
        if (Pattern.compile("(?i)updated|reschedul|revised|now commence|postpone|preponed|changed").matcher(body.substring(0, Math.min(body.length(), 700))).find())
            line = "Updated: " + line;
        return line;
    }

    static void pptNotice(Context c, String id, String company, String when) {
        Notification.Builder b = builder(c, CH_PLACE, "Placement")
                .setContentTitle("PPT · " + company)
                .setContentText(when)
                .setSubText("Pre-Placement Talk")
                .setStyle(new Notification.BigTextStyle().setBigContentTitle("PPT · " + company).bigText(when))
                .setWhen(System.currentTimeMillis())
                .setShowWhen(true);
        notifySafe(c, 1000 + (id.hashCode() & 0xffff), b);
    }

    /** "Re: Final Placements | PWC AC" -> "PWC AC". */
    static String company(String subject) {
        String t = subject.replaceAll("(?i)^((re|fw|fwd)\\s*:\\s*)+", "").trim();
        t = t.replaceAll("(?i)^(final|summer|lateral)?\\s*placements?\\s*(opportunit(y|ies))?\\s*[|:\\-–]\\s*", "").trim();
        if (t.isEmpty()) t = subject.trim();
        if (t.isEmpty()) t = "New placement mail";
        return t.length() > 70 ? t.substring(0, 67) + "…" : t;
    }

    static final Pattern KEY = Pattern.compile(
            "(?i)^\\s*(role|designation|profile|position|ctc|compensation|package|stipend|fixed|location|"
                    + "job location|deadline|last date|apply by|registration|eligib|batch|date of)\\w*[^\\n]{0,110}");

    /** Picks the lines a student cares about: role, CTC, location, deadline, eligibility. */
    static String details(String body) {
        List<String> out = new ArrayList<>();
        for (String line : body.split("\\n")) {      // the CTC line comes first, exactly as written
            if (Pattern.compile("(?i)ctc(\\s+(offered|details|offer))?\\s*:").matcher(line).find()) {
                String l = line.trim().replaceAll("\\s+", " ");
                l = l.replaceAll("(?i)^.*?(?=(total\\s+)?ctc(\\s+(offered|details|offer))?\\s*:)", "")
                        .split("(?i)(?=(job\\s+)?location\\s*:|eligibility\\s*:)")[0].trim();
                if (l.length() > 110) l = l.substring(0, 107) + "…";
                if (l.length() > 5) { out.add(l); break; }
            }
        }
        for (String line : body.split("\\n")) {
            Matcher m = KEY.matcher(line);
            if (m.find()) {
                String l = line.trim().replaceAll("\\s+", " ");
                if (l.length() > 110) l = l.substring(0, 107) + "…";
                if (!out.contains(l)) out.add(l);
            }
            if (out.size() >= 5) break;
        }
        if (out.isEmpty()) {
            String b = body.trim().replaceAll("\\s+", " ");
            out.add(b.length() > 220 ? b.substring(0, 217) + "…" : b);
        }
        return TextUtils.join("\n", out);
    }

    static void placementNotice(Context c, String id, String title, String details, String from) {
        String first = details.contains("\n") ? details.substring(0, details.indexOf('\n')) : details;
        Notification.Builder b = builder(c, CH_PLACE, "Placement")
                .setContentTitle(title)
                .setContentText(first)
                .setSubText(from.isEmpty() ? "Placement" : from)
                .setStyle(new Notification.BigTextStyle().setBigContentTitle(title).bigText(details))
                .setGroup(GROUP)
                .setWhen(System.currentTimeMillis())
                .setShowWhen(true);
        notifySafe(c, 1000 + (id.hashCode() & 0xffff), b);
    }

    static void summaryNotice(Context c, List<String> titles) {
        Notification.InboxStyle st = new Notification.InboxStyle()
                .setBigContentTitle(titles.size() + " new placement opportunities");
        for (String t : titles) st.addLine(t);
        Notification.Builder b = builder(c, CH_PLACE, "Placement")
                .setContentTitle(titles.size() + " new placement opportunities")
                .setContentText(TextUtils.join(", ", titles))
                .setStyle(st)
                .setGroup(GROUP)
                .setGroupSummary(true);
        notifySafe(c, 999, b);
    }

    static Notification.Builder builder(Context c, String channel, String tab) {
        NotificationManager nm = (NotificationManager) c.getSystemService(Context.NOTIFICATION_SERVICE);
        if (Build.VERSION.SDK_INT >= 26 && nm != null) {
            NotificationChannel p = new NotificationChannel(CH_PLACE, "Placement opportunities",
                    NotificationManager.IMPORTANCE_HIGH);
            p.setDescription("New mail from the placement team, with company, role and CTC");
            p.enableLights(true);
            p.setLightColor(ACCENT);
            p.enableVibration(true);
            nm.createNotificationChannel(p);
            nm.createNotificationChannel(new NotificationChannel(CH_TT, "Timetable changes",
                    NotificationManager.IMPORTANCE_DEFAULT));
        }
        Intent open = new Intent(c, MainActivity.class)
                .putExtra(MainActivity.EXTRA_TAB, tab)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_SINGLE_TOP);
        PendingIntent pi = PendingIntent.getActivity(c, tab.hashCode(), open,
                PendingIntent.FLAG_IMMUTABLE | PendingIntent.FLAG_UPDATE_CURRENT);
        Notification.Builder b = Build.VERSION.SDK_INT >= 26
                ? new Notification.Builder(c, channel)
                : new Notification.Builder(c);
        b.setSmallIcon(R.drawable.ic_notify)
                .setColor(ACCENT)
                .setContentIntent(pi)
                .setAutoCancel(true)
                .setCategory(Notification.CATEGORY_EMAIL);
        if (Build.VERSION.SDK_INT < 26) {
            b.setPriority(CH_PLACE.equals(channel) ? Notification.PRIORITY_HIGH : Notification.PRIORITY_DEFAULT)
                    .setDefaults(Notification.DEFAULT_ALL);
        }
        return b;
    }

    static void notifySafe(Context c, int id, Notification.Builder b) {
        NotificationManager nm = (NotificationManager) c.getSystemService(Context.NOTIFICATION_SERVICE);
        if (nm == null) return;
        try {
            nm.notify(id, b.build());
        } catch (SecurityException ignored) {
        }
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
}
