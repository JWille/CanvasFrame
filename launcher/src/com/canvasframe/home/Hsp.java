package com.canvasframe.home;

/**
 * Command-line helper that talks to Hisense's HSP service ("vt_hs_av_service") to read or set the panel backlight.
 * It runs in ADB's shell, not in the app: SELinux lets the shell reach the service but blocks ordinary apps.
 * Backlight starts it over its ADB connection:
 *
 *   BOOTCLASSPATH=$BOOTCLASSPATH:/system/framework/com.hsp.rod.jar CLASSPATH=<this APK> \
 *       app_process /system/bin com.canvasframe.home.Hsp get | set <0-100> | light | pic [<mode>] | pq get <Name>... | pq set <Name> <n> | pq apply <Name>=<n>...
 *
 * pic: the picture mode of the input on screen (GetItem/SetItem "pic_mode"; per input, like the backlight). SDR numbers
 * on this US model, from TV Settings' ModeEntryProvider: 0 Vivid, 1 Standard, 2 Energy Saving, 3 Theater Day, 4 PC/Game,
 * 5 Sports, 6 Theater Night, 7 Filmmaker Mode (HDR / Dolby Vision signals use their own titles for the same numbers).
 *
 * pq: VideoManager's picture calls (TV Settings' com.hsp.autogen...video.VideoManager): get<Name> answers an int, set<Name>
 * takes one; names like isHDR are called as they are. Value meanings are in DashboardService.PQ (mapped live, 2026-11-28).
 *
 * Prints "OK <backlight>" (light: "OK <light sensor reading>") or "ERR <reason>". Hisense's library is used by reflection, so the app builds without it.
 * Only java.* classes here: no Android context exists in that process.
 */
public final class Hsp {
    private Hsp() { }

    private static Class<?> rod, pool, arch;

    private static Object archive() throws Exception {
        Object a = pool.getMethod("getArchive").invoke(pool.getMethod("getInstance").invoke(null));
        arch.getMethod("renew").invoke(a);
        return a;
    }

    /** Rod.callWithArchive(3, name, in, out, 2000) with an optional JSON string in; returns the answer as a string. */
    private static String call(String name, String json) throws Exception {
        Object in = archive(), out = archive();
        if (json != null) arch.getMethod("put", String.class).invoke(in, json);
        int rc = (Integer) rod.getMethod("callWithArchive", int.class, String.class, arch, arch, int.class)
                .invoke(null, 3, name, in, out, 2000);
        if (rc != 0) throw new IllegalStateException(name + " returned " + rc);
        return name.startsWith("Get") ? (String) arch.getMethod("getString").invoke(out)
                : String.valueOf(arch.getMethod("getInt").invoke(out));
    }

    /** A VideoManager-style call: in = one int (when put), out = one int. Archives go back to the pool afterwards. */
    private static int intCall(String name, int value, boolean put) throws Exception {
        Object in = archive(), out = archive();
        try {
            if (put) arch.getMethod("put", int.class).invoke(in, value);
            int rc = (Integer) rod.getMethod("callWithArchive", int.class, String.class, arch, arch, int.class)
                    .invoke(null, 3, name + ".vt_hs_av_service", in, out, 2000);
            if (rc != 0) throw new IllegalStateException(name + " returned " + rc);
            return (Integer) arch.getMethod("getInt").invoke(out);
        } finally {
            Object p = pool.getMethod("getInstance").invoke(null);
            for (Object a : new Object[]{in, out}) {
                try { arch.getMethod("release").invoke(a); pool.getMethod("releaseArchive", arch).invoke(p, a); } catch (Exception ignored) { }
            }
        }
    }

    private static int readBacklight() throws Exception {
        String s = call("GetItem.vt_hs_av_service", "{\"get_value\":\"backlight\"}");   // {"backlight":50}
        java.util.regex.Matcher m = java.util.regex.Pattern.compile("\"backlight\"\\s*:\\s*(\\d+)").matcher(s == null ? "" : s);
        if (!m.find()) throw new IllegalStateException("unexpected answer " + s);
        return Integer.parseInt(m.group(1));
    }

    public static void main(String[] args) {
        try {
            rod = Class.forName("com.hsp.rod.Rod");
            pool = Class.forName("com.hsp.rod.ArchivePool");
            arch = Class.forName("com.hsp.rod.Archive");
            Class<?> listener = Class.forName("com.hsp.rod.IRodListener");
            // What art mode does first: registers the call natives, declares the calls, then connects.
            rod.getMethod("commonInterface", String.class, String.class, int.class, int.class, Class.forName("com.hsp.rod.HSPBuffer"))
                    .invoke(null, "hsp.opt.v1", "", 0, 0, null);
            // pq: the picture calls of Hisense's VideoManager (get<Name> -> int, set<Name>(int)); names checked by DashboardService.
            boolean pq = args.length >= 2 && args[0].equals("pq");
            java.util.List<String> subs = new java.util.ArrayList<>(java.util.Arrays.asList(
                    "GetItem.vt_hs_av_service", "SetItem.vt_hs_av_service", "getLightSensorValue.vt_hs_av_service"));
            boolean apply = pq && args[1].equals("apply");
            if (apply) for (int i = 2; i < args.length; i++) {
                String n = args[i].split("=")[0];
                if (!n.matches("[A-Za-z0-9]{2,40}")) continue;
                subs.add("get" + n + ".vt_hs_av_service");
                subs.add("set" + n + ".vt_hs_av_service");
            }
            else if (pq) for (int i = 2; i < args.length; i++) {
                if (!args[i].matches("[A-Za-z0-9]{2,40}")) continue;
                subs.add((args[i].startsWith("is") ? "" : "get") + args[i] + ".vt_hs_av_service");
                if (args[1].equals("set") && i == 2) subs.add("set" + args[i] + ".vt_hs_av_service");
            }
            rod.getMethod("subscribe", String[].class).invoke(null, (Object) subs.toArray(new String[0]));
            int rc = (Integer) rod.getMethod("run", String.class, listener).invoke(null, "canvasframe", listener.getConstructor().newInstance());
            if (rc != 0) throw new IllegalStateException("run returned " + rc);
            Thread.sleep(300);
            if (pq) {
                // "pq get A B C" -> "OK A=1 B=2 C=3"; "pq set A 5" -> sets A, then "OK A=<read back>". Keep lists short
                // (subscribing ~100 calls at once hangs the connection; 20 is fine).
                StringBuilder sb = new StringBuilder("OK");
                if (apply) for (int i = 2; i < args.length; i++) {
                    // "pq apply A=1 B=2": in order, sets each value that differs; prints what each reads afterwards.
                    String[] kv = args[i].split("=");
                    if (kv.length != 2 || !kv[0].matches("[A-Za-z0-9]{2,40}")) continue;
                    try {
                        int want = Integer.parseInt(kv[1]), cur = intCall("get" + kv[0], 0, false);
                        if (cur != want) { intCall("set" + kv[0], want, true); cur = intCall("get" + kv[0], 0, false); }
                        sb.append(' ').append(kv[0]).append('=').append(cur);
                    } catch (Exception e) { sb.append(' ').append(kv[0]).append("=x"); }
                }
                else if (args[1].equals("set") && args.length >= 4) {
                    intCall("set" + args[2], Integer.parseInt(args[3]), true);
                    sb.append(' ').append(args[2]).append('=').append(intCall("get" + args[2], 0, false));
                } else for (int i = 2; i < args.length; i++) {
                    if (!args[i].matches("[A-Za-z0-9]{2,40}")) continue;
                    try { sb.append(' ').append(args[i]).append('=').append(intCall((args[i].startsWith("is") ? "" : "get") + args[i], 0, false)); }
                    catch (Exception e) { sb.append(' ').append(args[i]).append("=x"); }
                }
                System.out.println(sb);
                System.out.flush();
                System.exit(0);
            }
            if (args.length >= 1 && args[0].equals("env")) {
                // For the shared site: "OK <backlight> <light sensor>".
                System.out.println("OK " + readBacklight() + " " + call("getLightSensorValue.vt_hs_av_service", null));
                System.out.flush();
                System.exit(0);
            }
            if (args.length >= 1 && args[0].equals("light")) {
                // The ambient light sensor art mode polls (about once a second) to dim itself.
                System.out.println("OK " + call("getLightSensorValue.vt_hs_av_service", null));
                System.out.flush();
                System.exit(0);
            }
            if (args.length >= 1 && args[0].equals("pic")) {
                if (args.length >= 2) {
                    int v = Math.max(0, Math.min(20, Integer.parseInt(args[1])));
                    call("SetItem.vt_hs_av_service", "{\"pic_mode\":" + v + "}");
                }
                String s = call("GetItem.vt_hs_av_service", "{\"get_value\":\"pic_mode\"}");   // {"pic_mode":3}
                java.util.regex.Matcher m = java.util.regex.Pattern.compile("\"pic_mode\"\\s*:\\s*(\\d+)").matcher(s == null ? "" : s);
                if (!m.find()) throw new IllegalStateException("unexpected answer " + s);
                System.out.println("OK " + m.group(1));
                System.out.flush();
                System.exit(0);
            }
            if (args.length >= 2 && args[0].equals("set")) {
                int v = Math.max(0, Math.min(100, Integer.parseInt(args[1])));
                call("SetItem.vt_hs_av_service", "{\"backlight\":" + v + "}");
            } else if (args.length < 1 || !args[0].equals("get")) {
                throw new IllegalArgumentException("usage: get | set <0-100> | light | env | pic [<mode>]");
            }
            System.out.println("OK " + readBacklight());
            System.out.flush();
            System.exit(0);
        } catch (Throwable t) {
            Throwable e = t instanceof java.lang.reflect.InvocationTargetException && t.getCause() != null ? t.getCause() : t;
            System.out.println("ERR " + e);
            System.out.flush();
            System.exit(1);
        }
    }
}
