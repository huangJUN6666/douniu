package com.doudi.module.hook;

import com.doudi.module.util.Logs;

import java.lang.reflect.Method;
import java.lang.reflect.Proxy;
import java.util.HashMap;
import java.util.Map;

/**
 * 后台直接发消息（不经过输入框、不弹键盘）。
 *
 * <p>为什么要这条通道：走界面填字 + 点发送，发完之后 EditText 仍然拿着焦点，
 * 输入法停在「显示中」，宿主自己的返回拦截会一直认为「键盘还开着」——
 * 于是每一下返回都被吃掉，用户看到的就是「发完消息返回键失灵」。
 * 直接走宿主自己的发送服务，就没有键盘、没有焦点，返回键自然也就正常了。
 *
 * <p>{@code IMInternalProxy.get().getMessageService()} 是抖音对外暴露的 IM 门面
 * （小程序/内置面板都用它发消息），服务方法签名是
 * {@code (int type, String uid, String secUid, String cid, int msgType,
 * String content, Map ext, Map mobs, Function1 callback)}。
 * 混淆只改名字，不改签名，所以按签名定位，不写死方法名。
 */
public final class ImSender {

    private static final String TAG = "DouDi/ImSend";
    private static final int MSG_TYPE_TEXT = 7;

    private static Object sService;
    private static Method sSend;
    private static boolean sProbed;
    private static boolean sDumped;

    private ImSender() {
    }

    /** 后台发一条文本消息。成功调用返回 true；找不到通道返回 false，调用方回落界面路径。 */
    public static boolean send(String cid, String text) {
        if (cid == null || cid.isEmpty() || text == null || text.isEmpty()) {
            return false;
        }
        try {
            if (!sProbed) {
                sProbed = true;
                probe();
            }
            if (sSend == null) {
                return false;
            }
            Object[] args = new Object[9];
            args[0] = 0;                       // 0 = 按会话 id 发
            args[1] = "";                      // uid
            args[2] = "";                      // sec_uid
            args[3] = cid;
            args[4] = MSG_TYPE_TEXT;
            args[5] = text;
            args[6] = new HashMap<String, String>();
            args[7] = new HashMap<String, String>();
            args[8] = callback(sSend.getParameterTypes()[8]);
            Object result = sSend.invoke(sService, args);
            Logs.add("大肥鱼发送：后台直发已提交（不走输入框）→ " + brief(result));
            return true;
        } catch (Throwable t) {
            Throwable cause = t.getCause() == null ? t : t.getCause();
            Logs.add("大肥鱼发送：后台直发失败 " + cause.getClass().getSimpleName()
                    + ": " + cause.getMessage());
            sSend = null;      // 这条通道不可用，本次回落界面路径
            return false;
        }
    }

    /** 定位 IMInternalProxy → getMessageService() → 9 参发送方法。 */
    private static void probe() {
        try {
            ClassLoader loader = ImSender.class.getClassLoader();
            Class<?> proxyClass = Class.forName("com.ss.android.ugc.aweme.im.IMInternalProxy", false, loader);
            Object proxy = proxyClass.getMethod("get").invoke(null);
            if (proxy == null) {
                Logs.add("大肥鱼发送：IMInternalProxy.get() 返回空");
                return;
            }
            Object service = proxy.getClass().getMethod("getMessageService").invoke(proxy);
            if (service == null) {
                Logs.add("大肥鱼发送：getMessageService() 返回空");
                return;
            }
            sService = service;
            for (Method m : service.getClass().getMethods()) {
                Class<?>[] p = m.getParameterTypes();
                if (p.length == 9 && p[0] == int.class && p[3] == String.class
                        && p[4] == int.class && p[5] == String.class
                        && p[6] == Map.class && p[7] == Map.class) {
                    sSend = m;
                    break;
                }
            }
            if (sSend == null && !sDumped) {
                sDumped = true;
                StringBuilder sb = new StringBuilder();
                for (Method m : service.getClass().getMethods()) {
                    if (m.getParameterCount() < 6 || m.getParameterCount() > 10) {
                        continue;
                    }
                    sb.append(m.getName()).append('/').append(m.getParameterCount()).append(' ');
                    if (sb.length() > 900) {
                        break;
                    }
                }
                Logs.add("大肥鱼发送：消息服务方法表 " + sb);
            } else if (sSend != null) {
                Logs.add("大肥鱼发送：已定位后台发送方法 " + sSend.getName()
                        + "（" + sSend.getParameterCount() + " 参）");
            }
        } catch (Throwable t) {
            Logs.add("大肥鱼发送：定位 IM 服务失败 " + t.getClass().getSimpleName());
        }
    }

    /** 回调参数是 kotlin Function1；传 null 宿主可能 NPE，这里给个什么都不做的代理。 */
    private static Object callback(Class<?> type) {
        if (!type.isInterface()) {
            return null;
        }
        try {
            return Proxy.newProxyInstance(type.getClassLoader(), new Class<?>[]{type},
                    (proxy, method, args) -> {
                        if ("invoke".equals(method.getName())) {
                            Object arg = args != null && args.length > 0 ? args[0] : null;
                            if (arg == null) {
                                Logs.add("大肥鱼发送：后台直发回执成功");
                            } else {
                                Logs.add("大肥鱼发送：后台直发回执 " + brief(arg));
                            }
                        }
                        return null;
                    });
        } catch (Throwable t) {
            return null;
        }
    }

    private static String brief(Object value) {
        if (value == null) {
            return "空";
        }
        String text = String.valueOf(value);
        return text.length() > 80 ? text.substring(0, 80) + "…" : text;
    }
}
