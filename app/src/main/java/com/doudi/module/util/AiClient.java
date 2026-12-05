package com.doudi.module.util;

import java.io.ByteArrayOutputStream;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.HttpURLConnection;
import java.net.URL;

/**
 * AI 接口的最小客户端：只做「连通性测试」这一件事。
 *
 * 为什么不做成对话：面板是注入在抖音进程里的悬浮界面，聊天要处理流式返回、
 * 历史上下文、失败重试，一个弹窗塞不下，也容易把宿主主线程拖住。
 * 先保证「填了地址和 key 能确认通不通」，对话能力后续再单独做。
 *
 * 请求形状按 OpenAI 兼容格式：POST {base}/chat/completions，
 * 因为国内大多数中转/自建服务都兼容这一套。
 */
public final class AiClient {

    private AiClient() {
    }

    /** 返回一句能直接弹 Toast 的结论。 */
    public static String test(String base, String apiKey, String model) {
        if (base == null || base.trim().isEmpty()) {
            return "先填接口地址";
        }
        if (apiKey == null || apiKey.trim().isEmpty()) {
            return "先填 API Key";
        }
        // 地址规则和 0-1 一致：
        //   已经写到 /chat/completions → 原样用
        //   已经带 /v1 这类版本号      → 补 /chat/completions
        //   只写到域名                → 补 /v1/chat/completions
        String endpoint = base.trim();
        while (endpoint.endsWith("/")) {
            endpoint = endpoint.substring(0, endpoint.length() - 1);
        }
        if (!endpoint.endsWith("/chat/completions") && !endpoint.endsWith("/responses")) {
            endpoint = endpoint + (endpoint.matches(".*/v\\d+$")
                    ? "/chat/completions" : "/v1/chat/completions");
        }
        String name = model == null || model.trim().isEmpty() ? "gpt-4o-mini" : model.trim();
        HttpURLConnection connection = null;
        try {
            connection = (HttpURLConnection) new URL(endpoint).openConnection();
            connection.setRequestMethod("POST");
            connection.setConnectTimeout(8000);
            connection.setReadTimeout(20000);
            connection.setDoOutput(true);
            connection.setRequestProperty("Content-Type", "application/json");
            connection.setRequestProperty("Authorization", "Bearer " + apiKey.trim());

            String body = "{\"model\":\"" + escape(name)
                    + "\",\"messages\":[{\"role\":\"user\",\"content\":\"ping\"}],"
                    + "\"max_tokens\":1}";
            OutputStream out = connection.getOutputStream();
            out.write(body.getBytes("UTF-8"));
            out.close();

            int code = connection.getResponseCode();
            if (code == 200) {
                return "连接成功（HTTP 200），接口可用";
            }
            String error = read(code >= 400
                    ? connection.getErrorStream() : connection.getInputStream());
            return "失败 HTTP " + code + (error.isEmpty() ? "" : "：" + cut(error));
        } catch (Throwable t) {
            return "连接失败：" + t.getClass().getSimpleName();
        } finally {
            if (connection != null) {
                try {
                    connection.disconnect();
                } catch (Throwable ignored) {
                }
            }
        }
    }

    /**
     * 一次普通对话，返回模型输出的纯文本；失败返回 null。
     *
     * <p>给「大肥鱼」用：把当前视频的标题/作者/文案喂进去，让它按人设决定
     * 「看完还是划走、要不要点赞」。必须在后台线程调用（最长会占 20 秒）。
     *
     * @param system 人设/规则，可为空
     * @param user   本次输入，通常是视频信息 + 要求返回的 JSON 格式
     */
    public static String chat(String base, String apiKey, String model, String system, String user) {
        return chat(base, apiKey, model, system, user, 0.6f, 25000, 200);
    }

    /**
     * 可调超时的版本。
     *
     * <p>大肥鱼要在一条视频播完之前拿到决定，等待窗口只有几秒，
     * 所以外部可以传更短的 readTimeout（比如 8 秒）；否则接口卡住时
     * 会白等到 25 秒，视频早播完了，决策完全无用。
     */
    public static String chat(String base, String apiKey, String model, String system, String user,
                             float temperature, int readTimeoutMs, int maxTokens) {
        if (base == null || base.trim().isEmpty() || apiKey == null || apiKey.trim().isEmpty()) {
            return null;
        }
        String endpoint = endpointOf(base);
        String name = model == null || model.trim().isEmpty() ? "gpt-4o-mini" : model.trim();
        HttpURLConnection connection = null;
        try {
            connection = (HttpURLConnection) new URL(endpoint).openConnection();
            connection.setRequestMethod("POST");
            connection.setConnectTimeout(Math.min(8000, readTimeoutMs));
            connection.setReadTimeout(readTimeoutMs);
            connection.setDoOutput(true);
            connection.setRequestProperty("Content-Type", "application/json");
            connection.setRequestProperty("Authorization", "Bearer " + apiKey.trim());

            StringBuilder messages = new StringBuilder("[");
            if (system != null && !system.trim().isEmpty()) {
                messages.append("{\"role\":\"system\",\"content\":\"").append(escape(system)).append("\"},");
            }
            messages.append("{\"role\":\"user\",\"content\":\"").append(escape(user)).append("\"}]");

            String body = "{\"model\":\"" + escape(name) + "\",\"messages\":" + messages
                    + ",\"temperature\":" + temperature
                    + ",\"max_tokens\":" + maxTokens + "}";
            OutputStream out = connection.getOutputStream();
            out.write(body.getBytes("UTF-8"));
            out.close();

            int code = connection.getResponseCode();
            if (code != 200) {
                String error = read(code >= 400 ? connection.getErrorStream() : connection.getInputStream());
                Logs.error("AI 调用失败 HTTP " + code + " " + cut(error));
                return null;
            }
            String json = readAll(connection.getInputStream());
            return contentOf(json);
        } catch (Throwable t) {
            Logs.error("AI 调用异常 " + t.getClass().getSimpleName());
            return null;
        } finally {
            if (connection != null) {
                try {
                    connection.disconnect();
                } catch (Throwable ignored) {
                }
            }
        }
    }

    /** 把 base 补成完整的 /chat/completions 地址（和 test 里的规则一致）。 */
    private static String endpointOf(String base) {
        String endpoint = base.trim();
        while (endpoint.endsWith("/")) {
            endpoint = endpoint.substring(0, endpoint.length() - 1);
        }
        if (!endpoint.endsWith("/chat/completions") && !endpoint.endsWith("/responses")) {
            endpoint = endpoint + (endpoint.matches(".*/v\\d+$")
                    ? "/chat/completions" : "/v1/chat/completions");
        }
        return endpoint;
    }

    /** 从 OpenAI 兼容响应里取 choices[0].message.content。 */
    private static String contentOf(String json) {
        if (json == null || json.isEmpty()) {
            return null;
        }
        try {
            org.json.JSONObject root = new org.json.JSONObject(json);
            org.json.JSONArray choices = root.optJSONArray("choices");
            if (choices == null || choices.length() == 0) {
                return null;
            }
            org.json.JSONObject first = choices.optJSONObject(0);
            if (first == null) {
                return null;
            }
            org.json.JSONObject message = first.optJSONObject("message");
            if (message != null) {
                String content = message.optString("content", "");
                if (!content.isEmpty()) {
                    return content;
                }
            }
            // 有些兼容实现只给 text 字段
            String text = first.optString("text", "");
            return text.isEmpty() ? null : text;
        } catch (Throwable t) {
            return null;
        }
    }

    /** 读完整响应（比 read 的上限大，模型返回可能几百字）。 */
    private static String readAll(InputStream in) {
        if (in == null) {
            return "";
        }
        try {
            ByteArrayOutputStream out = new ByteArrayOutputStream();
            byte[] buffer = new byte[4096];
            int read;
            int total = 0;
            while ((read = in.read(buffer)) > 0 && total < 64 * 1024) {
                out.write(buffer, 0, read);
                total += read;
            }
            in.close();
            return out.toString("UTF-8");
        } catch (Throwable t) {
            return "";
        }
    }

    private static String read(InputStream in) {
        if (in == null) {
            return "";
        }
        try {
            ByteArrayOutputStream out = new ByteArrayOutputStream();
            byte[] buffer = new byte[4096];
            int read;
            int total = 0;
            while ((read = in.read(buffer)) > 0 && total < 8192) {
                out.write(buffer, 0, read);
                total += read;
            }
            in.close();
            return out.toString("UTF-8");
        } catch (Throwable t) {
            return "";
        }
    }

    private static String cut(String text) {
        String flat = text.replace('\n', ' ').trim();
        return flat.length() <= 160 ? flat : flat.substring(0, 160) + "…";
    }

    /**
     * JSON 字符串转义。
     *
     * <p>这里必须做全：人设是**多行文本**，里面有大量 {@code \n}，
     * 而 JSON 规范不允许字符串里出现裸换行符 —— 只转义引号和反斜杠的话，
     * 拼出来的 body 是非法 JSON，服务端会直接 400，表现就是「AI 永远不回复」。
     * 面板里用户写的自定义人设同样会有换行、Tab、回车，都要一起处理。
     */
    private static String escape(String text) {
        if (text == null) {
            return "";
        }
        StringBuilder sb = new StringBuilder(text.length() + 32);
        for (int i = 0; i < text.length(); i++) {
            char c = text.charAt(i);
            switch (c) {
                case '"':
                    sb.append("\\\"");
                    break;
                case '\\':
                    sb.append("\\\\");
                    break;
                case '\n':
                    sb.append("\\n");
                    break;
                case '\r':
                    sb.append("\\r");
                    break;
                case '\t':
                    sb.append("\\t");
                    break;
                case '\b':
                    sb.append("\\b");
                    break;
                case '\f':
                    sb.append("\\f");
                    break;
                default:
                    if (c < 0x20) {
                        // 其余控制字符一律写成 unicode 转义，JSON 里唯一合法的写法
                        sb.append(String.format("\\u%04x", (int) c));
                    } else {
                        sb.append(c);
                    }
            }
        }
        return sb.toString();
    }
}
