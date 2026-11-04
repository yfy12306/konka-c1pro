package com.c1pro.key;

import android.content.Context;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.ByteArrayOutputStream;
import java.io.InputStream;

/**
 * 内置 TVBox / FongMi(OK影视) 配置，通过本机 loopback 提供。
 *
 * <p>为什么内置而不是让用户填一个外部 URL：
 * <ul>
 *   <li>配置地址填 {@code http://127.0.0.1:<port>/tvbox.json}，**不依赖任何外部主机**，
 *       不会因为某个大佬的接口失效/换域名而打不开</li>
 *   <li>主线路只用 type=1 的 CMS 采集站，**不挂 spider jar** —— jar 一 404 整个配置的
 *       type=3 站点全废（实测「俊佬 top98.json」的 jar 已 404，24 个站全死）</li>
 *   <li>多仓里再挂几条实测可用的外部线路作为补充，坏了自动降级到主线路</li>
 * </ul>
 *
 * <p>采集站与分类表均为 2026-11-04 实测：HTTP 200 + 返回真实影片 + 搜索正常 + 播放地址是 m3u8。
 */
public final class TvBox {

    private TvBox() {
    }

    /** 配置版本号。改采集站/分类/ijk 参数时递增，方便 agent 与文档对账。 */
    public static final String CONFIG_VERSION = "c1pro-1.0-20261104";

    /** 适配的播放器版本（下载清单里写死的就是这个，换版本要重新验证）。 */
    public static final String TARGET_PLAYER = "FongMi/TV 5.8.7 (com.fongmi.android.tv, "
            + "leanback-armeabi_v7a, minSdk 24)";

    /** 主线路：内置的纯采集站配置（无 jar 依赖）。 */
    public static String cmsConfig(Context ctx) {
        String cached = readRaw(ctx, "tvbox_cms");
        return cached == null ? fallbackCms() : cached;
    }

    /**
     * 多仓入口：第一条永远是本机内置配置，后面是实测可用的外部线路。
     * 端口用实际监听端口，因为 8787 被占时服务会自动往后试。
     */
    public static String multiConfig(Context ctx) {
        String base = "http://127.0.0.1:" + App.httpPort;
        JSONArray urls = new JSONArray();
        addLine(urls, "①C1Pro定制·采集站(无jar·最稳)", base + "/tvbox-cms.json");
        // 以下均为 2026-11-04 本机实测可达且返回合法配置；失效时 FongMi 会自动跳过
        addLine(urls, "②香雅情(55站·欧美日韩全)", "https://play.iptv365.org/%E9%A6%99%E9%9B%85%E6%83%85/api.json");
        addLine(urls, "③挺好分享(46站·秒播多线)", "https://ztha.top/TVBox/thdjk.json");
        addLine(urls, "④科技长青(72站·4K网盘)", "https://13413.kstore.space/tv/changqing.json");
        addLine(urls, "⑤动漫城(27站·动漫专精)", "https://www.yingm.cc/dm/dm.json");
        addLine(urls, "⑥王二小(98站)", "http://new.%E7%8E%8B%E4%BA%8C%E5%B0%8F%E6%94%BE%E7%89%9B%E5%A8%83.top/");
        JSONObject o = new JSONObject();
        Recon.put(o, "version", CONFIG_VERSION);
        Recon.put(o, "targetPlayer", TARGET_PLAYER);
        Recon.put(o, "urls", urls);
        return o.toString();
    }

    private static void addLine(JSONArray urls, String name, String url) {
        JSONObject j = new JSONObject();
        Recon.put(j, "name", name);
        Recon.put(j, "url", url);
        urls.put(j);
    }

    /** 给屏幕板块用：把配置地址直接显示出来，人抄给 FongMi 即可。 */
    public static String configUrl() {
        return "http://127.0.0.1:" + App.httpPort + "/tvbox.json";
    }

    public static String cmsUrl() {
        return "http://127.0.0.1:" + App.httpPort + "/tvbox-cms.json";
    }

    /** 屏幕「概览」板块与 /caps 用：一行说清配置地址、版本与适配的播放器。 */
    public static String banner() {
        return "点播配置地址（填进 FongMi「设置→配置地址」）:\n  " + configUrl()
                + "\n配置版本: " + CONFIG_VERSION
                + "\n适配播放器: " + TARGET_PLAYER
                + "\n主线路: 3 个实测通过的采集站（暴風17万/非凡9.9万/量子16万片），"
                + "不挂 spider jar\n分类覆盖: 欧美剧/韩国剧/日本剧/国产剧/港剧/台剧/泰剧/海外剧 "
                + "+ 动漫 + 综艺 + 电影全分类";
    }

    private static String readRaw(Context ctx, String name) {
        InputStream in = null;
        try {
            int id = ctx.getResources().getIdentifier(name, "raw", ctx.getPackageName());
            if (id == 0) return null;
            in = ctx.getResources().openRawResource(id);
            ByteArrayOutputStream bo = new ByteArrayOutputStream();
            byte[] buf = new byte[8192];
            int n;
            while ((n = in.read(buf)) > 0) bo.write(buf, 0, n);
            return new String(bo.toByteArray(), "UTF-8");
        } catch (Throwable t) {
            Report.log("[!] 读内置 TVBox 配置失败: " + t);
            return null;
        } finally {
            if (in != null) try { in.close(); } catch (Throwable ignored) {}
        }
    }

    /** res/raw 读不到时的最小兜底：只保留三个实测通过的采集站。 */
    private static String fallbackCms() {
        try {
            JSONObject o = new JSONObject();
            o.put("spider", "");
            JSONArray sites = new JSONArray();
            sites.put(site("bfzy", "暴風", "https://bfzyapi.com/api.php/provide/vod"));
            sites.put(site("ffzy", "非凡", "http://cj.ffzyapi.com/api.php/provide/vod"));
            sites.put(site("lziapi", "量子", "https://cj.lziapi.com/api.php/provide/vod"));
            o.put("sites", sites);
            o.put("lives", new JSONArray());
            return o.toString();
        } catch (Throwable t) {
            return "{\"sites\":[]}";
        }
    }

    private static JSONObject site(String key, String name, String api) {
        JSONObject s = new JSONObject();
        Recon.put(s, "key", key);
        Recon.put(s, "name", name);
        Recon.put(s, "type", 1);
        Recon.put(s, "api", api);
        Recon.put(s, "searchable", 1);
        Recon.put(s, "quickSearch", 1);
        Recon.put(s, "filterable", 1);
        return s;
    }
}
