package com.doudi.module.util;

import android.content.Context;

import java.io.BufferedReader;
import java.io.File;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Locale;
import java.util.zip.ZipEntry;
import java.util.zip.ZipFile;

/**
 * 离线全国地址库（省 / 市 / 区县）。
 *
 * <p>数据来自 {@code assets/china_places.tsv}，每行 7 列：
 * 名称、省、市、区县、经度、纬度、区划代码，坐标已统一成 GCJ-02（高德/抖音同一坐标系）。
 *
 * <p>为什么要离线：在线地理编码接口（高德 / 百度 / OSM）要么要 key、要么被验证码拦，
 * 真机上还时通时断。把三千多条省市县直接打进包里，搜索和取坐标都在本地完成，
 * 断网也能选地址。
 */
public final class Places {

    private static final String ASSET = "china_places.tsv";
    private static final String ASSET_IN_APK = "assets/" + ASSET;

    /** 空搜索时展示的常用城市。 */
    private static final String[] HOT = {
            "北京市", "上海市", "广州市", "深圳市", "杭州市", "成都市",
            "重庆市", "西安市", "武汉市", "南京市", "天津市", "苏州市",
    };

    public static final class Place {
        public final String name;
        public final String province;
        public final String city;
        public final String district;
        public final double lng;
        public final double lat;
        public final String code;

        Place(String name, String province, String city, String district,
              double lng, double lat, String code) {
            this.name = name;
            this.province = province;
            this.city = city;
            this.district = district;
            this.lng = lng;
            this.lat = lat;
            this.code = code;
        }

        /** 展示用地址：省市区去重拼接（北京市 北京市 东城区 → 北京市东城区）。 */
        public String address() {
            StringBuilder sb = new StringBuilder();
            append(sb, province);
            append(sb, city);
            append(sb, district);
            if (sb.length() == 0) {
                sb.append(name);
            }
            return sb.toString();
        }

        /** 所在省市（用于列表副标题）。 */
        public String region() {
            StringBuilder sb = new StringBuilder();
            append(sb, province);
            append(sb, city);
            if (sb.length() == 0) {
                sb.append(name);
            }
            return sb.toString();
        }

        private static void append(StringBuilder sb, String part) {
            if (part == null || part.isEmpty()) {
                return;
            }
            String cur = sb.toString();
            if (cur.isEmpty()) {
                sb.append(part);
            } else if (!cur.contains(part) && !part.contains(cur)) {
                sb.append(part);
            } else if (part.length() > cur.length()) {
                sb.setLength(0);
                sb.append(part);
            }
        }
    }

    private static volatile List<Place> sAll;

    private Places() {
    }

    /** 全部地点；首次调用时解析资源，之后复用。读不到资源时返回空表。 */
    public static List<Place> all(Context ctx) {
        List<Place> ready = sAll;
        if (ready != null) {
            return ready;
        }
        synchronized (Places.class) {
            if (sAll != null) {
                return sAll;
            }
            List<Place> loaded = new ArrayList<>();
            InputStream in = null;
            try {
                in = open(ctx);
                if (in != null) {
                    BufferedReader reader = new BufferedReader(
                            new InputStreamReader(in, StandardCharsets.UTF_8));
                    try {
                        String line;
                        while ((line = reader.readLine()) != null) {
                            if (line.isEmpty() || line.charAt(0) == '#') {
                                continue;
                            }
                            String[] cols = line.split("\t", -1);
                            if (cols.length < 6) {
                                continue;
                            }
                            try {
                                double lng = Double.parseDouble(cols[4].trim());
                                double lat = Double.parseDouble(cols[5].trim());
                                loaded.add(new Place(
                                        cols[0].trim(), cols[1].trim(), cols[2].trim(),
                                        cols[3].trim(), lng, lat,
                                        cols.length > 6 ? cols[6].trim() : ""));
                            } catch (Throwable ignored) {
                            }
                        }
                    } finally {
                        reader.close();
                    }
                }
            } catch (Throwable ignored) {
            } finally {
                if (in != null) {
                    try {
                        in.close();
                    } catch (Throwable ignored) {
                    }
                }
            }
            sAll = Collections.unmodifiableList(loaded);
            return sAll;
        }
    }

    /**
     * 打开内置地址表。三条路依次尝试：
     * 模块 ClassLoader 资源 → 模块 APK zip 条目 → 当前 Context 的 assets。
     * 面板在宿主进程里跑，前两条能拿到模块自己的资源；模块 App 里第三条兜底。
     */
    private static InputStream open(Context ctx) {
        try {
            InputStream in = Places.class.getClassLoader().getResourceAsStream(ASSET_IN_APK);
            if (in != null) {
                return in;
            }
        } catch (Throwable ignored) {
        }
        String apk = moduleApkPath();
        if (apk != null) {
            try {
                ZipFile zip = new ZipFile(apk);
                ZipEntry entry = zip.getEntry(ASSET_IN_APK);
                if (entry != null) {
                    // 先读进内存再关 zip，调用方只管读流
                    InputStream raw = zip.getInputStream(entry);
                    byte[] buf = new byte[8192];
                    java.io.ByteArrayOutputStream out = new java.io.ByteArrayOutputStream();
                    int n;
                    while ((n = raw.read(buf)) > 0) {
                        out.write(buf, 0, n);
                    }
                    raw.close();
                    zip.close();
                    return new java.io.ByteArrayInputStream(out.toByteArray());
                }
                zip.close();
            } catch (Throwable ignored) {
            }
        }
        if (ctx != null) {
            try {
                return ctx.getAssets().open(ASSET);
            } catch (Throwable ignored) {
            }
        }
        return null;
    }

    private static String moduleApkPath() {
        try {
            java.security.CodeSource cs = Places.class.getProtectionDomain().getCodeSource();
            if (cs == null || cs.getLocation() == null) {
                return null;
            }
            File file = new File(cs.getLocation().toURI());
            return file.exists() && file.isFile() ? file.getAbsolutePath() : null;
        } catch (Throwable t) {
            return null;
        }
    }

    /** 空查询时返回常用城市；有查询时按名称/省/市/区县过滤。 */
    public static List<Place> search(Context ctx, String query, int limit) {
        List<Place> all = all(ctx);
        if (all.isEmpty()) {
            return all;
        }
        String q = query == null ? "" : query.trim().toLowerCase(Locale.ROOT);
        if (q.isEmpty()) {
            List<Place> hot = new ArrayList<>();
            for (String key : HOT) {
                Place p = findCity(all, key);
                if (p != null) {
                    hot.add(p);
                }
                if (hot.size() >= limit) {
                    break;
                }
            }
            return hot;
        }
        String[] tokens = q.split("\\s+");
        List<Scored> hits = new ArrayList<>();
        for (Place p : all) {
            String hay = (p.name + " " + p.province + " " + p.city + " " + p.district)
                    .toLowerCase(Locale.ROOT);
            boolean match = true;
            for (String token : tokens) {
                if (!hay.contains(token)) {
                    match = false;
                    break;
                }
            }
            if (!match) {
                continue;
            }
            String name = p.name.toLowerCase(Locale.ROOT);
            int score;
            if (name.equals(q)) {
                score = 100;
            } else if (name.startsWith(q)) {
                score = 80;
            } else if (name.contains(q)) {
                score = 60;
            } else {
                score = 30;
            }
            // 同样的匹配度下，优先地名较短、带区县坐标的具体地点
            if (!p.district.isEmpty()) {
                score += 2;
            }
            hits.add(new Scored(p, score));
        }
        Collections.sort(hits, (a, b) -> {
            if (a.score != b.score) {
                return b.score - a.score;
            }
            return a.place.name.length() - b.place.name.length();
        });
        List<Place> out = new ArrayList<>();
        for (int i = 0; i < hits.size() && i < limit; i++) {
            out.add(hits.get(i).place);
        }
        return out;
    }

    /** 最近地点结果：地点本身 + 实际距离（公里）。 */
    public static final class Near {
        public final Place place;
        public final double km;

        Near(Place place, double km) {
            this.place = place;
            this.km = km;
        }
    }

    /**
     * 地图选点后反查最近的城市/区县：优先区县条目（更具体），没有区县时退回市/省条目。
     * 只做离线最近距离匹配，不联网也能给保存结果配一个大致地址。
     */
    public static Near nearest(Context ctx, double lat, double lng) {
        List<Place> all = all(ctx);
        if (all.isEmpty()) {
            return null;
        }
        Place best = null;
        double bestScore = Double.MAX_VALUE;
        double bestKm = Double.MAX_VALUE;
        for (Place p : all) {
            double d = distanceKm(lat, lng, p.lat, p.lng);
            double score = d + (p.district.isEmpty() ? 12.0 : 0.0);
            if (score < bestScore) {
                bestScore = score;
                best = p;
                bestKm = d;
            }
        }
        return best == null ? null : new Near(best, bestKm);
    }

    /** 给界面用的地址文案；离地址库太远（如境外/海上）时只说明是地图选点。 */
    public static String describe(Near near) {
        if (near == null || near.km > 120.0) {
            return "地图选点位置";
        }
        String addr = near.place.address();
        return addr.isEmpty() ? near.place.name : addr;
    }

    private static double distanceKm(double lat1, double lng1, double lat2, double lng2) {
        double r = 6371.0088;
        double p1 = Math.toRadians(lat1);
        double p2 = Math.toRadians(lat2);
        double dp = Math.toRadians(lat2 - lat1);
        double dl = Math.toRadians(lng2 - lng1);
        double a = Math.sin(dp / 2) * Math.sin(dp / 2)
                + Math.cos(p1) * Math.cos(p2) * Math.sin(dl / 2) * Math.sin(dl / 2);
        return 2 * r * Math.atan2(Math.sqrt(a), Math.sqrt(Math.max(0.0, 1 - a)));
    }

    private static Place findCity(List<Place> all, String key) {
        Place fallback = null;
        for (Place p : all) {
            if (p.name.equals(key)) {
                return p;
            }
            if (fallback == null && (p.city.equals(key) || p.province.equals(key))) {
                fallback = p;
            }
        }
        return fallback;
    }

    private static final class Scored {
        final Place place;
        final int score;

        Scored(Place place, int score) {
            this.place = place;
            this.score = score;
        }
    }
}
